<div align="center">
  <h1>高并发限时抢购与订单交易系统</h1>
  <p><strong>Redis Lua 预扣库存 · RocketMQ 异步下单 · MySQL 事务与幂等校验</strong></p>
  <p>
    <img src="https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white" alt="Java 21" />
    <img src="https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white" alt="Spring Boot 3.5" />
    <img src="https://img.shields.io/badge/MyBatis--Plus-3.5-2864BC" alt="MyBatis-Plus 3.5" />
    <img src="https://img.shields.io/badge/MySQL-8.4-4479A1?logo=mysql&logoColor=white" alt="MySQL 8.4" />
    <img src="https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white" alt="Redis 7" />
    <img src="https://img.shields.io/badge/Apache-RocketMQ-D77310" alt="RocketMQ" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue.svg" alt="License: Apache 2.0" /></a>
  </p>
  <p>
    <a href="#overview">项目介绍</a> ·
    <a href="#features">功能模块</a> ·
    <a href="#architecture">系统架构</a> ·
    <a href="#start">快速开始</a> ·
    <a href="#tests">测试验证</a>
  </p>
</div>

<a id="overview"></a>
## ✨ 项目介绍

系统支持限时抢购、异步下单、模拟支付、主动取消和超时关单。每场活动关联一个商品，独立设置价格、时段和库存。同一用户在同一活动中最多持有一笔有效订单，取消并释放库存后可再次抢购。

抢购接口通过 Redis Lua 校验活动时间、用户限购和库存。预扣成功后返回订单号和 `PROCESSING` 状态，RocketMQ 消费者按活动批量创建订单并扣减 MySQL 库存。用户可凭订单号查询落库结果。

[压测报告](perf/batch-orders.md)涵盖单笔与批量写入对照、超时取消和万笔订单突发流量测试。云端 RocketMQ 对照实验中，每轮 1,000 笔订单，批量处理将预扣至落库的 P95 从 3,112 ms 降至 367 ms。

<a id="features"></a>
## 🧭 功能模块

| 模块 | 主要行为 | 代码入口 |
| --- | --- | --- |
| 用户认证 | 手机验证码登录，首次登录自动注册。验证码 60 秒内有效，校验成功后立即失效 | [UserService](src/main/java/com/seckill/service/UserService.java) |
| 会话管理 | 通过 `authorization` 请求头恢复用户身份，有效会话续期至 30 分钟 | [RefreshInterceptor](src/main/java/com/seckill/interceptor/RefreshInterceptor.java) |
| 商品管理 | 录入商品名称和原价，MyBatis-Plus 回填数据库生成的商品 ID | [ProductMapper](src/main/java/com/seckill/mapper/ProductMapper.java) |
| 活动管理 | 校验商品上架状态、活动价格和起止时间，保存草稿并分配场次库存 | [ActivityService](src/main/java/com/seckill/service/ActivityService.java) |
| 库存预热 | 首次发布时初始化 Redis 库存，活动结束前从 Redis 读取剩余数量 | [ActivityMapper](src/main/java/com/seckill/mapper/ActivityMapper.java) |
| 抢购受理 | 从登录会话获取用户 ID，活动期间重复请求返回原订单号 | [SeckillService](src/main/java/com/seckill/service/SeckillService.java) |
| 消息投递 | 首次预扣成功后异步发送，收到 `SEND_OK` 后清理待投递记录 | [OrderCreateProducer](src/main/java/com/seckill/mq/producer/OrderCreateProducer.java) |
| 订单消费 | 按活动分组批量插单、合并扣库存，冲突后核对身份 | [OrderCreateConsumer](src/main/java/com/seckill/mq/consumer/OrderCreateConsumer.java) |
| 消息补投 | 按活动领取到期订单，超过补投窗口后转入异常集合 | [PendingRetryJob](src/main/java/com/seckill/job/PendingRetryJob.java) |
| 异常对账 | 批量核对订单，补建失败记录并按原订单号返还预扣库存 | [ReconciliationJob](src/main/java/com/seckill/job/ReconciliationJob.java) |
| 支付与取消 | 校验订单归属，按数据库时间判断是否允许支付 | [SeckillOrderController](src/main/java/com/seckill/controller/SeckillOrderController.java) |
| 取消事务 | 取消订单并归还 MySQL 库存，处理 Broker 事务回查 | [OrderCancelTransactionListener](src/main/java/com/seckill/mq/transaction/OrderCancelTransactionListener.java) |
| 释放购买资格 | 按订单号核对购买标记，防止重复增加库存 | [OrderReleaseConsumer](src/main/java/com/seckill/mq/consumer/OrderReleaseConsumer.java) |
| 超时关单 | 延迟消息提醒，定时扫描补漏 | [OrderTimeoutJob](src/main/java/com/seckill/job/OrderTimeoutJob.java) |
| 订单查询 | 按订单号和登录用户查询本人订单 | [SeckillOrderService](src/main/java/com/seckill/service/SeckillOrderService.java) |

<a id="architecture"></a>
## 🏗️ 系统架构

```mermaid
flowchart TD
    A["用户提交活动 ID"] --> B["校验登录会话并续期"]
    B --> C{"校验活动、限购和库存"}
    C -->|未开抢、已结束或售罄| D["拒绝请求"]
    C -->|重复请求| E["返回原订单号"]
    C -->|校验通过| ID["生成订单号、扣库存并登记待投递消息"]
    ID --> F["异步发送订单消息"]
    F --> G["返回订单号和 PROCESSING"]
    F --> MQ["RocketMQ"]
    F -->|发送异常或确认不明| P["保留 pending 记录"]
    P -->|启用补投且到期| R{"已达到补投窗口？"}
    R -->|否，复用原订单号| S["重新发送订单消息"]
    S --> MQ
    S -->|未确认| P
    R -->|是| X["转入 failed 等待对账"]
    X -->|开启对账| Y{"核对 MySQL 订单"}
    Y -->|未落库| Z["按原订单号插入 FAILED，冲突后复查"]
    Z --> Y
    Y -->|身份一致且创建失败| V["Lua 核对购买标记后返还库存"]
    Y -->|身份一致且待支付、已支付或已取消| W["仅清理对应异常记录"]
    Y -->|身份冲突或状态未知| U["保留记录并告警"]
    MQ -->|下单队列| L["按队列拉取，默认间隔 60 ms、上限 32 条"]
    L --> H["每个消费任务最多 20 条，去重后按活动分组"]
    H --> I["每组独立事务先插单，再合并扣库存"]
    I --> J[("MySQL")]
    K["用户查询本人订单"] --> J
    I -->|提交成功| T["按活动合并新订单号，异步发送延迟提醒"]
    T --> TC["逐单检查支付状态和到期时间"]
    SC["定时扫描过期待支付订单"] --> TC
    TC -->|到期且未支付| CA["取消事务消息"]
    CA --> TX["本地事务条件取消订单，归还 MySQL 库存"]
    TX -->|提交或回查确认| RE["释放消费者核对订单号，Lua 恢复库存并清除标记"]
```

### 抢购预扣与订单创建

[会话脚本](src/main/resources/lua/refresh_token.lua) 在登录拦截器中读取用户资料，并为有效令牌续期。抢购脚本只接收用户编号，不处理令牌。

[抢购脚本](src/main/resources/lua/seckill.lua) 使用 Redis 时间校验活动区间 `[beginTime, endTime)`，先查询购买记录，再检查剩余库存。活动期间重复请求返回原订单号，即使商品已售罄。下表以活动 `1001`、用户 `2001`、订单 `900001` 和初始库存 100 件为例。

| Redis 键 | 类型 | 首次抢购成功后的变化 |
| --- | --- | --- |
| `seckill:icr:order:YYYY-MM-DD` | String | 所有活动共用的 UTC 当日序号加 1 |
| `seckill:activity:{1001}` | Hash | `stock` 从 100 减到 99 |
| `seckill:buyers:{1001}` | Hash | 写入 `2001 → 900001`，与活动键同时过期 |
| `seckill:pending:{1001}` | ZSet | 写入 `2001:900001`，分值为当前毫秒时间戳加 5000，独立保留 |

以上写入在同一个 Lua 脚本内执行，其他请求无法穿插。脚本在写入前检查参数、键类型和过期时间，因为运行时错误不会撤销先前的写入。

**订单号**。校验通过后，Lua 用 Redis 当前秒相对 2026-01-01 00:00:00 UTC 的差值作为高 32 位，当日递增序号作为低 32 位。脚本分段计算并返回十进制字符串，避免长整数精度丢失。重复请求和售罄请求不会递增序列。若应用传入的序列键日期和 Redis 日期不同，脚本在写入前返回正确日期，应用换键重试一次。

订单号可还原预扣所在秒，异步消费可能改变 MySQL 插入顺序。当前使用单机 Redis，全局日序列与活动键在 Redis Cluster 中可能跨槽。活动期间应保留计数器，避免重置后重复发号。

**投递确认**。生产者立即发送订单号、活动 ID 和用户 ID。收到 `SEND_OK` 后移除对应的待投递记录。发送失败或结果不明时保留记录，首次补投最早在预扣 5 秒后进行。

### 批量下单与冲突处理

[消费者](src/main/java/com/seckill/mq/consumer/OrderCreateConsumer.java) 默认每次最多拉取 32 条，每个消费任务最多处理 20 条。收到非空结果后立即提交消费任务，同一队列等待 60 ms 再发起下一次拉取。通过 `SECKILL_ORDER_PULL_INTERVAL_MS` 配置非负毫秒数，设为 0 可立即拉取。该参数只影响下单消费者。先按订单号、活动 ID 和用户 ID 去重，再按活动分组。每组调用独立的[下单事务](src/main/java/com/seckill/service/OrderTransactionService.java)，沿用预扣时的资格，即使消费时活动已结束也可创建订单。

例如同场 12 笔订单只查一次商品和价格，执行一次多行插入，再以 `stock >= 12` 为条件一次扣减 12 件。插入行数不符或扣减失败会回滚该组。每个活动分组只发一条异步超时提醒，`orderIds` 为本次提交成功的订单号字符串数组。逐条降级时也只收集成功订单，重复消息不再发送提醒。

| 消费结果 | 处理方式 |
| --- | --- |
| 唯一键冲突 | 回滚后批量核对身份。三字段相同则跳过，同号异身份转人工核对，尚未落库的订单重试一次批量插入 |
| 再次冲突或批量库存不足 | 逐笔执行独立事务。单笔仍有身份冲突、其他唯一冲突或库存不足时转人工核对 |
| 无法解析的消息 | 向异常 Topic 发送原消息定位信息 |
| 数据库不可用或异常转移未确认 | 保留未解决的错误，继续处理后续分组，回调返回失败。消费最多重试 3 次，已提交订单通过唯一约束去重 |

主键防止重复创建同一订单。联合唯一索引 `(user_id, activity_id, active_flag)` 约束同场有效订单，待支付、已支付时虚拟列为 1，已取消、创建失败时为 NULL。

[异常生产者](src/main/java/com/seckill/mq/producer/OrderConflictProducer.java) 同步发送并检查 `SEND_OK`。异常 Topic 需单独监控，在消息保留期内人工核对。整批重试可能重复转移同一条异常，处理前请核对订单身份或消息来源。系统不会据此自动回补库存。

### 消息补投与失败转移

发布活动时，[发布脚本](src/main/resources/lua/publish.lua) 将活动 ID 登记到 `seckill:activities`，分值为结束时间。开启补投后，每轮结束 1 秒后开始下一轮。

1. 定时任务用 `ZSCAN` 遍历活动，`COUNT 100` 是扫描提示。[领取脚本](src/main/resources/lua/claim.lua) 每次最多取同场活动中 500 条到期记录，一次 `ZADD` 将下次领取时间延后 5 秒。活动已结束且待投递集合为空时才移除活动登记。
2. Java 按订单号中的生成时间估算订单年龄。窗口内复用原订单号发送，重复消费由订单唯一约束兜底。时间精度、扫描间隔和积压都会影响实际处理时刻。
3. 订单年龄达到 30 秒后，[转移脚本](src/main/resources/lua/move_failed.lua) 核对本轮领取后的分值。若成功回调已清除记录，或其他任务已重新领取，则跳过。匹配时先写入 `seckill:failed:{1001}`，再移除原成员。异常集合按本批领取时间排序。

**异常集合中的订单需要对账。** Broker 可能已收到消息。转入集合时先保留预扣库存和购买标记。开启对账后，任务根据 MySQL 订单状态决定是否返还库存。

生产者收到 `SEND_OK` 后就会清除待投递记录。此后如果消费者持续失败，订单可能进入 RocketMQ 死信队列，Redis 的 `failed` 集合不会自动收录这类消息。排查缺单时应同时核对待投递记录、异常集合、人工核对 Topic 和消费死信。

### 异常订单对账

[对账任务](src/main/java/com/seckill/job/ReconciliationJob.java) 默认关闭，由 `SECKILL_RECONCILIATION_ENABLED` 单独控制。启用后每轮间隔 60 秒，使用 Redisson 非阻塞锁，每次仅持锁实例执行。任务扫描 `seckill:failed:*`，跨活动每批最多 500 条，按订单号去重查询 MySQL，尾批同样处理。活动从发布索引移除后，遗留的异常记录仍可被发现。

[对账业务](src/main/java/com/seckill/service/OrderReconciliationService.java) 按批查询订单并逐笔核对订单号、用户 ID 和活动 ID。每批只为缺少订单的活动补查一次活动信息，同场活动复用查询结果。

| MySQL 查询结果 | 处理方式 |
| --- | --- |
| 订单不存在 | 按原订单号插入创建失败订单，不扣 MySQL 库存。遇到主键冲突则复查，按实际提交的订单处理 |
| 待支付、已支付、已取消 | 只清理本轮扫描到的异常记录 |
| 创建失败（状态 5） | 进入 Redis 库存补偿。原主键拦截迟到消息，失败订单不占用一人一单名额 |
| 身份冲突、未知状态或补建信息缺失 | 保留异常记录并记录错误 |

[补偿脚本](src/main/resources/lua/compensate.lua) 先核对异常成员的分值，再确认购买标记仍指向原订单号。通过后删除标记、返还一件库存并移除异常成员。若 MySQL 已提交失败订单但脚本尚未执行，下次扫描可继续补偿。分值变更时跳过本次处理，购买标记缺失或指向新订单时保留记录供核对。

### 活动发布与库存初始化

1. **保存草稿**。创建活动时，系统将初始库存和剩余库存设为相同数量。此时 Redis 中还没有对应的库存键，详情接口返回 `404`。
2. **发布活动**。MySQL 按活动 ID 和草稿状态执行条件更新。只有更新成功的请求才会初始化库存。发布后可以查看详情，实际开抢时间由活动的起止时间定义。
3. **保留剩余库存**。发布事务先写临时 Hash，提交后通过 `RENAMENX` 切换为正式活动键。重试只检查现有数据或完成切换。Hash 保存 `beginTime`、`endTime` 和 `stock`，时间为毫秒时间戳，默认保留至活动结束后 24 小时。活动结束后，详情接口读取 MySQL 中的库存。

如果活动还未结束但库存键已缺失，详情接口返回 `503`，避免将初始库存误当作剩余库存。发布中断时可重试切换临时键。如果两个键都丢失，需先核对库存。旧版 String 仅兼容详情展示。

### 支付与取消的并发控制

`PROCESSING` 是预扣回执。订单表用四个状态记录处理结果。

```mermaid
flowchart LR
    R[预扣成功] -->|创建事务提交| U[1 待支付]
    R -->|对账确认缺单并插入失败记录| F[5 创建失败]
    U -->|截止前支付| P[2 已支付]
    U -->|用户取消或到期关单| C[4 已取消]
```

订单创建时计算支付截止时间，默认有效期 20 分钟。支付要求 `status = 1 AND expire_time > NOW()`，超时取消要求 `status = 1 AND expire_time <= NOW()`。用户主动取消只要求本人订单仍待支付。两条更新竞争同一行，只有一方能改变状态。过期支付会尝试触发取消。

### 取消事务与库存释放

```mermaid
sequenceDiagram
    participant A as 订单服务
    participant B as RocketMQ
    participant D as MySQL
    participant R as 释放消费者
    participant K as Redis
    A->>B: 发送取消半消息
    B-->>A: 半消息写入成功
    A->>D: 同一事务取消订单并恢复一件库存
    alt 确认提交
        A->>B: COMMIT
    else 条件未命中或确认回滚
        A->>B: ROLLBACK
    else 提交结果未知
        A->>B: UNKNOWN
        B->>A: 回查本地事务
        A->>D: 核对订单号、用户、活动和状态
        A-->>B: 返回事务结果
    end
    opt 半消息已提交
        B->>R: 投递取消消息
        R->>K: Lua 核对购买标记并释放库存
    end
```

[取消专用模板](src/main/java/com/seckill/mq/config/OrderCancelRocketMQTemplate.java) 绑定独立的事务生产组。回查时，身份一致且订单已取消才提交消息。确认已支付或创建失败则回滚，仍待支付或数据库暂不可用时返回 `UNKNOWN`。

**取消接口成功后，购买资格可能仍在释放中。** [释放脚本](src/main/resources/lua/cancel_order.lua) 只在购买标记指向本单时恢复一件库存并删除标记。标记已指向新订单时保留新单。标记缺失按重复释放确认并告警，避免重复加库存。若标记因异常丢失，仍需核对库存。

[超时提醒](src/main/java/com/seckill/mq/producer/OrderTimeoutProducer.java) 使用固定延迟等级，默认 15，部署时应核对 Broker 的等级映射。提前到达的提醒不能提前关单。消费者逐单取消，单笔失败会记录日志并继续，处理完整批后确认消费。开启云端取消后默认启用到期扫描，可用 `SECKILL_TIMEOUT_SCAN_ENABLED` 覆盖。至少保留一个具备取消能力的扫描实例，否则提前到达或处理失败的提醒可能无法再次触发关单。扫描任务每轮间隔 30 秒，按 `(expire_time, id)` 升序读取过期未支付订单，每批最多 500 条，每轮最多 20 批。持续失败的早期订单可能占用后续轮次的处理额度。

<a id="start"></a>
## 🚀 快速开始

准备 JDK 21、Maven 3.9 和 Docker Compose。在仓库根目录打开 PowerShell，默认服务地址为 `http://127.0.0.1:18089`。本地可从 Redis 获取验证码。验证订单落库还需要可用的 RocketMQ NameServer、Broker 和独立的测试 Topic。

<details>
<summary><strong>1. 生成本地配置并启动 MySQL、Redis 和后端</strong></summary>

首次运行会生成 Git 忽略的 `.env`。已有数据卷依赖其中的凭据，请保留该文件。

```powershell
if (!(Test-Path .env)) {
    @("MYSQL_ROOT_PASSWORD=$([guid]::NewGuid().ToString('N'))",
      "MYSQL_PASSWORD=$([guid]::NewGuid().ToString('N'))",
      "REDIS_PASSWORD=$([guid]::NewGuid().ToString('N'))",
      "MYSQL_PORT=13316","REDIS_PORT=16389","APP_PORT=18089") |
      Set-Content -Encoding ascii .env
}
docker compose up -d --wait
mvn.cmd package
```

打包后选择一种启动方式。**默认模式**可验证发布和预扣，只写入 Redis，不发送订单消息。补投默认关闭。切换到云端并开启补投前，请使用独立的 Redis 和测试库，避免把本地预扣的订单发到云端。

```powershell
java -jar target/seckill-system-0.0.1-SNAPSHOT.jar
```

**完整下单模式**使用 [cloud 配置](src/main/resources/application-cloud.yml)。仅启用该配置时，应用只发送消息。以下配置同时启用订单消费、补投、取消、库存释放和超时扫描。

- 测试环境使用独立的消费组，需预先创建下单、取消、超时提醒和异常核对四个 Topic。异常核对 Topic 不使用标签，供人工排查。
- 超时提醒消息使用 `orderIds` 数组。升级前需排空旧版 `orderId` 消息或切换到新的提醒 Topic 和消费组。
- 补投任务仅扫描已登记的活动。迁移历史活动时需核对活动登记和待投递记录。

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
java -jar target/seckill-system-0.0.1-SNAPSHOT.jar --spring.profiles.active=cloud
```

MySQL 只在首次初始化空数据卷时执行[建表脚本](sql/001_init.sql)。新库已包含有效订单索引和状态 5。旧库先用 `SHOW CREATE TABLE tb_seckill_order` 核对表结构。仍使用两列唯一索引时先执行 [002](sql/002_active_order.sql)，已有 `active_flag` 但状态仅支持 1、2、4 时执行 [003](sql/003_failed_order.sql)。新库不重复运行迁移。按 Ctrl+C 停止前台应用，运行 `docker compose stop` 暂停数据库和缓存并保留数据卷。

</details>

<details>
<summary><strong>2. 登录并获取测试会话</strong></summary>

在仓库根目录打开第二个 PowerShell 窗口。本地开发直接从 Redis 读取验证码。执行成功后可看到用户 ID、昵称和头像。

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
<summary><strong>3. 创建一场活动，发布两次并查看库存</strong></summary>

继续使用上一步的窗口。示例会在本地开发库创建一件商品和一场活动。金额单位为分，库存单位为件。时间按北京时间填写。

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

示例将开始时间设在一分钟前，发布后可立即抢购。两次发布应返回同一活动 ID。详情中的 `status` 为 `1`（已发布），`phase` 为 `RUNNING`，`initialStock` 和 `stock` 均为 `100`。重新执行整段脚本会创建新的商品和活动。

</details>

<details>
<summary><strong>4. 重复抢购并查询本人订单（需启用云端消费）</strong></summary>

```powershell
$url = "$api/activities/$id/seckill"
$first = (Invoke-RestMethod $url -Method Post -Headers $headers).data
$again = (Invoke-RestMethod $url -Method Post -Headers $headers).data
$first
$first.orderId -eq $again.orderId
(Invoke-RestMethod "$api/orders/$($first.orderId)" -Headers $headers).data
```

两次受理应返回同一订单号，比较结果为 `True`。请按字符串保留订单号，避免长整数丢失精度。若立即查单返回 `404`，可稍后重试最后一行。持续查不到时检查生产者回调、待投递记录和消费者日志。

</details>

### 活动详情中的时间与状态

已发布活动的 `phase` 根据查询时间计算。开始前为 `NOT_STARTED`，从开始时刻到结束前为 `RUNNING`，到达结束时刻后为 `ENDED`。自然结束时 `status` 仍为 `1`。若消息仍有积压，结束后展示的 MySQL 余量可能暂时高于 Redis 余量。

### HTTP 接口

| 方法 | 路径 | 用途 |
| --- | --- | --- |
| POST | `/user/code` | 传入查询参数 `phone` 获取验证码 |
| POST | `/user/login` | 提交 `phone` 和 `code`，返回登录令牌 |
| GET | `/user/me` | 查询当前登录用户 |
| POST | `/admin/products` | 创建商品，返回商品 ID |
| POST | `/admin/activities` | 创建草稿，返回活动 ID |
| POST | `/admin/activities/{id}/publish` | 发布指定活动并预热库存 |
| GET | `/activities/{id}` | 查询已发布活动的商品、价格、时间和库存 |
| POST | `/activities/{id}/seckill` | 预扣一件，返回订单号和 `PROCESSING` |
| GET | `/orders/{orderId}` | 查询本人订单，尚未落库或属于其他用户时返回 `404` |
| POST | `/orders/{orderId}/pay` | 模拟支付。首次和重复支付分别返回 `PAID`、`ALREADY_PAID` |
| POST | `/orders/{orderId}/cancel` | 主动取消。首次和重复取消分别返回 `CANCELLED`、`ALREADY_CANCELLED` |

支付和取消成功返回 `200`。订单不存在或不属于本人返回 `404`，状态冲突返回 `409`。取消结果待确认返回 `202`，应继续查询订单。取消服务不可用返回 `503`。

前两个接口允许匿名调用。其余接口需要在 `authorization` 请求头中携带登录令牌。当前开发环境中，所有登录用户均可调用管理接口。

<a id="tests"></a>
## 🧪 测试验证

隔离环境回归测试共 141 项，全部通过，无跳过。测试场景及执行命令见[压测目录](perf/README.md)。

运行 `mvn.cmd test` 前先准备独立的 MySQL 和 Redis。数据库测试使用固定主键，每次全量运行请初始化新的空测试库。

| 测试 | 验证内容 |
| --- | --- |
| [LoginTest](src/test/java/com/seckill/LoginTest.java) | 匿名访问、验证码重用、会话续期、并发生成 ID |
| [ActivityTest](src/test/java/com/seckill/ActivityTest.java) | 主键回填、商品关联、金额及库存校验、草稿可见性、同内容活动独立创建和重复发布 |
| [ReservationConcurrencyTest](src/test/java/com/seckill/ReservationConcurrencyTest.java) | 1000 个用户争抢 100 件，同一用户并发提交 100 次 |
| [PendingRetryTest](src/test/java/com/seckill/PendingRetryTest.java) | Redis 批量领取、顺延、迟到转移与异常键 |
| [PendingRetryJobTest](src/test/java/com/seckill/PendingRetryJobTest.java) | 补投截止时刻、并发确认后跳过转移和单条异常隔离 |
| [OrderCreateConsumerDatabaseTest](src/test/java/com/seckill/mq/consumer/OrderCreateConsumerDatabaseTest.java) | 分组去重、8 线程重放、冲突补插和库存不足降级 |
| [OrderLifecycleConcurrencyTest](src/test/java/com/seckill/OrderLifecycleConcurrencyTest.java) | 支付与取消竞争、释放后丢失确认、复购后旧消息重放 |
| [OrderReconciliationServiceTest](src/test/java/com/seckill/OrderReconciliationServiceTest.java) | 插入冲突复查、身份和订单状态校验、批次查询与单笔异常隔离 |
| [ReconciliationTest](src/test/java/com/seckill/ReconciliationTest.java) | 分布式锁、跨活动批次扫描与异常成员跳过 |
| [RedisKeysTest](src/test/java/com/seckill/RedisKeysTest.java) | 核对所有 Redis 键名和扫描表达式保持兼容 |
| [CompensationIntegrationTest](src/test/java/com/seckill/CompensationIntegrationTest.java) | 真实 MySQL 和 Redis 下验证并发插单、迟到消息、重复补偿与中断恢复 |

完整测试需使用一次性 MySQL 库 `seckill_order_test` 和隔离 Redis。先配置 `SPRING_DATASOURCE_URL`、数据库凭据和隔离 Redis 连接，再设置 `SECKILL_ORDER_TEST=true`。默认运行会跳过受该开关保护的用例。

补偿集成测试直接调用消费者监听方法，云端 RocketMQ 故障恢复联调单独执行。

### 云端故障恢复联调

在隔离的测试库和 Redis 上启动应用。测试进程把生产者切换到不可达的 NameServer，以模拟连接故障。恢复时切回云端生产者，消费者始终连接专用测试 Topic。

| 场景 | 观测结果 |
| --- | --- |
| 首次发送和第一次补投均失败，随后恢复 | 从抢购请求到消费成功约 11 秒，订单可查询，待投递记录清零 |
| 模拟确认清理丢失，重新放回同一条待投递记录 | 云端共消费两次，MySQL 仅 1 单，MySQL 与 Redis 库存均从 10 降至 9 |
| 生产者持续断连 | 约 31 秒后转入异常集合，待投递 0 条，异常 1 条，MySQL 0 单、库存 10，Redis 余量 9，购买标记保留 |

### 订单生命周期联调

云端联调将支付有效期缩短至 4 秒，延迟等级设为 2，关闭超时扫描，单独验证消息触发的关单。故障场景在临时副本中注入，耗时仅代表单次观测。

| 场景 | 观测结果 |
| --- | --- |
| 主动取消、复购支付、另一订单超时 | 约 5 秒触发超时取消。初始库存 100，最终 MySQL 和 Redis 均为 99，待投递记录清零 |
| 取消事务提交后返回 UNKNOWN | 约 22 秒后 Broker 回查确认取消，库存恢复 |
| Lua 释放后、确认消费前抛出异常 | 重投命中标记缺失分支，两端库存均为 100，未重复归还 |

批量提醒联调中，80 单合并为 18 条提醒。人为阻断 12 笔取消后，其余 68 笔正常关单。解除故障后，下一轮扫描取消剩余 12 笔，两端库存均恢复到 80。

### 批量下单压测

本地 Docker RocketMQ，100 个 JMeter 线程各提交 100 笔有效抢购。下单拉取间隔 60 ms，拉取上限 32 条，消费上限 20 条。

| 场景 | HTTP 请求/秒 | 预扣成功数/秒 | 落库单/秒 | 预扣到提交 P95 |
| --- | ---: | ---: | ---: | ---: |
| 控制入口速率 | 1,084 | 1,090 | 1,085 | 96 ms |
| 不限速，四轮最高吞吐 | 2,477 | 2,548 | 1,550 | 2,428 ms |

落库吞吐按首笔 Redis 预扣成功至最后一笔 MySQL 事务提交计算。不限速四轮为 1,073～1,550 单/秒。最快一轮在最后一笔预扣完成时仍有 7,346 笔未提交。详见[拉取间隔对照和突发压测](perf/batch-orders.md#local-pull)。

50 个 JMeter 线程向同一活动提交 1,000 笔有效订单。三轮中位数显示，消费上限从 1 调到 20 后，预扣到事务提交的 P95 从 3,112 ms 降到 367 ms，整轮落库吞吐量从 205.6 提高到 586.7 单/秒。详见[云端批量下单压测报告](perf/batch-orders.md)，其中分别统计了 HTTP 响应、消息排队、落库和提醒确认。

### 抢购接口复测

应用、JMeter 和 RocketMQ 同机运行。100 个线程每轮提交 20,000 次抢购请求，三轮接口吞吐量中位数为 **3,028 QPS**，最高为 **3,191 QPS**。三轮共 60,000 笔订单全部落库，待投递记录清零。详见[抢购接口复测](perf/batch-orders.md#http-retest)。

## 开源协议

本项目由维护者原创的代码及其对现有代码所作的原创修改采用 [Apache License 2.0](LICENSE)。第三方内容保留原有版权与许可条款。

早期版本沿用的课程示例代码不在本次授权范围内。复用相关部分时，请核对原始来源的许可条件。
