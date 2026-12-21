package com.seckill.mq.consumer;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.exception.StockInsufficientException;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.message.OrderTimeoutMessage;
import com.seckill.mq.producer.OrderConflictProducer.Reason;
import com.seckill.mq.producer.OrderConflictProducer;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.service.OrderTransactionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQPushConsumerLifecycleListener;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Component
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.mq", name = "consumer-enabled", havingValue = "true")
@RocketMQMessageListener(
        topic = "${seckill.mq.order-topic}",
        consumerGroup = "${seckill.mq.consumer-group}",
        maxReconsumeTimes = 3)
@RequiredArgsConstructor
public class OrderCreateConsumer implements RocketMQListener<OrderCreateMessage>,
        RocketMQPushConsumerLifecycleListener {
    private final OrderTransactionService transactions;
    private final SeckillOrderMapper orders;
    // 超时提醒生产者默认关闭，必须用 ObjectProvider 可选获取，避免 cloud + consumer-enabled 但未开提醒时启动失败。
    private final ObjectProvider<OrderTimeoutProducer> timeoutProducers;

    private final ObjectMapper json;
    private final OrderConflictProducer conflicts;

    @Value("${seckill.mq.pull-interval-ms}")
    private long pullIntervalMs;

    @Value("${seckill.mq.pull-batch-size}")
    private int pullSize;

    @Value("${seckill.mq.consume-batch-size}")
    private int batchSize;

    /** 复用 Spring 创建的客户端，保留每次并发回调的完整消息列表。 */
    @Override
    public void prepareStart(DefaultMQPushConsumer consumer) {
        if (pullIntervalMs < 0) {
            throw new IllegalArgumentException("seckill.mq.pull-interval-ms 不能为负数");
        }
        // 让同一队列在两次拉取间自然积累消息，减少小批次对库存行的竞争。
        consumer.setPullInterval(pullIntervalMs);
        consumer.setPullBatchSize(pullSize);
        consumer.setConsumeMessageBatchMaxSize(batchSize);
        consumer.setMessageListener((MessageListenerConcurrently) this::consumeBatch);
    }

    /** 坏消息单独转移。只要有一条未确认处理完成，就让客户端重试。 */
    private ConsumeConcurrentlyStatus consumeBatch(List<MessageExt> messages, ConsumeConcurrentlyContext context) {
        List<OrderCreateMessage> ordersToCreate = new ArrayList<>(messages.size());
        boolean retry = false;
        var reader = json.readerFor(OrderCreateMessage.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        for (MessageExt raw : messages) {
            try {
                OrderCreateMessage order = raw.getBody() == null ? null : reader.readValue(raw.getBody());
                if (order != null) {
                    ordersToCreate.add(order);
                    continue;
                }
            } catch (IOException e) {
                log.warn("无法解析下单消息，msgId={}", raw.getMsgId());
            }
            try {
                conflicts.sendMalformed(raw);
            } catch (RuntimeException e) {
                retry = true;
                log.error("坏消息转移失败，msgId={}", raw.getMsgId(), e);
            }
        }
        try {
            if (!ordersToCreate.isEmpty()) {
                processOrders(ordersToCreate);
            }
        } catch (RuntimeException e) {
            log.error("下单批次存在未完成消息，数量={}", ordersToCreate.size(), e);
            retry = true;
        }
        return retry ? ConsumeConcurrentlyStatus.RECONSUME_LATER : ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }

    /** 批次编排不加外层事务。正常返回表示所有有效消息都已落库、确认重复或转移成功。 */
    void processOrders(List<OrderCreateMessage> messages) {
        LinkedHashSet<OrderCreateMessage> uniqueOrders = new LinkedHashSet<>(messages);
        Map<Long, List<OrderCreateMessage>> groups = new LinkedHashMap<>();
        for (OrderCreateMessage order : uniqueOrders) {
            groups.computeIfAbsent(order.activityId(), id -> new ArrayList<>()).add(order);
        }
        RuntimeException failure = null;
        for (List<OrderCreateMessage> group : groups.values()) {
            List<Long> committed = new ArrayList<>(group.size());
            try {
                if (group.size() == 1) {
                    insertOne(group.getFirst(), committed);
                } else {
                    processGroup(group, committed);
                }
            } catch (RuntimeException e) {
                log.error("下单分组未完成，activityId={}，数量={}", group.getFirst().activityId(), group.size(), e);
                failure = merge(failure, e);
            } finally {
                // 逐条降级时可能仅部分事务提交，创建消息重试时这些订单会被幂等过滤。
                sendTimeoutMessage(committed);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** 同场次批量下单：首次批量 → 唯一冲突核对后二次批量 → 补插仍失败或库存不足逐条降级。 */
    private void processGroup(List<OrderCreateMessage> group, List<Long> committed) {
        RuntimeException unresolved = null;
        try {
            transactions.createOrders(group);
            group.forEach(order -> committed.add(order.orderId()));
            return;
        } catch (StockInsufficientException e) {
            log.warn("同场次批量扣库存不足，逐条降级，activityId={}", group.getFirst().activityId());
            unresolved = degrade(group, committed);
        } catch (DuplicateKeyException e) {
            log.warn("同场次批量插单唯一冲突，核对后补插，activityId={}", group.getFirst().activityId());
            // 整批已回滚：三字段一致幂等结束，同号异身份转异常 Topic，缺失项保留待补插。
            Set<Long> ids = group.stream().map(OrderCreateMessage::orderId).collect(Collectors.toSet());
            Map<Long, OrderCreateMessage> stored = orders.findIdentities(ids).stream()
                    .collect(Collectors.toMap(OrderCreateMessage::orderId, identity -> identity));
            List<OrderCreateMessage> missing = new ArrayList<>();
            for (OrderCreateMessage order : group) {
                OrderCreateMessage existing = stored.get(order.orderId());
                if (existing == null) {
                    missing.add(order);
                } else if (!order.equals(existing)) {
                    try {
                        conflicts.send(order, Reason.IDENTITY_CONFLICT);
                    } catch (RuntimeException sendFailure) {
                        log.error("同号异身份订单转移失败，orderId={}", order.orderId(), sendFailure);
                        unresolved = merge(unresolved, sendFailure);
                    }
                }
            }
            if (!missing.isEmpty()) {
                try {
                    if (missing.size() == 1) {
                        insertOne(missing.getFirst(), committed);
                    } else {
                        transactions.createOrders(missing);
                        missing.forEach(order -> committed.add(order.orderId()));
                    }
                } catch (DuplicateKeyException | StockInsufficientException retryFailure) {
                    log.warn("同场次补插仍未成功，逐条降级，数量={}", missing.size());
                    unresolved = merge(unresolved, degrade(missing, committed));
                }
            }
        }
        if (unresolved != null) {
            throw unresolved;
        }
    }

    /** 逐条降级：库存不足由 insertOne 转异常 Topic；基础设施异常继续后续订单并汇总返回。 */
    private RuntimeException degrade(List<OrderCreateMessage> batch, List<Long> committed) {
        RuntimeException unresolved = null;
        for (OrderCreateMessage order : batch) {
            try {
                insertOne(order, committed);
            } catch (RuntimeException e) {
                log.error("降级处理订单失败，orderId={}", order.orderId(), e);
                unresolved = merge(unresolved, e);
            }
        }
        return unresolved;
    }

    /** 合并未解决异常：保留首个异常并挂接后续，最终抛出交由客户端重试。 */
    private static RuntimeException merge(RuntimeException first, RuntimeException next) {
        if (first == null) {
            return next;
        }
        // 降级全部成功时没有新增异常，同一异常实例也不能附加到自身。
        if (next != null && first != next) {
            first.addSuppressed(next);
        }
        return first;
    }

    /** 单条组和降级订单共用。已提交的同身份订单不再扣库存，也不重复发送超时提醒。 */
    @Override
    public void onMessage(OrderCreateMessage message) {
        processOrders(List.of(message));
    }

    /** 仅事务成功返回才加入提醒，重复订单和转入人工核对的订单均跳过。 */
    private void insertOne(OrderCreateMessage message, List<Long> committed) {
        try {
            transactions.createOrder(message);
        } catch (DuplicateKeyException e) {
            var existing = orders.findIdentity(message.orderId());
            if (existing.isEmpty()) {
                conflicts.send(message, Reason.UNIQUE_CONFLICT);
            } else if (!message.equals(existing.get())) {
                conflicts.send(message, Reason.IDENTITY_CONFLICT);
            }
            return;
        } catch (StockInsufficientException e) {
            conflicts.send(message, Reason.STOCK_INSUFFICIENT);
            return;
        }
        committed.add(message.orderId());
    }

    /** 仅通知本次事务新建的订单，提交提醒失败由超时扫描兜底。 */
    private void sendTimeoutMessage(List<Long> committed) {
        if (committed.isEmpty()) {
            return;
        }
        try {
            timeoutProducers.ifAvailable(producer -> producer.send(new OrderTimeoutMessage(committed)));
        } catch (RuntimeException e) {
            log.warn("订单 {} 超时提醒未提交，等待到期扫描", committed, e);
        }
    }
}
