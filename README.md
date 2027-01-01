<div align="center">
  <h1>优购限时特卖平台</h1>
  <p><strong>高并发限时抢购 · 异步订单处理 · 库存一致性保障</strong></p>
  <p>
    <img src="https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white" alt="Java 21" />
    <img src="https://img.shields.io/badge/Spring%20Boot-3.5.8-6DB33F?logo=springboot&logoColor=white" alt="Spring Boot 3.5.8" />
    <img src="https://img.shields.io/badge/MySQL-8.4-4479A1?logo=mysql&logoColor=white" alt="MySQL 8.4" />
    <img src="https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white" alt="Redis 7" />
    <img src="https://img.shields.io/badge/RocketMQ_Spring-2.3.6-D77310" alt="RocketMQ Spring 2.3.6" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue.svg" alt="License: Apache 2.0" /></a>
  </p>
  <p>
    <a href="#项目简介">项目简介</a> ·
    <a href="#核心亮点">核心亮点</a> ·
    <a href="#整体系统架构">系统架构</a> ·
    <a href="#核心交易流程">交易流程</a> ·
    <a href="#特色技术实现">特色技术实现</a> ·
    <a href="#性能优化与压测成果">性能与压测</a> ·
    <a href="#故障恢复与一致性验证">故障恢复验证</a> ·
    <a href="#快速启动">快速启动</a> ·
    <a href="#接口与文档导航">接口与文档</a>
  </p>
</div>

## 项目简介

优购限时特卖平台面向电商限时促销，提供商品建档、活动发布、限时抢购、订单查询、模拟支付、主动取消和超时关单。每场活动独立设置商品、价格、时段和库存。同一用户在同一场活动中最多持有一笔有效订单，取消并完成库存释放后可以复购。

平台采用单模块 Spring Boot 应用。抢购请求先在 Redis 完成库存预扣，接口返回订单号供用户查询进度。RocketMQ 消费者按活动批量创建订单，减少高峰期对同一库存行的竞争。

## 核心亮点

- **原子预扣与限购**　Lua 在一次调用中校验活动和购买资格、生成订单号、预扣库存并登记待投递记录。活动期间重复请求返回原订单号，不重复扣库存或发消息。
- **可靠投递**　Redis ZSet 跟踪未确认消息。补投任务领取时顺延下次执行时间，窗口内复用原订单号重投，超期后按分值快照转入异常集合。
- **有效订单唯一约束**　MySQL 虚拟列配合联合唯一索引限制同场有效订单数，允许保留多条历史订单。释放库存前核对订单号，避免旧消息误删复购标记。
- **批量写入**　按活动合并插单与库存扣减，冲突时核验身份、补插缺单或逐笔处理。千笔对照中，行锁等待次数减少 **92%**，预扣至提交 P95 从 **3,112 ms 降至 367 ms**。
- **异常对账**　缺单时先将原订单号以创建失败状态写入 MySQL，拦截迟到消息。提交后再校验异常记录分值和购买标记，幂等归还 Redis 库存。
- **支付与关单**　数据库条件更新裁决支付与取消的并发竞争。取消事务提交后异步释放 Redis 库存，事务结果不明时由 Broker 发起只读回查。

[接口压测](perf/batch-orders.md#http-retest)中，本地启用 RocketMQ 异步下单，每轮 20,000 次请求，三轮 HTTP 吞吐量中位数为 **3,027.6 QPS**。60,000 笔订单全部落库，待投递记录清零。

## 整体系统架构

业务服务、消息消费者和定时任务运行在同一个 Spring Boot 进程中。实线表示同步处理或调度，虚线表示通过 RocketMQ 投递的消息。

```mermaid
flowchart TB
    API["HTTP 接口 · 会话恢复与登录校验"]
    subgraph L1["活动发布"]
        A["更新 MySQL 活动状态"] --> B["准备 Redis 临时库存"]
        B --> C["事务提交后切换正式库存"]
    end
    subgraph L2["抢购与下单"]
        D["Lua 预扣 · 登记 pending"] --> E["发起异步投递"]
        E -.->|下单消息| F["按活动分组消费"]
        F --> G["MySQL 批量插单与扣库存"]
        G -.->|合并延迟提醒| H["到期检查"]
    end
    subgraph L3["支付与取消"]
        P["MySQL 条件支付"]
        X["取消入口"] --> Y["发送事务半消息"]
        Y --> Z["本地事务取消订单并归还 MySQL 库存"]
        Z -.->|提交后投递| R["校验订单号并释放 Redis 库存"]
    end
    API --> A
    API --> D
    API --> P
    API --> X
    H --> X
    classDef pub fill:#e3f4ee,stroke:#31795e,color:#114234
    classDef buy fill:#fff4df,stroke:#b17b35,color:#684410
    classDef pay fill:#eef2ff,stroke:#657ec8,color:#18336b
    class A,B,C pub
    class D,E,F,G,H buy
    class X,Y,Z,R,P pay

```

### 定时任务与故障恢复

```mermaid
flowchart TB
    S["Spring 调度器 · 共享 2 个线程"]
    S --> A["PendingRetryJob · 1 秒"]
    S --> B["ReconciliationJob · 60 秒"]
    S --> C["OrderTimeoutJob · 30 秒"]
    A --> D["补投到期消息或转入 failed"]
    B --> E["核对 MySQL 订单并清理或补偿"]
    C --> F["按游标扫描并调用取消入口"]
    classDef job fill:#f3ebff,stroke:#8358c7,color:#3d1d75
    class A,B,C job
```

三个任务独立调度。图中为启用后的默认间隔，长任务重叠时仍会竞争共享线程。对账任务通过 Redisson 锁避免多实例同时处理。

<details>
<summary>请求处理顺序与运行开关</summary>

- **发布**　`ActivityService` 将草稿更新为已发布，事务内只准备临时库存。`afterCommit` 再登记活动索引并切换正式键，详见[活动发布](#7-活动发布的事务后缓存切换与库存保护)。
- **受理**　`RefreshInterceptor` 先恢复会话并续期，`LoginInterceptor` 再校验登录。`SeckillService` 调用 `OrderReservationRedis`，仅首次成功（返回码 `0`）时尝试发送下单消息，重复请求（`4`）直接返回原回执。
- **落库**　`OrderCreateConsumer` 将同一活动的订单交给 `OrderTransactionService`。启用提醒后，仅本次提交的新订单会合并为 `orderIds` 数组发送。`OrderTimeoutConsumer` 逐单调用 `cancel(orderId, null, TIMEOUT)`。
- **支付与取消**　正常支付直接更新 MySQL。主动取消和超时关单共用事务消息入口，结果不确定时由 Broker 回查。释放消费者收到已提交的取消消息后，核对购买标记并释放 Redis 库存。

| 功能 | 启用条件与关闭时的行为 |
| --- | --- |
| 异步下单 | 默认非 `cloud` 环境只预扣，返回 `PROCESSING` 后不会自动落库。`cloud` 环境装配生产者，消费端还需 `SECKILL_ORDER_CONSUMER_ENABLED=true`。 |
| 补投与对账 | 发送异常或未收到 `SEND_OK` 时记录日志并保留 `pending`。补投需要 `cloud` 和 `SECKILL_RETRY_ENABLED=true`，对账由 `SECKILL_RECONCILIATION_ENABLED` 控制，二者默认关闭。 |
| 超时关单 | `SECKILL_TIMEOUT_REMINDER_ENABLED` 默认关闭。`SECKILL_TIMEOUT_SCAN_ENABLED` 未设置时跟随 `SECKILL_ORDER_CANCEL_ENABLED`。只有扫描任务和取消能力均启用时，扫描才能兜底关单。 |
| 库存释放 | 需启用 `SECKILL_ORDER_RELEASE_CONSUMER_ENABLED`。MySQL 取消提交与 Redis 释放之间存在时间差。 |

</details>

<details>
<summary>按职责查找源码</summary>

| 职责 | 代码入口 |
| --- | --- |
| 活动与预扣 | [ActivityService](src/main/java/com/seckill/service/ActivityService.java) · [SeckillService](src/main/java/com/seckill/service/SeckillService.java) · [OrderReservationRedis](src/main/java/com/seckill/redis/OrderReservationRedis.java) |
| 下单与事务 | [OrderCreateProducer](src/main/java/com/seckill/mq/producer/OrderCreateProducer.java) · [OrderCreateConsumer](src/main/java/com/seckill/mq/consumer/OrderCreateConsumer.java) · [OrderTransactionService](src/main/java/com/seckill/service/OrderTransactionService.java) |
| 支付与取消 | [SeckillOrderService](src/main/java/com/seckill/service/SeckillOrderService.java) · [OrderCancelProducer](src/main/java/com/seckill/mq/producer/OrderCancelProducer.java) · [OrderCancelTransactionListener](src/main/java/com/seckill/mq/transaction/OrderCancelTransactionListener.java) |
| 库存释放与超时提醒 | [OrderReleaseConsumer](src/main/java/com/seckill/mq/consumer/OrderReleaseConsumer.java) · [OrderTimeoutProducer](src/main/java/com/seckill/mq/producer/OrderTimeoutProducer.java) · [OrderTimeoutConsumer](src/main/java/com/seckill/mq/consumer/OrderTimeoutConsumer.java) |
| 定时恢复与对账 | [PendingRetryJob](src/main/java/com/seckill/job/PendingRetryJob.java) · [ReconciliationJob](src/main/java/com/seckill/job/ReconciliationJob.java) · [OrderReconciliationService](src/main/java/com/seckill/service/OrderReconciliationService.java) · [OrderTimeoutJob](src/main/java/com/seckill/job/OrderTimeoutJob.java) |

</details>

## 核心交易流程

`PROCESSING` 表示抢购请求已受理。回执返回时，数据库事务可能已经提交，也可能仍在排队。客户端通过订单号查询实际状态。

```mermaid
flowchart TB
    Req["用户发起抢购<br/>POST /activities/{id}/seckill"] --> Lua{"seckill.lua 原子校验<br/>时段 · 购买标记 · 库存"}
    Lua -->|"条件不满足"| Rej["返回 HTTP 409<br/>未开始 / 已结束 / 已售罄"]
    Lua -->|"已有购买标记"| Dup["返回原订单号 + PROCESSING<br/>不扣库存、不重发消息"]
    Lua -->|"首次预扣通过"| Pre["Redis 原子扣减并登记 pending<br/>落库结果需通过查询确认"]

    Pre --> Ack["同步返回订单号与 PROCESSING<br/>受理回执非数据库状态"]
    Pre --> MQ["异步投递下单消息<br/>SEND_OK 回调才删 pending"]
    MQ -->|"失败或结果不明"| Retry["保留 pending：窗口内补投<br/>超窗转 failed 交对账"]
    MQ --> Ins["消费者批量插单并合并扣库存<br/>提交 MySQL 本地事务"]
    Ins --> U["MySQL 订单创建：status = 1 待支付<br/>默认支付有效期 20 分钟"]

    U --> Pay["截止前条件支付命中<br/>status = 2 已支付（终态）"]
    U --> Can["主动取消或到期超时取消<br/>进入统一取消入口"]
    Can --> TxC{"取消结果"}
    TxC -->|"已是终态"| Keep["已取消返回成功 · 已支付返回冲突"]
    TxC -->|"提交成功"| MyOk["MySQL 订单变为 4 并恢复库存"]
    MyOk --> Rel["释放消费者异步执行 Lua<br/>核对购买标记归属"]
    Rel --> ReOk["删标记并恢复 Redis 库存<br/>此后可再次参与同场抢购"]
    TxC -->|"结果待确认"| Unc["主动取消返回 HTTP 202 · 查询订单确认"]

    classDef ok fill:#e3f4ee,stroke:#31795e,color:#114234
    classDef warn fill:#fff4df,stroke:#b17b35,color:#684410
    classDef endok fill:#eef2ff,stroke:#657ec8,color:#18336b
    classDef term fill:#f1f5f9,stroke:#64748b,color:#1e293b
    class Pre,Ack,MQ warn
    class U,MyOk,ReOk ok
    class Pay,Rel,Retry endok
    class Rej,Dup,Keep,Unc term
```

### 状态口径与转换边界

- **预扣成功与 `PROCESSING` 回执**：`seckill.lua` 返回 `0`（首次成功）或 `4`（重复购买）时，`SeckillService` 返回 `{ orderId, status: "PROCESSING" }`。此时只代表 Redis 预扣已完成，落库结果需通过查询确认——消费者可能尚未写入 MySQL（立即查询 `/orders/{orderId}` 返回 `404`、立即支付返回 `404`），也可能已完成落库。调用方应按订单号轮询查询接口，拿到 `status = 1` 后再发起支付或取消。
- **数据库订单状态（严格只有 4 个合法值）**：由 `tb_seckill_order` 的 `CHECK (status IN (1,2,4,5))` 约束与 `OrderStatus` 枚举定义，**没有状态 3**：
  - `1`（待支付）：下单事务提交后的初始状态，默认支付有效期 `20m`。
  - `2`（已支付）：支付条件 `status = 1 AND expire_time > NOW()` 命中后进入，调用支付返回 `PAID`，重复支付返回 `ALREADY_PAID`。
  - `4`（已取消）：用户主动取消（只要求本人订单为待支付）或超时取消（额外要求 `expire_time <= NOW()`）命中后进入。
  - `5`（创建失败）：仅由异常对账流程对确认未落库的订单补建占位，不参与支付和取消，不扣 MySQL 库存，不占有效订单唯一名额。
- **活动状态与阶段**：活动表 `status` 为 `0`（草稿）、`1`（已发布）、`2`（已关闭）；已发布活动的展示阶段 `phase` 由查询时刻计算为 `NOT_STARTED`、`RUNNING` 或 `ENDED`（时间区间 `[beginTime, endTime)`，到达结束时刻即结束）。

## 特色技术实现

### 1. Lua 内订单号生成与数值精度处理

Redis Lua 用双精度浮点数表示数值。为避免超过 `2^53 - 1` 的订单号丢失精度，脚本分段计算高低位并拼成十进制字符串。Java 内部使用 `long`，HTTP 和消息 JSON 将订单号序列化为字符串。

<details>
<summary>分段公式、序列化与跨 UTC 零点处理</summary>

- **位布局与分段时间纪元**：订单号高 32 位为当前 UTC 秒数相对 `2026-01-01 00:00:00 UTC`（时间戳 `1767225600`）的差值，低 32 位为同一 UTC 日内跨活动共享的递增序列（`seckill:icr:order:YYYY-MM-DD`）。重复购买或售罄分支直接返回，不递增序列；写入前校验序列未超过 `4294967295`，防止溢出污染时间位。
- **Lua 分位计算避免精度丢失**：`seckill.lua` 不把 `seconds * 2^32 + sequence` 作为整体浮点数计算，而是拆成 `low = seconds * 967296 + sequence` 与 `high = seconds * 4294 + floor(low / 1000000)`，保证各段乘积远小于 `2^53`；再用 `string.format("%.0f%06d", high, low % 1000000)` 拼成十进制字符串输出。
- **跨语言字符串序列化与 Java `long` 存储**：Lua 分段算出十进制字符串后经 `OrderReservationRedis` 以 `String` 返回，`SeckillService` 的 HTTP 回执 `Receipt(String orderId, String status)` 也保持字符串；进入消息时 Java 通过 `Long.parseLong(orderNo)` 构造 `OrderCreateMessage`（字段为 **`long orderId`**），在 Java 内部以 64 位整数存储和比较。跨进程传递再做字符串保护：`orderId` 通过 `@JsonSerialize(using = ToStringSerializer.class)` 输出为 JSON 十进制字符串（反序列化还原为 `long`，同时 `application.yml` 配置 `jackson.deserialization.accept-float-as-int: false` 拒绝把浮点数强转为整数订单号）；Redis `pending`/`failed` 成员统一为字符串 `userId:orderId`（`OrderCreateMessage.parse` 校验分隔符与规范格式）。`cancel_order.lua`、`compensate.lua` 只比较字符串订单号，不做 `tonumber` 转换。
- **跨零点日期对齐**：Java 侧 `OrderReservationRedis` 先按本地 UTC 日期传序列键对应天数，Lua 用 `TIME` 读取 Redis 当天日期比对；跨 UTC 零点不一致时返回 `{7, redisDay}` 且不写任何数据，Java 用返回的正确日期换键**仅重试一次**。
- **适用边界**：全局日序列键与活动键未共享哈希槽标签，当前设计依赖**单机 Redis**；订单号可反推预扣秒级时间，异步消费落库顺序可能与订单号顺序不同，活动期间不能重置序列计数器。

</details>

源码入口：[seckill.lua](src/main/resources/lua/seckill.lua) · [OrderReservationRedis](src/main/java/com/seckill/redis/OrderReservationRedis.java) · [RedisIdWorker](src/main/java/com/seckill/redis/RedisIdWorker.java) · [OrderCreateMessage](src/main/java/com/seckill/mq/message/OrderCreateMessage.java) · [SeckillService](src/main/java/com/seckill/service/SeckillService.java)

### 2. 预扣成功后的宕机恢复与 ZSet 补投机制

Lua 将库存预扣与待投递登记放在同一脚本中。应用在投递前宕机时，补投任务仍能找到记录。生产者收到 `SEND_OK` 后清理 `pending`，超出补投窗口的记录则转入 `failed` 对账。

<details>
<summary>活动扫描、领取顺延与订单年龄计算</summary>

补投任务 `PendingRetryJob` 的执行步骤：

1. **活动索引扫描**：发布活动时 `publish.lua` 将活动 ID 写入全局 ZSet `seckill:activities`（分值为活动结束毫秒时间戳）。任务每轮间隔 1 秒（`scan-interval-ms: 1000`）用 `ZSCAN`（`COUNT 100` 为扫描提示）遍历活动索引，活动结束且 `pending` 为空时才由脚本清理索引。
2. **原子领取与顺延**：`claim.lua` 核对活动仍在索引中，用 `ZRANGEBYSCORE` 取出 `score <= now` 的最多 500 条到期记录，在**同一脚本内**用 `ZADD` 把它们的下次领取分值顺延到 `now + 5s`，不先删除成员——即使 Java 进程随后崩溃，记录仍在 `pending` 中等待下次领取。
3. **订单年龄保守下界估算**：`RedisIdWorker.latestCreatedMillis(id)` 返回 `((id >>> 32) + BEGIN_TIMESTAMP + 1) * 1000`，即预扣所在 UTC 秒的**下一秒起始时间戳**。`PendingRetryJob` 用本轮领取快照时间 `batch.nowMillis()` 减去该值得到 `ageMillis`——因真实预扣发生在该秒内任意毫秒，该估算值是**真实年龄的保守下界**（按毫秒计，比实际年龄小 1～1,000 ms），只有下界也达到 30,000 ms 才判超窗，避免把临界未满窗口的订单提前转移。
4. **窗口内重投与超期转移**：年龄下界小于 30 秒（`retry-window`）时**复用原订单号**重新投递，重复消费交给数据库约束兜底；年龄下界达到 30 秒时调用 `move_failed.lua`：先核对当前 `ZSCORE` 是否仍等于本轮领取后的分值（若成功回调已删除或已被其他实例重新领取则返回 0 跳过），匹配时**先 `ZADD` 写入 `failed` 集合再 `ZREM` 移除 `pending`**，即使中途异常也有 `pending` 可重试。

</details>

> **边界说明**：若生产者已收到 `SEND_OK` 并清除了 `pending`，但消费者持续失败（重试 3 次后进入 RocketMQ 死信队列），Redis 的 `failed` 集合**不会自动收录**这类消息。因此排查缺单时需要同时检查 `pending` 集合、`failed` 集合、异常核对 Topic 以及消费者组对应的 `%DLQ%` 死信 Topic。

<details>
<summary>成功回调与补投并发时的处理</summary>

**并发竞争与调度资源边界**：

- **确认回调与补投/转移的竞争**：`claim.lua` 只是顺延 `pending` 分值而非删除成员；领取后若生产者的 `SEND_OK` 回调已并发删除该记录（或另一实例已按新分值再次领取），`move_failed.lua` 比对当前 `ZSCORE` 与本轮领取快照分值不一致会直接返回 `0` 跳过转移。单条成员解析失败或转移抛异常会被捕获并记录 `log.error`，继续处理同批后续成员。
- **共享调度线程池容量**：`application.yml` 配置 `spring.task.scheduling.pool.size: 2`（源码注释明确目的是避免对账扫描阻塞每秒补投）。补投（`fixedDelay` 1 秒，上一轮结束后计时）、对账（60 秒）和超时扫描（30 秒）共用该调度池——容量设为 2 能降低长耗时对账扫描对高频补投的阻塞影响，但它们仍共享有限线程而非各自独占专用池，长任务重叠时仍可能相互影响。

</details>

源码入口：[PendingRetryJob](src/main/java/com/seckill/job/PendingRetryJob.java) · [PendingOrderRedis](src/main/java/com/seckill/redis/PendingOrderRedis.java) · [claim.lua](src/main/resources/lua/claim.lua) · [move_failed.lua](src/main/resources/lua/move_failed.lua) · [OrderCreateProducer](src/main/java/com/seckill/mq/producer/OrderCreateProducer.java)

### 3. 分组批量插单、合并扣库存与分级冲突降级

消费者先按活动分组，在同一事务内批量插单、合并扣库存。唯一键冲突时先核对订单身份，再补插缺单。库存不足或再次冲突时逐笔处理，已提交的订单在重试时按身份去重。 默认每次拉取最多 32 条，消费批次上限 20 条，拉取间隔 60 ms。三项均可配置，间隔设为 0 时立即拉取。选型依据见[实验 C](#实验-c其他性能对照与瓶颈分析)。

处理流程与事务边界：

<details>
<summary>分组事务、冲突补插与异常消息处理</summary>

- **去重与分组**：消息先严格反序列化为 `OrderCreateMessage`（开启 `FAIL_ON_TRAILING_TOKENS`，拒绝夹带多余 JSON 内容），按整条记录去重后按 `activityId` 分组，保持组内顺序。编排方法本身不加外层事务，每个活动分组独立提交事务。
- **单笔与批量分支**：组内只有 1 条时走单条 `createOrder`；多条时走 `createOrders`——先校验所有消息属于同一活动，共享一次 `findOrderTerms` 查询商品、秒杀价和数据库 `NOW()` 时间，一次 `<foreach>` 多行插入并核对插入行数必须等于消息数，再执行 `UPDATE tb_seckill_activity SET stock = stock - #{count} WHERE id = #{id} AND #{count} > 0 AND stock >= #{count}` 合并扣库存。任一步不符或扣减返回非 1 即抛异常触发整个事务回滚。
- **沿用预扣资格**：订单创建查询只按活动 ID 取商品和价格，不以消费时刻的活动库存或活动是否已结束作为拒绝理由——Redis 已受理的预扣，即使落库时活动已结束也允许正常建单。
- **冲突分级处理**：
  - 批量遇到 `DuplicateKeyException`：整组已回滚，用 `findIdentities` 一次 `IN` 批量查出这些订单号的已存在 `OrderCreateMessage`（`record` 的 `equals` 严格比较 `orderId`、`activityId`、`userId` 三个字段）。三字段完全一致视为重复消息跳过（**不再扣库存、不再发超时提醒**）；同订单号但用户或活动不一致（同号异身份）转入异常核对 Topic（`IDENTITY_CONFLICT`）；尚未落库的 `missing` 集合再执行一次批量插入。
  - 库存不足（`StockInsufficientException`）或二次补插仍冲突/不足：进入 `degrade` 逐条独立事务降级。单笔订单若仍有唯一冲突（如撞 `(user_id, activity_id, active_flag)` 有效单名额）且查不到同身份订单、或身份不一致、或 MySQL 库存不足，分别按 `UNIQUE_CONFLICT` / `IDENTITY_CONFLICT` / `STOCK_INSUFFICIENT` 转入异常核对 Topic。
  - **部分成功后的重试幂等与确认策略**：降级时单笔数据库异常用 `merge` 合并（保留首个异常，后续挂到 `addSuppressed`）并继续处理后续订单，单个活动分组的异常也不中断同批次其他活动分组；所有分组处理完后若有未解决异常才统一抛出，消费者返回 `RECONSUME_LATER`（`maxReconsumeTimes = 3`，重试耗尽进死信）。重试时已提交订单因主键冲突且身份一致被直接过滤，不再扣库存、也不再进入 `committed` 列表触发重复提醒，保证部分成功后的重试幂等。
  - **非法消息载荷隔离与坏消息确认**：`consumeBatch` 用开启 `FAIL_ON_TRAILING_TOKENS` 的 Jackson reader 逐条解析——消息体为空、JSON 格式错误、字段非正数（`OrderCreateMessage` 紧凑构造器校验）或夹带尾随 JSON 内容都落入坏消息分支，单独调用 `OrderConflictProducer.sendMalformed` 转移（原因 `MALFORMED`）。坏消息**不转发原始未知载荷**，只记录 Broker 坐标（`topic:brokerName:queueId:queueOffset:msgId`）作为 `sourceId` 和消息键供人工定位。
  - **异常转移本身必须确认**：`OrderConflictProducer` 使用同步 `syncSend` 并要求 `SEND_OK`，未确认时抛 `IllegalStateException`；坏消息转移失败或正常分组有未解决异常都会令本次拉取整体返回 `RECONSUME_LATER`，保留原消息重投资格。异常 Topic 在构造器启动时强校验：必须独立于下单 Topic、不能含 `:` 分隔符或首尾空白。
- **超时提醒合并**：每组事务完成后只对本次实际 `committed` 的新订单合并发送一条包含 `orderIds` 数组的延迟消息（消息内强制非空且去重），降级场景也只收集成功提交的订单；提醒发送失败只记日志，可由已启用的超时扫描兜底。

</details>

源码入口：[OrderCreateConsumer](src/main/java/com/seckill/mq/consumer/OrderCreateConsumer.java) · [OrderTransactionService](src/main/java/com/seckill/service/OrderTransactionService.java) · [ActivityMapper](src/main/java/com/seckill/mapper/ActivityMapper.java) · [SeckillOrderMapper](src/main/java/com/seckill/mapper/SeckillOrderMapper.java) · [OrderConflictProducer](src/main/java/com/seckill/mq/producer/OrderConflictProducer.java)

### 4. 有效订单唯一约束与异常订单对账补偿

订单表通过数据库层面的约束把「一人一单」和「取消/失败后允许复购」统一起来：

```sql
active_flag TINYINT GENERATED ALWAYS AS (CASE WHEN status IN (1, 2) THEN 1 ELSE NULL END) VIRTUAL,
UNIQUE KEY uk_user_activity (user_id, activity_id, active_flag)
```

唯一索引允许多行 `NULL` 共存。订单取消（4）或创建失败（5）后，数据库释放有效订单名额。用户还需等 Redis 清除原购买标记才能复购。原订单号仍占用主键，迟到消息无法再次插单。

`ReconciliationJob` 扫描 `failed` 集合。缺单时，`OrderReconciliationService` 先独立提交失败占位记录，再执行 Redis 补偿。即使补偿中断，下一轮也能根据已提交的失败状态继续处理。

<details>
<summary>对账调度、状态分派与补偿条件</summary>

- **调度与锁**：对账默认关闭（`SECKILL_RECONCILIATION_ENABLED`），开启后每 60 秒运行一轮，使用 Redisson 非阻塞 `tryLock`（键 `seckill:lock:reconciliation`）保证多实例只有一个执行。直接 `SCAN seckill:failed:*` 而不依赖活动发布索引，因此活动结束并从索引移除后遗留的异常记录仍会被发现。跨活动每批累积最多 500 条，尾批同样处理；同批内重复订单 ID 直接跳过并记录冲突。
- **批量预取与单笔隔离**：按主键 `IN` 一次批量查出订单的 `id, user_id, activity_id, status`，仅对缺单的活动批量补查一次活动信息；单笔处理异常不影响同批其他记录，且批次查询失败整批留待下轮。
- **按 MySQL 实际状态分派**（`OrderReconciliationService` 先按主键批量预取 `id, user_id, activity_id, status` 后逐条分派）：

| MySQL 核对结果 | 数据库侧动作 | Redis 侧动作 | 设计原因与保护条件 |
| --- | --- | --- | --- |
| 订单不存在（缺单） | 用活动商品、秒杀价与活动结束时间插入 `status = 5` 失败占位单（`expire_time = 活动结束时间`，不扣 MySQL 库存） | 随后执行 `compensate.lua` 补偿分支 | `expire_time` 取结束时间避免被超时任务误扫为待支付单；若插入撞 `DuplicateKeyException`，重新 `selectById` 复查，按已提交记录的身份和状态重新分派 |
| 状态为 `1` 待支付、`2` 已支付、`4` 已取消 | 不修改订单（实际已正常落库；若曾取消，库存已由取消事务恢复） | 执行 `clear_failed.lua`，核对分值未变后仅删除 `failed` 成员 | 只清理异常队列标记，不重复返还库存 |
| 状态为 `5` 创建失败 | 不重复插入（已存在失败占位） | 执行 `compensate.lua` 补偿分支 | 对应首轮已提交占位但 Redis 补偿中断的记录，补偿脚本幂等条件支持重入 |
| 三字段身份不一致或状态非法 | 不改库 | 保留 `failed` 记录并记录错误日志 | 不盲目按异常信息还库存，留待人工核查 |

- **补偿脚本的幂等保护（`compensate.lua`）**：必须同时满足三个条件才返还库存——① `failed` 成员分值等于本轮扫描快照分值（防止另一轮已处理或记录已更新）；② 活动 `stock` 字段合法且加一后不超过 `INT` 上界；③ `buyers` 中的购买标记仍存在且**等于本次失败的原订单号**。全部通过后才 `HDEL` 购买标记、`HINCRBY` 库存 +1、`ZREM` 异常成员（三步原子执行，先删标记再加库存）。
- **为什么刻意不用大事务**：`OrderReconciliationService` 明确不加事务注解——MySQL 的 `status = 5` 插入必须**先独立提交**，之后才执行 Redis Lua 补偿。如果两者包在同一个大事务里，事务后段异常导致 MySQL 回滚时，Redis 已返还的库存无法随事务回滚，会造成超卖。

</details>

源码入口：[ReconciliationJob](src/main/java/com/seckill/job/ReconciliationJob.java) · [OrderReconciliationService](src/main/java/com/seckill/service/OrderReconciliationService.java) · [OrderCompensationRedis](src/main/java/com/seckill/redis/OrderCompensationRedis.java) · [compensate.lua](src/main/resources/lua/compensate.lua) · [clear_failed.lua](src/main/resources/lua/clear_failed.lua) · [001_init.sql](sql/001_init.sql)

### 5. 取消后复购时旧订单补偿的隔离设计

取消事务提交后，MySQL 释放有效订单名额。活动期间，若 `cancel_order.lua` 还未移除 `buyers` 中的标记，重复抢购仍返回 `{4, 原订单号}`。完成释放后才能复购。

「用户取消订单 A 并完成释放后马上复购生成订单 B，此时订单 A 的迟到释放消息或失败补偿到达」是高并发秒杀最容易误还库存的场景。系统通过三层独立校验隔离旧单影响：

1. **MySQL 名额层隔离**：订单 A 取消后 `active_flag` 变为 `NULL`，不再占用唯一索引名额，订单 B 正常插入。订单 A 的迟到下单消息携带的是订单 A 的订单号，主键冲突后核对三元组发现已存在直接幂等跳过，既不会扣库存也不会误改订单 B。
2. **购买标记归属校验**：Redis `buyers` Hash 存储的是 `userId -> 当前生效订单号`。用户复购订单 B 后，该键值已变为订单 B 的订单号：
   - 取消释放脚本 `cancel_order.lua` 发现标记订单号与参数原订单号不等时返回 `0`（`STALE_ORDER`），**保留新标记且不增加库存**。
   - 补偿脚本 `compensate.lua` 发现标记与失败原订单号不符时返回 `-1`（上层映射为 `REVIEW`），保留 `failed` 记录供人工核查，同样**不加库存**。
3. **ZSet 分值快照校验**：清理或补偿前还会比对 `failed` 成员当前的 `score` 是否与本轮扫描时一致（`clear_failed.lua` 与 `compensate.lua` 第 3 步）。若记录在处理间隙被其他任务重新转移或更新，分值变化会导致返回 `0`（`SKIPPED`）直接跳过，避免处理到非本轮快照的旧状态。

<details>
<summary>库存释放脚本返回码与重试策略</summary>

释放消费者的完整返回码分支（`OrderReleaseRedis.Result` → `OrderReleaseConsumer` 处理）如下：

| Lua 返回值 | `Result` 枚举 | 触发场景 | 消费者处理动作与日志 |
| ---: | --- | --- | --- |
| `1` | `RELEASED` | 购买标记存在且订单号与原订单一致 | 原子 `HDEL` 购买标记并库存 +1（保留活动键原绝对过期时间），正常确认消费（`log.info`） |
| `0` | `STALE_ORDER` | 标记属于复购后的新订单号 | 记录 `log.warn` 日志并确认消费（ACK），**保留新标记且不加库存** |
| `-1` | `MARKER_MISSING` | 购买标记不存在（通常是脚本已执行过但 ACK 丢失导致重投） | 按重复释放确认处理，记录 `log.warn` 日志并确认消费（ACK），**不凭标记缺失盲目加库存** |
| `-2` | `ACTIVITY_MISSING` | 活动缓存 Hash 不存在（脚本不重建缓存） | 查 MySQL 核对 `endTime + retention`（默认 24h）：已过保留期视为自然过期记录日志跳过；未过保留期记录 `log.error` 并抛异常进入重试（最多 3 次）/死信核对 |
| `-3` | `REVIEW` | 参数格式、Redis 键类型或库存数值字段非法/超界 | 记录 `log.error` 错误日志并抛 `IllegalStateException`，进入有界重试（最多 3 次）/死信留待人工核查（项目未接入独立自动告警平台，依靠错误日志与异常队列核查） |

</details>

源码入口：[OrderReleaseConsumer](src/main/java/com/seckill/mq/consumer/OrderReleaseConsumer.java) · [OrderReleaseRedis](src/main/java/com/seckill/redis/OrderReleaseRedis.java) · [cancel_order.lua](src/main/resources/lua/cancel_order.lua) · [compensate.lua](src/main/resources/lua/compensate.lua) · [002_active_order.sql](sql/002_active_order.sql)

### 6. 支付与取消竞争、事务消息与超时兜底配合

支付与取消使用 MySQL 条件更新竞争同一行，数据库时间 `NOW()` 决定支付是否过期。取消事务同时更新订单和 MySQL 库存，Broker 回查只读订单状态。延迟提醒与定时扫描共用取消入口。

<details>
<summary>条件更新、事务提交与只读回查</summary>

- **支付原子更新**：`markPaid` 执行 `UPDATE ... SET status = 2, pay_time = NOW() WHERE id = ? AND user_id = ? AND status = 1 AND expire_time > NOW()`。影响行数为 0 时再查订单状态分类：已支付返回 `ALREADY_PAID`，已取消/创建失败返回冲突；若查到仍是待支付但未通过时间条件（说明刚好过期），则主动调用一次 `TIMEOUT` 取消入口补救关单，返回 `EXPIRED`。
- **统一取消入口与预查边界**：`SeckillOrderService.cancel` 预查订单只用于校验归属（主动取消必须本人订单）、拦截已终态订单以及构造携带可信 `userId, activityId` 的 `OrderCancelMessage`，注释明确「不能用预查结果裁决并发」；真正并发裁决发生在本地事务内的 `cancelUnpaid` 条件 UPDATE（超时原因额外拼接 `AND expire_time <= NOW()`）。超时取消若 `NOW()` 未到期直接返回 `NOT_DUE`，因此提前到达的延迟提醒不会提前关单。
- **RocketMQ 事务消息保证取消与消息一致**：
  - 使用专用模板 `OrderCancelRocketMQTemplate`（`@ExtRocketMQTemplateConfiguration` 独立事务生产组），与普通下单生产者隔离。
  - 监听器 `executeLocalTransaction` 从消息体解析 `OrderCancelMessage`（不依赖只存在单机内存的 `arg` 参数），通过独立 Bean 的 `@Transactional` 代理调用 `cancelOrder`（监听器自身不开事务、不在事务里访问 Redis）。本地事务中 `cancelUnpaid` 命中 1 行才执行 `restoreStock`（`stock < initial_stock` 防超上限），库存恢复影响行数不为 1 时抛 `RestoreRejectedException` 整体回滚。
  - 返回值分支：事务提交成功返回 `COMMIT`；条件更新 0 行、库存恢复明确拒绝或消息解析失败返回 `ROLLBACK`；其他提交阶段不明异常返回 `UNKNOWN` 交由 Broker 回查。
  - **回查不重做副作用**：`checkLocalTransaction` 只查询数据库当前状态，不在回查中重新执行取消 SQL，避免回查与超时重试叠加产生副作用。身份一致且已取消返回 `COMMIT`；用户/活动不匹配或状态为已支付、创建失败返回 `ROLLBACK`；仍为待支付、订单不存在或查库异常返回 `UNKNOWN` 等待下次回查。

</details>

<details>
<summary>支付与取消接口的 HTTP 状态及响应体</summary>

成功响应包含 `success=true` 和结果字段 `data`。失败或待确认时返回 `success=false` 和 `errorMsg`，Jackson 按 `non_null` 配置省略空字段。

| 接口 | 结果枚举 | HTTP 状态码 | 响应体内容与含义 |
| --- | --- | ---: | --- |
| 支付 `pay` | `PAID` / `ALREADY_PAID` | 200 | `data` 为 `"PAID"` 或 `"ALREADY_PAID"`（`success=true`） |
| 支付 `pay` | `CANCELLED` / `FAILED` / `EXPIRED` | 409 | `errorMsg` 分别为 `"订单已取消"` / `"订单创建失败"` / `"订单已过期"` |
| 支付 `pay` | `NOT_FOUND`（含非本人订单） | 404 | `errorMsg` 为 `"订单不存在"` |
| 取消 `cancel` | `CANCELLED` / `ALREADY_CANCELLED` | 200 | `data` 为 `"CANCELLED"` 或 `"ALREADY_CANCELLED"`；仅代表 MySQL 取消与库存恢复已提交，**Redis 释放仍异步进行** |
| 取消 `cancel` | `PAID` / `FAILED` | 409 | 已支付或创建失败。预查已确认终态时不会发送半消息。 |
| 取消 `cancel` | `NOT_DUE` | 409 | `errorMsg` 为 `"订单尚未到期"`（仅超时取消路径要求已到期；本人主动取消待支付单不要求到期） |
| 取消 `cancel` | `UNKNOWN` | **202** | 发送结果为空、发送状态非 `SEND_OK`、事务结果未知，或回滚后复查仍无法确认。返回 `errorMsg="取消结果待确认，请查询订单"`，客户端应查询订单状态。 |
| 取消 `cancel` | `UNAVAILABLE` | 503 | 取消生产者未装配，或发送抛出异常且复查仍为待支付。返回 `errorMsg="取消服务暂不可用，请稍后重试"`。 |
| 取消 `cancel` | `NOT_FOUND`（订单不存在或非本人） | 404 | `errorMsg` 为 `"订单不存在"` |

支付因过期未命中时，服务尝试触发一次超时取消。若发现并发支付已成功，返回 `ALREADY_PAID`，否则返回 `EXPIRED`（409）。过期响应本身不能证明取消已提交。

</details>

<details>
<summary>延迟提醒、扫描游标与兜底条件</summary>

- **超时关闭双通道（提醒 + 扫描）**：
  - **延迟提醒加速**：`OrderTimeoutProducer` 使用独立延迟 Topic（默认延迟等级 15 对应 20 分钟，非法等级回退 15，部署需核对 Broker 的延迟等级配置），对每组新提交的订单通过 `asyncSend` 合并异步发送一条含 `orderIds` 的提醒（回调中非 `SEND_OK` 或异常仅记录 `log.error`/`log.warn`）。提醒只作加速手段，发送失败不重投该提醒消息，启用扫描和取消能力后由到期扫描兜底关单。
  - **到期扫描兜底**：`OrderTimeoutJob` 默认间隔 30 秒（开启云端取消后默认启用，`SECKILL_TIMEOUT_SCAN_ENABLED` 可覆盖）。每轮开始先取一次 `databaseNow()` 作为固定截止时间 `cutoff`，按 `(expire_time, id)` 升序使用 keyset 游标（非 OFFSET）分页读取，每批最多 500 条、每轮最多 20 批，游标按本批最后一条推进。单笔超时取消失败记录日志并继续本批其他订单，失败项由下轮重扫收敛。若部署多实例，至少需保留一个开启超时扫描的实例，否则处理失败的提醒可能无法再次触发。

</details>

源码入口：[SeckillOrderService](src/main/java/com/seckill/service/SeckillOrderService.java) · [OrderTransactionService](src/main/java/com/seckill/service/OrderTransactionService.java) · [OrderCancelProducer](src/main/java/com/seckill/mq/producer/OrderCancelProducer.java) · [OrderCancelRocketMQTemplate](src/main/java/com/seckill/mq/config/OrderCancelRocketMQTemplate.java) · [OrderCancelTransactionListener](src/main/java/com/seckill/mq/transaction/OrderCancelTransactionListener.java) · [OrderTimeoutProducer](src/main/java/com/seckill/mq/producer/OrderTimeoutProducer.java) · [OrderTimeoutConsumer](src/main/java/com/seckill/mq/consumer/OrderTimeoutConsumer.java) · [OrderTimeoutJob](src/main/java/com/seckill/job/OrderTimeoutJob.java)

### 7. 活动发布的事务后缓存切换与库存保护

活动发布分为准备和激活两个阶段。数据库提交后才开放正式库存，重复发布保留已发生预扣的实时余量。

<details>
<summary>临时键切换、重复发布与详情查询</summary>

- **草稿与数据库条件更新**：创建草稿时初始库存与剩余库存设为相同值，此时 Redis 无库存键，活动详情返回 `404`。发布时执行 `UPDATE ... SET status = 1 WHERE id = ? AND status = 0`，只有第一个把草稿改为已发布的请求继续初始化缓存，重复发布幂等返回原活动 ID。
- **两阶段 Lua 发布（`publish.lua`）**：MySQL 事务内调用 `prepare` 阶段，只写临时键 `seckill:preparing:{id}`（保存 `beginTime, endTime, stock` 并设置活动结束后 24 小时的绝对过期时间）——事务未提交前正式抢购脚本完全读不到它；注册事务同步器在 `afterCommit` 后调用 `activate` 阶段，先 `ZADD` 全局活动索引，再用 `RENAMENX` 把临时 Hash 原子改名为正式活动 Hash（继承原绝对过期时间）。
- **重试与并发安全**：`activate` 阶段先检查正式键或临时键的字段是否合法（时间匹配、`stock` 非负且不超过初始库存、过期时间晚于活动结束），并发重复发布优先保留已开放正式 Hash 的实时余量，不会用初始库存覆盖已预扣的库存。若 `activate` 失败抛出 503，可重试发布触发切换，不会按数据库重新初始化库存。
- **详情查询防误导**：未结束活动展示库存只从正式 Redis Hash 读取；若活动未结束而库存键缺失，返回 `503` 而不是回退展示 MySQL 初始库存，避免把陈旧余量展示给用户。自然结束后展示数据库余量，若消息仍在异步落库中，数据库余量可能短暂高于 Redis 实际余量。

</details>

源码入口：[ActivityService](src/main/java/com/seckill/service/ActivityService.java) · [ActivityRedis](src/main/java/com/seckill/redis/ActivityRedis.java) · [publish.lua](src/main/resources/lua/publish.lua) · [001_init.sql](sql/001_init.sql)

## 性能优化与压测成果

各组实验的部署环境和负载不同，以下按组对比。完整实验条件和原始数据见[压测报告](perf/batch-orders.md)。

阅读前先区分四个指标：

- **HTTP QPS / HTTP 请求/秒**：请求总数除以首个请求发出到最后一个 HTTP 回执的时间。抢购接口在 Redis 预扣后**立即返回** `PROCESSING`，因此 HTTP QPS 高不代表订单已写入 MySQL。
- **预扣成功速率**：首笔至末笔首次预扣成功的时间窗口内每秒完成的订单数（不含重复请求，窗口略短于 HTTP 窗口，数值可能略高于 HTTP QPS）。
- **落库吞吐量**：成功订单数除以**首笔 Redis 预扣成功到最后一笔 MySQL 事务返回**的秒数，反映异步链路整体落库能力。
- **预扣至提交延迟**：按订单号关联同一 JVM 单调时钟的预扣时刻与事务代理返回时刻计算的逐单耗时（分位数采用向上取整位置，各阶段分位数不可直接相加）。

### 实验 A：热点库存竞争与批量下单优化（云端 RocketMQ）

**单笔事务的瓶颈与批量优化**

- **直接观测结果**：单笔组（消费上限设为 `1`）每轮 1,000 笔订单拆成 1,000 个消费任务批次，InnoDB 行锁等待次数中位数 **998 次**、累计行锁等待 **28,410 ms**；HTTP 响应 P95 中位数仅 **48 ms**，而「客户端拉回消息至进入业务处理」的 P95 中位数达到 **3,001.94 ms**。
- **瓶颈分析**　从消息拉回到解析完成，主要耗时来自消费任务排队、线程调度和解析。该订单的数据库锁等待发生在随后的事务阶段。结合 InnoDB 指标看，消费线程频繁竞争同一活动库存行，后续任务随之积压。
- **优化方法**　保持每次拉取上限 32 条、消费工作线程 20 个，将每次消费上限从 1 调至 20，按活动批量插单并合并扣库存。拉取间隔另见[万笔订单实验](perf/batch-orders.md#local-pull)。

**实验条件与口径**：

- **环境**：Windows 单机 Java 21 服务，JMeter 5.6.3 与 Docker Desktop 同机运行，应用与压测端最大堆各 384 MiB；独立 MySQL 8.4、Redis 7 容器，云端 RocketMQ 独立 Topic 与消费组。
- **负载与线程**：同一活动库存 1,000 件，50 个不同用户线程循环提交共 1,000 笔订单（每线程 20 次，收到回执后立即发下一笔，不等待落库）；20 个消费工作线程，每次拉取上限 32。
- **对照控制与轮数**：两组使用相同应用代码，临时副本仅增加计时代码和批次切换开关；两组均开启补投和超时提醒发送。每轮发布新活动，排除首笔约 13.85 秒的 Topic 冷启动探测和每组 1,000 单预热。正式执行顺序为**单、批、批、单、单、批**共 6 轮交错对照，下表取各组**三轮中位数**。

| 指标（各组三轮中位数） | 单笔组（消费上限 1） | 批量组（消费上限 20） | 变化幅度 |
| --- | ---: | ---: | --- |
| 预扣至提交 P95 | **3,111.64 ms** | **366.61 ms** | 下降约 **88.2%**（约 3,112 → 367 ms） |
| 预扣至提交 P50 | 1,842.11 ms | 277.61 ms | 下降约 84.9% |
| 预扣至提交 P99 | 3,209.90 ms | 418.70 ms | 下降约 87.0% |
| 落库吞吐量（单/秒） | **205.6** | **586.7** | 提升约 **185.4%**（约 2.85 倍） |
| InnoDB 行锁等待次数（每轮） | 998 次 | 79 次 | 减少约 **92%**（998 → 79，-92.1%） |
| InnoDB 累计行锁等待时间 | 28,410 ms | 3,780 ms | 下降约 86.7%（多线程重叠累计值，非墙钟） |
| 拉回至进入业务处理 P95 | 3,001.94 ms | 167.27 ms | 下降约 94.4%（排队与解析耗时缩短） |
| 提交至延迟提醒确认 P95 | 20.81 ms | 231.07 ms | 上升（批量提交后提醒集中发送） |
| 预扣至提醒确认整体 P95 | 3,131.70 ms | 487.20 ms | 仍下降约 84.4% |
| **HTTP 响应 P95** | 48 ms | 61 ms | 基本持平（无提速） |
| **HTTP 请求/秒（HTTP QPS）** | **694.9** | **664.9** | **未提速，微降约 4.3%** |

可以看到：**本次优化显著降低了异步落库延迟并提高了落库吞吐，但 HTTP 接口吞吐量并未提升**——这符合设计预期，因为瓶颈在数据库端，而接口层本来就早已返回。

数据一致性核对：含探测与预热在内共核对 **8,001 笔**订单，每笔恰好提交一次、收到一次提醒发送确认；各轮 Redis 与 MySQL 库存均归零，购买标记数与订单数一致，`pending` 清零。

<details>
<summary><strong>展开查看 6 轮交错运行的原始数据与统计方法</strong></summary>

| 执行顺序 | 消费上限 | 实际消费任务批次 | 行锁等待次数 | 预扣到提交 P95 (ms) | P99 (ms) | 落库单/秒 | HTTP 请求/秒 |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 1 | 1000 | 998 | 3,111.64 | 3,209.90 | 205.6 | 585.8 |
| 2 | 20 | 88 | 84 | 366.61 | 450.26 | 584.0 | 646.8 |
| 3 | 20 | 81 | 75 | 388.55 | 418.70 | 586.7 | 664.9 |
| 4 | 1 | 1000 | 998 | 3,457.32 | 3,575.41 | 203.1 | 715.8 |
| 5 | 1 | 1000 | 998 | 2,880.77 | 2,995.25 | 227.8 | 694.9 |
| 6 | 20 | 81 | 79 | 335.92 | 352.49 | 648.9 | 729.9 |

统计方法：用订单号关联 JVM 内单调时钟事件（Redis 预扣返回后调生产者前、发起发送、客户端拉取返回、反序列化完成、事务代理返回、提醒确认）；落库吞吐 = 成功订单数 ÷ 首笔预扣至末笔提交秒数；InnoDB 行锁指标取每轮 MySQL 全局计数器 `Innodb_row_lock_waits` 与 `Innodb_row_lock_time` 的差值。完整说明见[压测报告原文](perf/batch-orders.md)。

</details>

### 实验 B：抢购接口吞吐量测试（每轮 20,000 次请求）

这组实验测试 HTTP 抢购接口本身在单位时间内的受理能力，分为「启用 RocketMQ 异步下单」和「仅 Redis 预扣（不发消息）」两种模式对照。

- **实验环境**：应用、JMeter 和 RocketMQ 中间件同机运行，启用 RocketMQ 的模式使用本地 Broker（拉取上限 32 条、拉取间隔 60 ms、消费批次上限 20 条）。实验将 Tomcat `accept-count` 设为 `1,000`。
- **并发与轮次**：每种模式先预热 1,000 次请求；正式每轮由 **100 个线程各发送 200 次（共 20,000 次）**，每轮使用独立活动，各执行 3 轮。
- **统计口径**：HTTP QPS = 请求总数 ÷ 首个请求发出至最后一个响应返回的秒数。

| 测试模式 | 第 1 轮 QPS | 第 2 轮 QPS | 第 3 轮 QPS | 三轮中位数 QPS | 最高 QPS | 最高吞吐轮 HTTP P95 | 数据一致性核对 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 启用 RocketMQ 异步下单 | 1,939.3 | 3,027.6 | 3,191.3 | **3,027.6** | **3,191.3** | 42 ms | 每轮 20,000 单全部落库，三轮共 60,000 笔，`pending` 全部清零 |
| 仅 Redis 预扣（不发 MQ） | 2,616.1 | 3,426.4 | 3,841.7 | **3,426.4** | **3,841.7** | 31 ms | 只产生 Redis 预扣记录（本组不对照 MySQL 落库） |

「仅 Redis 预扣」少了消息投递开销，接口 QPS 更高，但它不产生数据库订单；启用异步下单后接口中位吞吐为 **3,027.6 QPS**，同时把全部订单异步落库并保持 `pending` 清零。来源：[抢购接口复测](perf/batch-orders.md#http-retest)。

### 实验 C：其他性能对照与瓶颈分析

**1. RocketMQ 拉取间隔六档对照（本地 Broker 5.3.2，决定默认 60 ms 的依据）**

- 环境：本地 RocketMQ **5.3.2** 单 Broker、4 个队列，100 个 JMeter 线程 × 100 次（每轮 10,000 单、活动库存 10,000），排除冷启动和 1,000 单预热；全局发压目标间隔 0.9 ms（约 1,111 请求/秒），拉取上限 32、消费上限 20、20 个消费线程。
- 方法：共用同一应用，按 **40 → 0 → 80 → 10 → 60 → 20 ms** 的非单调交错顺序各测 1 轮，降低固定执行顺序带来的环境偏差。

| 拉取间隔 (ms) | HTTP QPS | 落库单/秒 | 预扣到提交 P95 (ms) | 消费批次数 | 平均每批订单 | 行锁等待次数 |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 0 | 1,081.0 | 689.2 | 8,414.78 | 2,995 | 3.34 | 2,993 |
| 10 | 1,082.3 | 827.4 | 2,895.64 | 2,701 | 3.70 | 2,699 |
| 20 | 1,085.3 | **1,089.5** | 266.37 | 1,581 | 6.33 | 1,311 |
| 40 | 1,073.7 | 995.1 | 2,535.63 | 750 | 13.33 | 744 |
| 60 | 1,084.4 | 1,085.1 | **96.34** | 639 | 15.65 | 495 |
| 80 | 1,086.1 | 1,082.1 | 118.19 | 811 | 12.33 | 651 |

结论：20 ms 落库吞吐最高（1,089.5 单/秒），但只比 60 ms（1,085.1 单/秒）高约 **0.4%**，而 **60 ms 的预扣至提交 P95 和 P99（122.45 ms）均为六档最低**，消费批次最少、每批合并订单最多。80 ms 组因超过客户端 20 条消费上限触发拆分反而增加了批次数；40 ms 首轮可能受预热与资源波动影响 P95 偏高，报告如实保留。因此当前默认取 **60 ms**（详见[拉取间隔对照](perf/batch-orders.md#local-pull)）。

**2. 入口限速与突发流量、云端公网带宽瓶颈分析**

- **本地入口限速 vs 不限速（60 ms 拉取间隔）**：限速到入口约 1,090 预扣单/秒时，落库约 **1,085 单/秒**，预扣至提交 P95 为 **96 ms**。取消入口限速后四轮落库吞吐在 **1,073～1,550 单/秒**之间波动；最快一轮 HTTP QPS 达 **2,476.5**、预扣速率达 **2,547.9 单/秒**、落库 **1,549.6 单/秒**，但在末笔预扣完成时只落库了 **2,654 笔**，剩余 **7,346 笔**又耗时 **2.53 秒**才全部提交——说明入口短时吞吐超过异步消费能力时，积压会转移到消息链路中消化。
- **第二阶段优化：拉取间隔、拉取批次与云端公网带宽对照**：云端将客户端拉取上限分别设为 32、64、128 条各测两轮，由于 Broker 内存消息单次传输上限为 32 条，三组实际单次拉取均未超过 32 条，平均落库吞吐分别为 671.9、665.3、678.6 单/秒（拉取上限调至 128 无收益）。观测事实为：云端实例公网带宽为 **5 Mbps（约 0.625 MB/s）**，按消息体积估算 5,000 单和 10,000 单在满带宽下传输分别约需 **7 秒和 14 秒**，与实测落库窗口 **7.33 s** 和 **14.87 s** 接近；同时「消息发送至拉取」耗时占平均总耗时比例很高（见下）。切换到本地 Broker（拉取间隔 0 ms、上限 32）后两轮平均落库约 **722.5 单/秒**，但消费任务数从 **812 增至约 2,705**（拉取间隔小导致批次切碎），P95 均值反而从 **5.79s 升至 7.77s**。结合带宽估算、传输耗时区间与本地 Broker 对照，可以**合理推断**公网带宽和消费拉取节奏已成为影响大批量订单处理的重要因素（「发送至拉取」区间还包含 Broker 处理与排队、消费端拉取等待等时间，并非纯网络传输计时；实验未做独立网络监控或受控带宽注入，因此不断言带宽是唯一瓶颈）。详见[拉取与带宽对照](perf/batch-orders.md#local-pull)。

**3. 合并延迟提醒与 5,000 单集中到期测试**

- **提醒合并效果**：5,000 单正常下单、取消前 5,000 单下单、10,000 单大批下单三场（各重启独立环境单测一次），落库吞吐稳定在 **672.3～682.6 单/秒**（预扣至提交 P95 分别为 2.66s、2.73s、5.74s）。10,000 单仅产生 **751 条**合并超时提醒，平均每条覆盖 **13.3 单**，比逐单发送减少 **92.49%** 的提醒消息调用。分段均值显示 10,000 单中「发送至拉取」平均耗时 **3,630.98 ms**，占订单平均总耗时（**3,774.97 ms**）的 **96.2%**；同期该组 InnoDB 行锁等待仅 493 次、平均事务处理段（解析完成至提交）降到 **52.18 ms**。结合 5 Mbps 带宽估算与本地 Broker 对照，推测大批量场景下主要等待已转移到消息投递/拉取环节（该区间含 Broker 排队与消费拉取节奏），而非数据库事务处理本身。
- **5,000 单集中到期与并发取消**（支付期限临时设为 29 秒、提醒延迟等级 4 约 30 秒，保留默认 30 秒扫描）：从首批提醒进入消费到最后一次 Redis 释放返回共 **16.86 秒**（约 **296.6 单/秒**）；MySQL 取消事务提交到 Redis 释放返回 P95 仅 **33 ms**，耗时主要在批内逐单事务消息串行处理（同一提醒内等待前序订单 P95 1,099 ms）和库存行锁竞争。延迟提醒与扫描任务重叠时共触发 5,055 次本地事务尝试，靠 `status = 1` 条件更新只成功提交 **5,000** 次、其余 **55 次**条件未命中自动回滚——最终 5,000 单全部取消，两端库存精确恢复至 5,000、购买标记清零，无重复加库存。

以上 5,000 / 10,000 单实验与前文 1,000 单实验的并发参数、提醒方式不同，不能跨组直接比较；详细逐轮记录见[合并延迟提醒压测章节](perf/batch-orders.md)。

## 故障恢复与一致性验证

下表区分真实 Broker 联调、故障注入、数据库集成测试、消费者方法调用与单元测试。

<details>
<summary>五类测试的环境与验证范围</summary>

1. **真实 RocketMQ 联调**：应用连接真实 Broker/NameServer 与专用 Topic/消费组运行，通过配置切换（如临时改 NameServer 地址、调整支付期限与延迟等级、关闭扫描单独验证消息触发）观测端到端恢复。
2. **临时测试副本中的故障注入**：在不改主分支业务逻辑的前提下，复制工作区到临时副本注入特定故障（返回 `UNKNOWN`、Lua 执行成功后抛异常、人为阻断部分订单取消、人为把 `pending` 记录放回集合），再连接真实中间件做单次观测。这类场景验证的是「假设出现该故障点，恢复链路能否收敛」。
3. **真实 MySQL 和 Redis 集成测试**：`@SpringBootTest` 连接隔离的真实数据库与缓存，校验 Mapper SQL、Lua 原子脚本、本地事务提交/回滚与并发状态约束。
4. **直接调用消费者方法的测试**：部分上述集成测试直接调用 `consumer.onMessage(...)` 或 `consumer.processOrders(...)`（不经过 Broker 网络推送、拉取批次切分和客户端自动 ACK/重投机制），或用 Mockito 打桩模拟局部存储异常。
5. **Mockito 单元测试**：使用 `@ExtendWith(MockitoExtension.class)` 或纯桩对象隔离中间件，精确验证分支条件、参数契约与异常传播。

</details>

### 云端真实联调与故障注入实测结果

| 故障场景 | 处理机制 | 验证方式与证据类型 | 实际观测结果 |
| --- | --- | --- | --- |
| 首次发送和第一次补投均失败，随后恢复 Broker 连接 | `pending` 记录保留不删除，窗口内由补投任务复用原订单号重投 | 真实 RocketMQ 联调（配置切换：生产者临时指向不可达 NameServer 后恢复） | 从抢购请求到消费成功约 **11 秒**，订单可查询，`pending` 清零 |
| 模拟 `SEND_OK` 后清理丢失（人为放回同一条 `pending` 记录） | 重复消息再次投递到消费者，靠订单主键与身份核对幂等跳过 | 真实 RocketMQ 联调 + 临时副本人为放回记录（单次观测） | 云端共消费 **2 次**，MySQL 仅 **1** 单，MySQL 与 Redis 库存均从 10 降至 **9**（未重复扣减） |
| 生产者持续断连超过 30 秒补投窗口 | 超期后 `move_failed.lua` 按分值条件转移入 `failed` 集合，不盲目回补库存，留待对账 | 真实 RocketMQ 联调（持续断连观测） | 约 **31 秒**转入异常集合：`pending` 0 条、`failed` 1 条、MySQL 0 单且库存仍为 10、Redis 余量为 9，购买标记保留 |
| 主动取消后复购支付、另一张订单超时 | 条件更新控制状态流转，超时只作用于过期未支付订单 | 云端生命周期联调（配置切换：支付期限临时改 4 秒、延迟等级 2、关闭超时扫描单独验证提醒触发） | 约 **5 秒**触发超时取消；初始库存 100，最终 MySQL 和 Redis 均为 **99**，`pending` 清零 |
| 取消事务已提交但返回 `UNKNOWN` | Broker 对半消息发起事务回查，监听器只读库核对已取消状态后提交 | 真实 RocketMQ 联调 + 临时副本注入 `UNKNOWN`（单次观测） | 约 **22 秒**后 Broker 回查确认取消并提交消息，库存恢复 |
| Lua 完成 Redis 释放后、确认消费前抛出异常（消息重投） | `cancel_order.lua` 命中购买标记缺失分支（`-1`），按重复释放确认，不再加库存 | 真实 RocketMQ 联调 + 临时副本注入释放后异常（单次观测） | 重投后两端库存均为 **100**，未发生重复归还 |
| 批量合并提醒下部分订单取消失败 | 消费者逐单隔离异常不整批重投；`OrderTimeoutJob` 游标扫描兜底 | 真实 RocketMQ 批量提醒联调 + 临时副本人为阻断 12 笔取消（80 单合并为 18 条提醒） | 其余 **68** 笔正常关单；解除故障后下一轮扫描取消剩余 **12** 笔，两端库存均恢复到 **80** |

### 自动化测试矩阵与执行前提

测试源码位于 `src/test/java/com/seckill/`（共 **29 个测试类**）。下表列出关键测试场景、真实验证机制与核心断言；[perf/README.md](perf/README.md) **仅说明本地预扣压测脚本**，不包含 Maven 集成测试的运行说明，隔离测试的运行条件见表后说明。

| 测试场景 | 验证机制（中间件与调用方式） | 关键断言 | 测试源码 |
| --- | --- | --- | --- |
| **8 线程并发消息重放** | 真实 MySQL 集成测试（`@SpringBootTest`），`CountDownLatch` 同时放行 **8 个线程**并发调用 `consumer.processOrders(batch)` 处理同一批 2 条消息（直接调用方法，非真实 Broker 多线程投递） | 活动初始库存 2 且消息为 2 笔：8 线程结束后 MySQL 库存精确为 **0**、订单数精确为 **2**，且 `verifyNoInteractions(conflicts)`（未向异常 Topic 转移任何消息） | [OrderCreateConsumerDatabaseTest（`eightConcurrentReplaysCommitOnlyOneBatch`）](src/test/java/com/seckill/mq/consumer/OrderCreateConsumerDatabaseTest.java) |
| 消费者去重、冲突补插与降级 | 真实 MySQL 集成测试，直接调用 `onMessage` / `processOrders` 重放消息、制造库存不足与身份冲突 | 提交后及复购后重放不重复扣库存；冲突补插只补缺单；库存不足先回滚整批再逐条降级；同号异身份与库存不足转异常核对；降级部分成功时保留未解决异常抛出 | [OrderCreateConsumerDatabaseTest](src/test/java/com/seckill/mq/consumer/OrderCreateConsumerDatabaseTest.java) |
| **消息补投的并发边界** | **Mockito 单元测试**（隔离 ZSet 脚本与生产者） | ① 活动已结束但年龄 **29,999 ms**（仍在 30s 窗口内）正常按原订单号重投、不转异常；② 到达 **30,000 ms** 截止线且 `moveToFailed` 返回 `false`（模拟并发 `SEND_OK` 已清记录导致分值不符）时不重投生产者；③ 单条异常记录转移抛错不影响后续年轻订单正常补投 | [PendingRetryJobTest](src/test/java/com/seckill/PendingRetryJobTest.java) |
| Redis 层抢购并发安全 | 真实 MySQL/Redis 集成测试，多线程并发调用预扣 | 1,000 用户争抢 100 件库存不超卖；同一用户并发只保留一个购买标记；售罄后重复请求仍返回原订单号 | [ReservationConcurrencyTest](src/test/java/com/seckill/ReservationConcurrencyTest.java) |
| 失败占位与对账补偿并发 | 真实 MySQL + Redis 集成测试（部分直接调用对账/消费方法） | `FAILED` 占位不占复购名额；并发插单与对账竞争不错误还库存；MySQL 先提交后中断补偿时下一轮可继续；迟到消息与重复补偿不改已恢复库存；分值变更与新购买标记阻止旧补偿；Redisson 锁互斥与跨活动批处理 | [CompensationIntegrationTest](src/test/java/com/seckill/CompensationIntegrationTest.java) · [FailedOrderDatabaseTest](src/test/java/com/seckill/FailedOrderDatabaseTest.java) · [ReconciliationTest](src/test/java/com/seckill/ReconciliationTest.java) · [OrderReconciliationServiceTest（Mockito）](src/test/java/com/seckill/OrderReconciliationServiceTest.java) |
| 支付/取消竞争与库存恢复事务 | 真实 MySQL/Redis 集成测试 | 支付与取消并发只产生一种终态；恢复库存被拒整体回滚；数据库截止时间裁决支付与超时；释放后 ACK 丢失不重复加库存；复购后旧取消消息重放保留新标记和新库存；ZSet 领取顺延与迟到转移条件 | [OrderLifecycleConcurrencyTest](src/test/java/com/seckill/OrderLifecycleConcurrencyTest.java) · [OrderTransactionTest](src/test/java/com/seckill/OrderTransactionTest.java) · [PendingRetryTest](src/test/java/com/seckill/PendingRetryTest.java) |
| 生产者回调与坏消息/消费失败分支 | Mockito 或桩对象隔离外部依赖 | 非 `SEND_OK` 保留 `pending`；回调删 Redis 失败时保留补投去重兜底；事务失败向外传播、查库失败不错误确认成功 | [OrderCreateProducerCallbackTest](src/test/java/com/seckill/mq/producer/OrderCreateProducerCallbackTest.java) · [OrderCreateConsumerFailureTest](src/test/java/com/seckill/mq/consumer/OrderCreateConsumerFailureTest.java) |
| 接口 HTTP 状态码契约 | Mockito 打桩订单服务调用 Controller | 支付/取消结果准确映射到 HTTP 200 / 202 / 404 / 409 / 503 | [OrderLifecycleControllerTest](src/test/java/com/seckill/OrderLifecycleControllerTest.java) |

**隔离测试环境**

- 历史隔离环境全量回归记录为 141 项通过、无跳过。
- 直接运行 `mvn test` 默认会跳过由 `SECKILL_ORDER_TEST=true` 保护的破坏性用例。执行完整隔离测试需准备**一次性空 MySQL 测试库**（测试代码强制断言数据库名必须为 **`seckill_order_test`**）和**隔离 Redis**，配置 `SPRING_DATASOURCE_URL`、数据库凭据及 Redis 连接后设置 `SECKILL_ORDER_TEST=true`。**切勿对现有业务库或日常 Redis 执行**，上述云端真实联调与临时副本注入场景也不属于本地 `mvn test` 自动执行范围。

## 技术栈及实际用途

版本以 [pom.xml](pom.xml)（含父 POM 管理的依赖版本）、[compose.yaml](compose.yaml) 和[压测环境说明](perf/README.md)为准：

| 技术组件 | 实际版本 | 项目中的具体用途 |
| --- | --- | --- |
| **后端基础** · Java | 21 | 应用运行时；虚拟线程未强依赖，主要使用并发消费线程池与线程安全的编排逻辑 |
| **后端基础** · Spring Boot | 3.5.8 | 单体 Web 应用（`spring-boot-starter-web`）、参数校验（`validation`）、事务管理（`@Transactional`）与 `spring.task.scheduling` 定时调度 |
| **后端基础** · MyBatis-Plus（含 jsqlparser） | 3.5.15 | 数据访问与 Lambda 查询；批量多行插入、条件扣减库存与状态更新 SQL 写在 Mapper 注解中 |
| **后端基础** · Hutool / Lombok | 5.8.46 / 随 Spring Boot 管理 | 工具方法（如 `IdUtil.simpleUUID` 生成 32 位登录令牌、随机昵称）与编译期注解代码生成 |
| **数据存储** · MySQL | 8.4（镜像 `mysql:8.4`） | 用户、商品、活动与订单持久化；虚拟列 `active_flag` 唯一索引、`CHECK (status IN (1,2,4,5))`、条件 UPDATE 与 `NOW()` 时钟裁决 |
| **数据存储** · Redis | 7（镜像 `redis:7-alpine`，开启 AOF） | 一次性验证码与登录会话 Hash、活动库存 Hash、`buyers` 购买标记 Hash、`pending`/`failed` ZSet 及全局活动索引 |
| **并发协调** · Spring Data Redis（Lettuce） | 随 Spring Boot 管理 | 业务 Redis 读写与 Lua 脚本执行（`DefaultRedisScript` 原子调用） |
| **并发协调** · Redisson | 3.48.0 | 对账任务 `ReconciliationJob` 的非阻塞分布式锁 `seckill:lock:reconciliation` |
| **消息队列** · RocketMQ Spring Boot Starter | 2.3.6 | 自动装配 `RocketMQTemplate`、声明式 `@RocketMQMessageListener` 监听器与 `@ExtRocketMQTemplateConfiguration` 事务模板 |
| **消息队列** · RocketMQ Client（底层客户端） | 5.3.2（由 starter 父 POM 的 `rocketmq.version` 传递管理） | 实际的 `DefaultMQPushConsumer` 拉取间隔/批次参数设置、异步发送回调与事务消息回查接口 |
| **消息队列** · RocketMQ Broker | 本地实验 5.3.2 / 云端实例 | 承担下单 Topic、取消事务 Topic、固定延迟等级超时提醒 Topic 和异常核对 Topic（死信队列按 Broker 默认机制生成） |
| **测试工具** · JUnit 5 + Mockito | 随 `spring-boot-starter-test` 管理 | 单元测试、集成测试断言与局部异常注入（Mockito 校验交互次数与参数） |
| **测试工具** · JMeter / Python / Docker Compose | 5.6.3 / 3.12 / Compose v2 | 压测计划执行（`perf/reserve.jmx`）、自动构建与 Redis 核对脚本（`perf/baseline.py`、`perf/test_baseline.py`）及本地 MySQL/Redis 容器编排 |

## 快速启动

本地开发默认提供 `http://127.0.0.1:18089` 服务（默认只监听 `127.0.0.1`）。**默认模式**只验证活动发布与 Redis 预扣，不发送订单消息，消息补投默认关闭；**完整下单模式**通过 `--spring.profiles.active=cloud` 启动并显式开启消息消费、补投、取消、库存释放和超时扫描，需要一个可用的 RocketMQ NameServer、Broker 和独立的测试 Topic。

请使用**独立的测试库、独立 Redis 与测试 Topic**，不要在默认预扣模式跑过数据后直接把同一 Redis 切到云端发送消息。

<details>
<summary><strong>1. 生成本地配置并启动 MySQL、Redis 和后端</strong></summary>

准备 JDK 21、Maven 3.9+ 和 Docker Compose。在仓库根目录打开 PowerShell。首次运行脚本会生成本地 `.env`（随机 GUID 密码），`.gitignore` 已通过 `*.env` 忽略该文件；已有数据卷依赖其中的凭据，请保留该文件。**本地生成的 `.env` 包含数据库和 Redis 连接凭据，请妥善保存，避免提交至版本库。**

```powershell
if (!(Test-Path .env)) {
    @("MYSQL_ROOT_PASSWORD=$([guid]::NewGuid().ToString('N'))",
      "MYSQL_PASSWORD=$([guid]::NewGuid().ToString('N'))",
      "REDIS_PASSWORD=$([guid]::NewGuid().ToString('N'))",
      "MYSQL_PORT=13316","REDIS_PORT=16389","APP_PORT=18089") |
      Set-Content -Encoding ascii .env
}
docker compose up -d --wait
mvn package
```

`compose.yaml` 中的 `mysql:8.4` 只在**首次初始化空数据卷**时自动执行 [sql/001_init.sql](sql/001_init.sql)（已包含虚拟列唯一索引和状态 5）。新库不要重复执行迁移脚本；旧库升级先执行 `SHOW CREATE TABLE tb_seckill_order` 核对结构：仍是旧两列唯一索引时执行一次 [002_active_order.sql](sql/002_active_order.sql)，已有 `active_flag` 但 `CHECK` 仅支持状态 1/2/4 时再执行一次 [003_failed_order.sql](sql/003_failed_order.sql)。

默认启动（仅 Redis 预扣模式）：

```powershell
java -jar target/seckill-system-0.0.1-SNAPSHOT.jar
```

完整下单与履约模式（`cloud` profile，连接外部或独立的 RocketMQ）。以下环境变量也可写入本地私有配置文件，不要把真实地址与凭据提交到 Git：

```powershell
$env:ROCKETMQ_NAME_SERVER = Read-Host 'NameServer 地址（主机:端口）'
$env:SECKILL_ORDER_TOPIC = Read-Host '下单 Topic'
$env:SECKILL_ORDER_CONFLICT_TOPIC = Read-Host '异常核对 Topic'
$env:SECKILL_ORDER_PULL_BATCH_SIZE = '32'
$env:SECKILL_ORDER_PULL_INTERVAL_MS = '60'
$env:SECKILL_ORDER_CONSUME_BATCH_SIZE = '20'
$env:SECKILL_ORDER_CONSUMER_GROUP = Read-Host '测试消费组'
$env:SECKILL_ORDER_CONSUMER_ENABLED = 'true'
$env:SECKILL_RETRY_ENABLED = 'true'
$env:SECKILL_ORDER_CANCEL_TOPIC = Read-Host '取消 Topic'
$env:SECKILL_ORDER_CANCEL_PRODUCER_GROUP = Read-Host '取消事务生产组'
$env:SECKILL_ORDER_RELEASE_CONSUMER_GROUP = Read-Host '释放消费组'
$env:SECKILL_ORDER_TIMEOUT_TOPIC = Read-Host '超时 Topic'
$env:SECKILL_ORDER_TIMEOUT_CONSUMER_GROUP = Read-Host '超时消费组'
$env:SECKILL_ORDER_CANCEL_ENABLED = 'true'
$env:SECKILL_ORDER_RELEASE_CONSUMER_ENABLED = 'true'
$env:SECKILL_ORDER_TIMEOUT_CONSUMER_ENABLED = 'true'
$env:SECKILL_TIMEOUT_REMINDER_ENABLED = 'true'
$env:SECKILL_TIMEOUT_SCAN_ENABLED = 'true'
$env:SECKILL_RECONCILIATION_ENABLED = 'false'  # 按需开启异常订单自动对账
java -jar target/seckill-system-0.0.1-SNAPSHOT.jar --spring.profiles.active=cloud
```

启用前注意：

- 需预先在 Broker 创建下单、取消、超时提醒和异常核对四个 Topic。异常核对 Topic 不使用标签；异常消息在消息保留期内需人工处理，系统不会根据异常 Topic 自动回补库存。
- 超时提醒消息体使用 `orderIds` 数组。从旧版单 `orderId` 升级前需排空旧消息，或切换到新的提醒 Topic 与消费组。
- 若开启了延迟提醒，需核对 Broker 的 `messageDelayLevel` 配置：默认等级 15 对应 20 分钟支付期限，提醒晚到不会延长支付截止时间。
- 多实例部署时，至少保留一个开启 `SECKILL_TIMEOUT_SCAN_ENABLED` 的扫描实例，作为延迟提醒丢失或处理失败的兜底。

停止服务：前台应用按 `Ctrl+C`；执行 `docker compose stop` 可暂停 MySQL 和 Redis 容器并保留数据卷。

</details>

<details>
<summary><strong>2. 登录并获取本地测试会话（从 Redis 读取验证码）</strong></summary>

验证码接口不向响应体返回验证码（默认 6 位随机码，有效期 60 秒，一次性使用：只有验证码匹配才会原子删除，输错不会消耗正确验证码）。本地开发可直接从 Redis 读取测试验证码。另开一个 PowerShell 窗口执行：

```powershell
$base = 'http://127.0.0.1:18089/user'
$phone = '13900000001'
Invoke-RestMethod "$base/code?phone=$phone" -Method Post
$code = docker compose exec -T redis sh -c 'REDISCLI_AUTH=$REDIS_PASSWORD redis-cli --raw GET seckill:code:13900000001'
$body = @{phone=$phone; code=[string]$code} | ConvertTo-Json
$result = Invoke-RestMethod "$base/login" -Method Post -ContentType application/json -Body $body
Invoke-RestMethod "$base/me" -Headers @{authorization=$result.data}
```

</details>

<details>
<summary><strong>3. 创建并发布一场抢购活动</strong></summary>

继续使用上一步的 `$result` 和窗口。金额单位为分，库存单位为件，时间按北京时间格式填写。

```powershell
$api = 'http://127.0.0.1:18089'
$headers = @{authorization=$result.data}
$json = 'application/json; charset=utf-8'
$product = Invoke-RestMethod "$api/admin/products" -Method Post -Headers $headers -ContentType $json -Body '{"name":"耳机","originalPrice":29900}'
$now = [DateTimeOffset]::UtcNow.ToOffset([TimeSpan]::FromHours(8))
$body = @{
    productId = $product.data
    title = '耳机限时抢购'
    seckillPrice = 9900
    stock = 100
    beginTime = $now.AddMinutes(-1).ToString('yyyy-MM-dd HH:mm:ss')
    endTime = $now.AddHours(2).ToString('yyyy-MM-dd HH:mm:ss')
} | ConvertTo-Json
$activity = Invoke-RestMethod "$api/admin/activities" -Method Post -Headers $headers -ContentType $json -Body $body
$id = $activity.data
1..2 | ForEach-Object {
    Invoke-RestMethod "$api/admin/activities/$id/publish" -Method Post -Headers $headers
}
(Invoke-RestMethod "$api/activities/$id" -Headers $headers).data
```

示例开始时间设在一分钟前，发布后即可立即抢购。两次发布返回同一活动 ID（幂等发布）；详情中 `status` 为 `1`（已发布），`phase` 为 `RUNNING`，`initialStock` 与 `stock` 均为 `100`。重复执行整段脚本会创建新的商品和活动。

</details>

<details>
<summary><strong>4. 场景 A：支付、支付幂等与已支付订单取消边界（完整下单模式）</strong></summary>

前提：应用以第 1 步的**完整下单模式**（`cloud` profile 并开启消费、补投、取消、释放与超时扫描开关）运行，且已在同一 PowerShell 窗口执行过第 2、3 步（存在 `$result` 令牌变量和活动 `$id`）。

```powershell
$api = 'http://127.0.0.1:18089'
$headers = @{authorization=$result.data}

# 轮询本人订单直到落库（处理异步下单导致的短暂 404），带超时上限
function Get-PersistedOrder {
    param($orderId, [int]$timeoutSec = 20)
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        try {
            return (Invoke-RestMethod "$api/orders/$orderId" -Headers $headers).data
        } catch {
            $code = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 }
            if ($code -ne 404) { throw }
        }
        Start-Sleep -Milliseconds 300
    }
    throw "订单 $orderId 在 $timeoutSec 秒内未落库，请检查下单消费者、消费组与 Topic 配置"
}

# 1. 首次抢购与重复抢购：均返回 PROCESSING，订单号相同
$url = "$api/activities/$id/seckill"
$first = (Invoke-RestMethod $url -Method Post -Headers $headers).data
$again = (Invoke-RestMethod $url -Method Post -Headers $headers).data
$first
"重复请求返回同一订单号: $($first.orderId -eq $again.orderId)"  # 预期 True

# 2. 等待订单落库并查询：预期 status = 1（待支付）
$order = Get-PersistedOrder $first.orderId
$order

# 3. 模拟支付与重复支付：预期返回 PAID 与 ALREADY_PAID
$pay1 = (Invoke-RestMethod "$api/orders/$($first.orderId)/pay" -Method Post -Headers $headers).data
$pay2 = (Invoke-RestMethod "$api/orders/$($first.orderId)/pay" -Method Post -Headers $headers).data
"支付结果: $pay1 / 重复支付结果: $pay2"  # 预期 PAID / ALREADY_PAID

# 4. 取消已支付订单，预期 HTTP 409，库存保持不变
try {
    $bad = Invoke-RestMethod "$api/orders/$($first.orderId)/cancel" -Method Post -Headers $headers
    throw "预期已支付取消返回 409，实际成功返回：$($bad | ConvertTo-Json -Compress)"
} catch {
    $code = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 }
    if ($code -ne 409) { throw "预期 HTTP 409，实际 HTTP $code ：$($_.Exception.Message)" }
    Write-Host "符合预期：已支付订单取消返回 HTTP 409"
}

# 5. 确认订单仍为已支付（status = 2）：已支付取消被拒绝不会归还名额或库存
$after = (Invoke-RestMethod "$api/orders/$($first.orderId)" -Headers $headers).data
"取消尝试后订单 status = $($after.status)（预期 2）"
```

已支付订单取消在 `SeckillOrderService` 预查阶段就返回 `OrderCancelResult.PAID`，Controller 映射为 **HTTP 409（`errorMsg` 为「订单已支付」）**——它不会发送取消半消息，**不会归还购买名额也不会释放 Redis 或 MySQL 库存**（已支付商品仍占用库存）。PowerShell 对非 2xx 响应会抛出异常，因此上面用 `try/catch` 检查状态码并断言 `409`。

</details>

<details>
<summary><strong>5. 场景 B：主动取消、等待 Redis 库存释放与重新购买（完整下单模式）</strong></summary>

本场景**不依赖场景 A 的变量**，使用**第二位用户**（`13900000002`，首次登录自动注册）参与同一活动 `$id`，按「创建待支付订单 → 查询确认 → 主动取消 → 确认 MySQL 与 Redis 库存释放 → 再次抢购」完整走通：

```powershell
$api = 'http://127.0.0.1:18089'
$phoneB = '13900000002'

# 1. 第二位用户获取验证码并登录（在仓库根目录执行 docker compose）
Invoke-RestMethod "$api/user/code?phone=$phoneB" -Method Post | Out-Null
$codeB = docker compose exec -T redis sh -c ('REDISCLI_AUTH=$REDIS_PASSWORD redis-cli --raw GET seckill:code:' + $phoneB)
$codeB = ([string]$codeB).Trim()
$loginB = Invoke-RestMethod "$api/user/login" -Method Post -ContentType 'application/json' -Body (@{phone=$phoneB; code=$codeB} | ConvertTo-Json)
$headersB = @{authorization=$loginB.data}

# 2. 记录当前活动 Redis 展示库存基线（先确认活动处于可抢购时段）
$stockBefore = (Invoke-RestMethod "$api/activities/$id" -Headers $headersB).data.stock
"抢购前活动库存基线: $stockBefore"

# 3. 创建待支付订单并轮询确认落库（带 20 秒超时）
$url = "$api/activities/$id/seckill"
$b1 = (Invoke-RestMethod $url -Method Post -Headers $headersB).data
"首次抢购回执: orderId=$($b1.orderId), status=$($b1.status)"

$deadline = (Get-Date).AddSeconds(20)
$orderB = $null
while ((Get-Date) -lt $deadline) {
    try {
        $orderB = (Invoke-RestMethod "$api/orders/$($b1.orderId)" -Headers $headersB).data
        break
    } catch {
        $code = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 }
        if ($code -ne 404) { throw }
    }
    Start-Sleep -Milliseconds 300
}
if (-not $orderB -or $orderB.status -ne 1) { throw "未在超时内查到待支付订单" }
"已落库待支付订单状态: status=$($orderB.status)"

# 4. 主动取消。HTTP 202 不触发异常，响应省略 data，需轮询订单状态
$cancelRes = Invoke-RestMethod "$api/orders/$($b1.orderId)/cancel" -Method Post -Headers $headersB
"取消接口即时返回 data=$($cancelRes.data), errorMsg=$($cancelRes.errorMsg)"

$deadline = (Get-Date).AddSeconds(30)
do {
    Start-Sleep -Milliseconds 500
    $curB = (Invoke-RestMethod "$api/orders/$($b1.orderId)" -Headers $headersB).data
} while ($curB.status -ne 4 -and (Get-Date) -lt $deadline)
if ($curB.status -ne 4) { throw "订单未在 30 秒内变为已取消，当前 status=$($curB.status)" }
"数据库订单已取消（status = 4，MySQL 库存已恢复）"

# 5. 继续等待 Redis 库存释放：直到活动详情的实时库存恢复到抢购前基线
$deadline = (Get-Date).AddSeconds(20)
do {
    $stockNow = (Invoke-RestMethod "$api/activities/$id" -Headers $headersB).data.stock
    if ($stockNow -eq $stockBefore) { break }
    Start-Sleep -Milliseconds 500
} while ((Get-Date) -lt $deadline)
if ($stockNow -ne $stockBefore) { throw "Redis 库存在 20 秒内未恢复至 $stockBefore，当前 stock=$stockNow" }
"Redis 库存与购买标记已释放（stock = $stockNow）"

# 6. 完成库存释放后再次抢购：应生成新的订单号（不等于旧订单号）
$b2 = (Invoke-RestMethod $url -Method Post -Headers $headersB).data
"再次抢购回执: orderId=$($b2.orderId), status=$($b2.status)"
"新旧订单号不同: $($b1.orderId -ne $b2.orderId)（预期 True）"
```

在独立测试活动中，先轮询到订单状态为 4，再等待活动库存恢复到抢购前的基线。若有其他用户并发购买，库存总量无法单独证明该用户的标记已释放，需核对复购返回的新订单号。新订单可手动取消，或在启用超时处理后等待自动关单。

</details>

## 接口与文档导航

### HTTP 接口清单

除标注「匿名」的两个接口及 `/error` 外，其余接口均需携带 `authorization` 请求头（登录返回的 32 位令牌）。[WebConfig](src/main/java/com/seckill/config/WebConfig.java) 仅拦截登录、不区分角色，**当前开发环境中任何已登录用户均可调用 `/admin/**` 管理接口**，生产化前需补充管理员权限控制。

| 方法 | 路径 | 权限 | 用途与主要返回 |
| --- | --- | --- | --- |
| POST | `/user/code?phone=` | 匿名 | 生成 6 位验证码写入 Redis（有效期 60 秒），响应不含验证码 |
| POST | `/user/login` | 匿名 | 提交 `phone` 和 `code` 登录（首次自动注册），返回登录令牌字符串 |
| GET | `/user/me` | 登录 | 查询当前登录用户信息 |
| POST | `/admin/products` | 登录 | 创建商品（名称、原价分），返回商品 ID |
| POST | `/admin/activities` | 登录 | 创建活动草稿，返回活动 ID（每次调用创建独立草稿） |
| POST | `/admin/activities/{id}/publish` | 登录 | 发布草稿并预热 Redis 库存，重复发布幂等返回活动 ID |
| GET | `/activities/{id}` | 登录 | 查询已发布活动详情（未发布 404；未结束但库存键缺失/异常 503） |
| POST | `/activities/{id}/seckill` | 登录 | Lua 预扣一件，首次和重复请求均返回 `{orderId, status:"PROCESSING"}` |
| GET | `/orders/{orderId}` | 登录（本人） | 查询本人已落库订单；未落库或属于他人统一返回 `404` |
| POST | `/orders/{orderId}/pay` | 登录（本人） | 模拟支付：成功/重复返回 `PAID` / `ALREADY_PAID`（200）；取消、失败、过期返回 `409`；非本人或不存在 `404` |
| POST | `/orders/{orderId}/cancel` | 登录（本人） | 主动取消：成功/重复返回 `CANCELLED` / `ALREADY_CANCELLED`（200）；待确认 `202`；服务不可用 `503`；已支付/创建失败返回 `409` |

接口路径中的非正整数或超出 `long` 范围的编号返回 `400`（`{orderId}` 参数类型不匹配由控制器局部异常处理器统一映射）。详细入口见 [UserController](src/main/java/com/seckill/controller/UserController.java)、[ActivityController](src/main/java/com/seckill/controller/ActivityController.java)、[SeckillOrderController](src/main/java/com/seckill/controller/SeckillOrderController.java)。

### 本地预扣压测脚本（无需 RocketMQ）

[perf/README.md](perf/README.md) 提供了开箱可用的本地 HTTP + Redis 预扣压测流程（MySQL 只用于准备商品和活动，不投递 MQ，预扣记录保留在 `pending` 中）。准备 Python 3.12、JMeter 5.6.3（环境变量 `JMETER_HOME` 指向安装目录）后执行：

```powershell
python -B perf/test_baseline.py
python -B perf/baseline.py --jmeter "$env:JMETER_HOME" --threads 20 --loops 50
```

`--threads`（1～100）与 `--loops` 的乘积为每场请求数（10～10,000）。预热场景单独记录，三个正式场景的预期结果：

- **`limited`（限量抢购）**：1,000 人各请求 1 次、库存 100 → 预期成功预扣 100、售罄响应 900、剩余库存 0。
- **`repeat`（同人重复请求）**：同一用户请求 1,000 次、库存 1,000 → 预期成功预扣 1（均返回同一订单号）、剩余库存 999、售罄响应 0。
- **`full`（供需相等）**：1,000 人各请求 1 次、库存 1,000 → 预期成功预扣 1,000、剩余库存 0。

脚本会核对响应中的订单号、购买标记、`pending` 记录和剩余库存，只有 HTTP 409 且业务提示为「库存不足」才计为售罄。结果写入 `target/perf-日期-时间/`（`summary.json` 汇总、`result.jtl` 明细；`users.csv` 含测试令牌，脚本目录已注意不随报告外发）。脚本源码：[baseline.py](perf/baseline.py) · [reserve.jmx](perf/reserve.jmx) · [test_baseline.py](perf/test_baseline.py)。

### 文档、报告与关键配置索引

- **压测与测试文档**：[压测目录说明](perf/README.md) · [异步下单与超时取消压测报告](perf/batch-orders.md)
- **数据库脚本**：[001_init.sql](sql/001_init.sql)（全新库建表） · [002_active_order.sql](sql/002_active_order.sql)（旧唯一索引迁移） · [003_failed_order.sql](sql/003_failed_order.sql)（状态 5 约束迁移）
- **应用配置**：[pom.xml](pom.xml) · [compose.yaml](compose.yaml) · [application.yml](src/main/resources/application.yml) · [application-cloud.yml](src/main/resources/application-cloud.yml)
- **Redis 键约定**：活动库存与购买标记使用 `{activityId}` 哈希标签，但**单机 Redis 的键名约束**由各 Lua 脚本和 [RedisKeys](src/main/java/com/seckill/redis/RedisKeys.java) 统一维护（`seckill:activity:{id}`、`seckill:preparing:{id}`、`seckill:buyers:{id}`、`seckill:pending:{id}`、`seckill:failed:{id}`、全局 `seckill:activities`、序列 `seckill:icr:order:YYYY-MM-DD`、锁 `seckill:lock:reconciliation`）。`seckill:stock:{id}` 仅为旧版 String 展示兼容键，不能用于初始化或恢复抢购库存。

## 项目目录结构

单 Maven 模块 Spring Boot 工程目录结构如下：

```text
seckill-system/
├── pom.xml                                 # 单模块 Maven 构建配置（Spring Boot 3.5.8 / Java 21）
├── compose.yaml                            # 本地 MySQL 8.4 与 Redis 7 容器编排（挂载 001_init.sql）
├── LICENSE                                 # Apache License 2.0 全文（见 origin/main）
├── README.md                               # 项目说明文档（本文件）
├── sql/
│   ├── 001_init.sql                        # 全新库初始化建表脚本
│   ├── 002_active_order.sql                # 旧库有效订单唯一索引迁移
│   └── 003_failed_order.sql                # 旧库状态 5（创建失败）约束迁移
├── perf/
│   ├── README.md                           # 本地预扣压测脚本说明与口径
│   ├── batch-orders.md                     # 异步下单、拉取间隔、突发与取消压测报告
│   ├── baseline.py                         # 自动构建、容器准备、JMeter 调用与 Redis 核对脚本
│   ├── reserve.jmx                         # JMeter 抢购测试计划
│   └── test_baseline.py                    # 压测统计脚本的自检用例
└── src/
    ├── main/
    │   ├── java/com/seckill/
    │   │   ├── controller/                 # HTTP 接口（User / Activity / SeckillOrder）
    │   │   ├── interceptor/                # 登录拦截与会话刷新（Refresh / LoginInterceptor）
    │   │   ├── service/                    # 业务服务：预扣、活动、订单事务、支付取消、异常对账
    │   │   ├── mq/
    │   │   │   ├── producer/               # 下单、取消事务、超时提醒、异常核对生产者
    │   │   │   ├── consumer/               # 下单、释放、超时提醒消费者
    │   │   │   ├── transaction/            # 取消本地事务执行与 Broker 回查监听
    │   │   │   ├── config/                 # 事务消息专用 RocketMQTemplate
    │   │   │   └── message/                # 消息 DTO（orderId 为 long、ToString 序列化与 ZSet 成员解析）
    │   │   ├── job/                        # PendingRetryJob / ReconciliationJob / OrderTimeoutJob
    │   │   ├── redis/                      # Redis 脚本封装、键常量、ID 生成与时间还原
    │   │   ├── mapper/                     # MyBatis-Plus Mapper 与条件 SQL
    │   │   ├── entity/  dto/  enums/       # 实体、请求/响应 DTO、订单状态与结果枚举
    │   │   ├── config/  handler/  exception/ result/ utils/   # 配置、全局异常处理与响应封装
    │   │   └── SeckillApplication.java     # Spring Boot 启动入口
    │   └── resources/
    │       ├── lua/                        # 8 个原子脚本（seckill / publish / claim / move_failed / clear_failed / compensate / cancel_order / refresh_token）
    │       ├── application.yml             # 默认本地配置与预扣/补投/超时参数
    │       └── application-cloud.yml       # cloud 环境 RocketMQ Topic、消费组与开关配置
    └── test/java/com/seckill/              # 单元测试与隔离数据库集成测试（29 个测试类）
```

## 开源协议

本项目由维护者原创的代码及其对现有代码所作的原创修改采用 [Apache License 2.0](LICENSE)。第三方内容保留原有版权与许可条款。

早期版本沿用的课程示例代码不在本次授权范围内。复用相关部分时，请核对原始来源的许可条件。

基础实体 `User` 和 `UserMapper` 等文件保留原作者署名（`@author 虎哥`）及原有许可条件。
