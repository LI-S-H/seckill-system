<div align="center">
  <h1>高并发限时抢购与订单交易系统</h1>
  <p><strong>同一件商品，多场限时抢购。每场活动独立定价、排期和分配库存。</strong></p>
  <p>
    <img src="https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white" alt="Java 21" />
    <img src="https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white" alt="Spring Boot 3.5" />
    <img src="https://img.shields.io/badge/MyBatis--Plus-3.5-2864BC" alt="MyBatis-Plus 3.5" />
    <img src="https://img.shields.io/badge/MySQL-8.4-4479A1?logo=mysql&logoColor=white" alt="MySQL 8.4" />
    <img src="https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white" alt="Redis 7" />
  </p>
  <p>
    <a href="#overview">项目介绍</a> ·
    <a href="#features">功能模块</a> ·
    <a href="#architecture">系统架构</a> ·
    <a href="#start">快速开始</a> ·
    <a href="#tests">测试验证</a> ·
    <a href="#roadmap">后续规划</a>
  </p>
</div>

<a id="overview"></a>
## ✨ 项目介绍

这是一个以电商限时促销为场景的 Java 后端项目。当前版本覆盖从用户登录、商品录入到活动发布和库存预热的完整准备流程。开发者可以通过 HTTP 接口创建多场活动，观察 MySQL 中的发布状态和 Redis 中的库存如何变化。

例如，同一款耳机上午和晚上各参加一场秒杀。商品资料只录入一次，两场活动各自持有一个活动 ID。

| 场次 | 活动 ID | 抢购时段 | 秒杀价 | 初始库存 | Redis 库存键 |
| --- | --- | --- | ---: | ---: | --- |
| 上午场 | 1001 | 10:00–12:00 | ¥99 | 100 件 | `seckill:activity:{1001}` |
| 晚间场 | 1002 | 20:00–22:00 | ¥89 | 50 件 | `seckill:activity:{1002}` |

**创建和发布有不同的语义。** 即使两次提交的活动内容完全相同，系统也会创建两场独立活动。对上午场重复调用发布接口时，系统沿用原库存，晚间场的状态和库存不受影响。

<a id="features"></a>
## 🧭 功能模块

| 模块 | 主要行为 | 代码入口 |
| --- | --- | --- |
| 用户认证 | 手机验证码登录，首次登录自动注册。验证码 60 秒内有效，校验成功后立即失效 | [UserServiceImpl](src/main/java/com/seckill/service/impl/UserServiceImpl.java) |
| 会话管理 | 通过 `authorization` 请求头恢复用户身份，有效会话续期至 30 分钟 | [RefreshInterceptor](src/main/java/com/seckill/interceptor/RefreshInterceptor.java) |
| 商品管理 | 录入商品名称和原价，MyBatis-Plus 回填数据库生成的商品 ID | [ProductMapper](src/main/java/com/seckill/mapper/ProductMapper.java) |
| 活动管理 | 校验商品上架状态、活动价格和起止时间，保存草稿并分配场次库存 | [ActivityService](src/main/java/com/seckill/service/ActivityService.java) |
| 库存预热 | 首次发布时初始化 Redis 库存，活动结束前从 Redis 读取剩余数量 | [ActivityMapper](src/main/java/com/seckill/mapper/ActivityMapper.java) |

<a id="architecture"></a>
## 🏗️ 系统架构

应用采用 Spring Boot 单体架构。MySQL 保存商品和活动记录，Redis 保存验证码、登录会话和每场活动的可用库存。

```mermaid
flowchart LR
    Client["HTTP 客户端"] --> Auth["登录与会话校验"]
    Auth --> Service["商品与活动服务"]
    Auth --> Redis[("Redis")]
    Service -->|商品、草稿、发布状态| DB[("MySQL")]
    Service -->|初始化和查询库存| Redis
```

### 一次发布如何避免重复写库存

1. **保存草稿**。创建活动时，系统将初始库存和剩余库存设为相同数量。此时 Redis 中还没有对应的库存键，详情接口返回 `404`。
2. **发布活动**。MySQL 按活动 ID 和草稿状态执行条件更新。只有更新成功的请求才会初始化库存。发布后可以查看详情，实际开抢时间由活动的起止时间定义。
3. **保留剩余库存**。发布事务先写临时 Hash，提交后通过 `RENAMENX` 切换为正式活动键。重试只检查现有数据或完成切换。Hash 保存 `beginTime`、`endTime` 和 `stock`，时间为毫秒时间戳，默认保留至活动结束后 24 小时。活动结束后，详情接口读取 MySQL 中的库存。

如果活动还未结束但库存键已缺失，详情接口返回 `503`，避免将初始库存误当作剩余库存。发布中断时可重试切换临时键。如果两个键都丢失，需先核对库存。旧版 String 仅兼容详情展示。

<a id="start"></a>
## 🚀 快速开始

准备 JDK 21、Maven 3.9 和 Docker Compose。在仓库根目录打开 PowerShell，默认服务地址为 `http://127.0.0.1:18089`。本地演示无需短信服务或 RocketMQ。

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
java -jar target/seckill-system-0.0.1-SNAPSHOT.jar
```

MySQL 只在首次初始化空数据卷时执行[建表脚本](sql/001_init.sql)。按 Ctrl+C 停止前台应用，运行 `docker compose stop` 暂停数据库和缓存并保留数据卷。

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
    beginTime = $now.AddMinutes(10).ToString('yyyy-MM-dd HH:mm:ss')
    endTime = $now.AddHours(2).ToString('yyyy-MM-dd HH:mm:ss')
} | ConvertTo-Json
$activity = Invoke-RestMethod "$api/admin/activities" -Method Post -Headers $headers -ContentType $json -Body $body
$id = $activity.data
1..2 | ForEach-Object {
    Invoke-RestMethod "$api/admin/activities/$id/publish" -Method Post -Headers $headers
}
(Invoke-RestMethod "$api/activities/$id" -Headers $headers).data
```

两次发布应返回同一活动 ID。详情中的 `status` 为 `1`，`initialStock` 和 `stock` 均为 `100`。重新执行整段脚本会创建新的商品和活动。

</details>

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
| POST | `/activities/{id}/seckill` | 登录后预扣库存，返回订单号与 PROCESSING。尚未接入异步落库，仅用于隔离测试 |

前两个接口允许匿名调用。其余接口需要在 `authorization` 请求头中携带登录令牌。当前开发环境中，所有登录用户均可调用管理接口。

<a id="tests"></a>
## 🧪 测试验证

确认 `docker compose ps` 中两个服务均为 `healthy` 后，在项目根目录运行 `mvn.cmd test`。测试连接本地 MySQL 和 Redis，请使用独立开发环境。

| 测试 | 验证内容 |
| --- | --- |
| [LoginTest](src/test/java/com/seckill/LoginTest.java) | 匿名访问、验证码重用、会话续期、并发生成 ID |
| [ActivityTest](src/test/java/com/seckill/ActivityTest.java) | 主键回填、商品关联、金额及库存校验、草稿可见性、同内容活动独立创建和重复发布 |

重复发布用例先预热 10 件库存，再将 Redis 中的余量改为 7 件。再次发布后，详情仍应返回 7 件。登录测试会创建或复用测试账号，发布和并发测试仅在一次性 MySQL 库 `seckill_order_test` 和隔离 Redis 下启用，需设置 `SECKILL_ORDER_TEST=true`。并发用例覆盖多用户抢购和同一用户重复提交。

<a id="roadmap"></a>
## 🧩 后续规划

- **抢购与下单**。用 Lua 原子校验活动时间、限购和库存，通过 MySQL 条件扣减与唯一索引保护订单写入。
- **异步交易**。通过 RocketMQ 投递下单事件，处理重复消费、失败重试和库存补偿。
- **订单生命周期**。模拟支付和超时取消，验证两者并发发生时的订单状态和库存变化。
- **性能验证**。对比同步与异步下单的吞吐量、P99 延迟和消息积压，核对订单数量及最终库存。

当前仓库包含订单表和 RocketMQ 生产者配置，尚未提供下单、支付或取消接口。需要单独验证云端连接时，在本地 `.env` 配置 `ROCKETMQ_NAME_SERVER=主机:端口`，使用 `--spring.profiles.active=cloud` 启动应用。

---

登录、拦截器、统一响应和 Redis ID 生成部分沿用黑马点评课程练习工程的基础代码，保留原有署名。
