# 限时抢购与订单交易系统

基于 Java 21、Spring Boot 3.5.8、MyBatis-Plus、MySQL 8.4 和 Redis 7 的秒杀后端。当前版本可以完成验证码登录、录入商品、创建活动、发布库存和查看活动详情。订单表已建好，抢购下单、异步消费、支付与超时取消仍在开发计划中。

## 当前业务流程

1. 调用 `POST /user/code` 和 `POST /user/login` 完成登录。首次登录自动注册，`GET /user/me` 可验证会话。
2. 创建商品，使用返回的商品 ID 创建活动草稿。同一商品可以参加多场活动，每场活动拥有独立库存。
3. 发布活动时，MySQL 仅允许草稿转为已发布，Redis 用 `SET NX` 初始化库存。再次发布同一活动不会覆盖剩余数量。
4. 登录后可查看已发布活动。发布状态只决定可见性，抢购时还需校验活动起止时间。

## 开发环境

准备 JDK 21、Maven 3.9 和 Docker Compose。以下 PowerShell 命令从仓库根目录执行。默认服务仅监听本机，所有管理接口当前只检查登录，适用于本地学习与联调。

## 启动

首次启动时用下方命令生成本地 `.env`，Git 会忽略此文件。已有数据卷依赖原凭据，请保留原文件。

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

MySQL 和 Redis 仅映射到本机。MySQL 首次初始化空卷时运行 `sql/001_init.sql`，创建用户、商品、活动、订单四张表。重启不会重新执行脚本。使用 `docker compose stop` 暂停容器并保留数据。应用在前台时按 Ctrl+C 停止。

`mvn.cmd test` 使用上述独立开发库和 Redis，创建或复用测试手机号 13900000001，并生成短期会话和测试序列。请勿指向生产环境。

## 验证登录

仅本机开发使用，验证码存入 Redis，有效期 60 秒。未接入短信。以下示例在另一 PowerShell 窗口执行，不会打印令牌或验证码。

```powershell
$base = 'http://127.0.0.1:18089/user'
$phone = '13900000001'
Invoke-RestMethod "$base/code?phone=$phone" -Method Post
$code = docker compose exec -T redis sh -c 'REDISCLI_AUTH=$REDIS_PASSWORD redis-cli --raw GET seckill:code:13900000001'
$body = @{phone=$phone; code=[string]$code} | ConvertTo-Json
$result = Invoke-RestMethod "$base/login" -Method Post -ContentType application/json -Body $body
Invoke-RestMethod "$base/me" -Headers @{authorization=$result.data}
```

登录创建 30 分钟会话。携带有效令牌的请求会续期。手机号首次登录自动注册。未登录查询返回 401，错误或已使用的验证码返回 400。

## 云端 RocketMQ

默认启动支持登录和活动准备，无需连接 RocketMQ。需要使用云端消息服务时，在 `.env` 增加 `ROCKETMQ_NAME_SERVER=主机:端口`。云端启动命令如下。

```powershell
java -jar target/seckill-system-0.0.1-SNAPSHOT.jar --spring.profiles.active=cloud
```

使用独立的开发生产者组。当前阶段没有交易消息、消费者和自动建 Topic 操作。应用启动成功不代表消息已投递。

## 业务边界

保留 Redis 登录、用户上下文、MyBatis-Plus、统一响应和 Redis ID 生成。商品和活动支持以下接口，订单目前只有表结构。订单唯一键限制一个用户每场活动一笔订单，包括已取消订单。后续确定取消后是否允许重抢，再决定是否调整约束。


## 活动准备

四个接口均沿用登录令牌，任何登录用户都能调用。金额使用整数分，时间使用北京时间。示例中的编号请替换成上一步返回的 data。

| 请求 | 参数或结果 |
| --- | --- |
| POST /admin/products | `{"name":"耳机","originalPrice":29900}` 返回商品编号 |
| POST /admin/activities | `{"productId":1,"title":"上午场","seckillPrice":9900,"stock":10,"beginTime":"2099-01-01 10:00:00","endTime":"2099-01-01 11:00:00"}` 返回草稿编号 |
| POST /admin/activities/1/publish | 无请求体，返回活动编号 |
| GET /activities/1 | 返回商品、活动时间、发布状态及剩余库存。草稿返回 404 |

每次提交创建请求都会生成新编号。重复发布同一编号不会重置库存。活动库存键 `seckill:stock:{1}` 按结束时间设置有效期。MySQL 发布状态与 Redis 写入没有跨库事务，抢购接入前还需决定异常恢复机制。状态 1 表示已发布，是否在抢购时间内另行判断。

## 验证与代码来源

运行 `mvn.cmd test` 前请确认两个开发容器处于 healthy 状态。登录测试会复用测试账号。活动测试使用 MySQL 事务回滚，短期 Redis 测试键独立过期。测试覆盖主键回填、草稿可见性、重复发布保护、库存及金额校验。

本项目从黑马点评课程练习工程提取了登录、拦截器、统一响应和 Redis ID 生成等基础代码，保留原有署名。商品与活动模块围绕独立的限时抢购场景设计。建表脚本位于 [sql/001_init.sql](sql/001_init.sql)，接口测试见 [ActivityTest](src/test/java/com/seckill/ActivityTest.java) 和 [LoginTest](src/test/java/com/seckill/LoginTest.java)。
