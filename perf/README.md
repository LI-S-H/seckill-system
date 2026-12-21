# 本地秒杀预扣压测

云端消费者落库、行锁等待和提醒确认数据见[批量下单压测报告](batch-orders.md)。

这轮测量 POST /activities/{id}/seckill 从 HTTP 请求到返回抢购回执的耗时，覆盖登录会话读取、续期、生成订单号和 Redis Lua 预扣。用户会话预置在隔离 Redis，未压测短信登录。MySQL 用于商品、活动的创建和发布。未启用云端 RocketMQ，预扣完成的订单应全部留在 pending。这里的 QPS 不能当作订单落库吞吐量。

## 运行

使用 Windows PowerShell、Python 3.12、Java 21、Maven、Docker Desktop 和 JMeter 5.6.3。请先启动 Docker Desktop。脚本使用 mysql:8.4 和 redis:7-alpine。无需启动开发版应用或修改 .env。

```powershell
Set-Location E:\Projects\seckill-system
python -B perf/test_baseline.py
python -B perf/baseline.py --jmeter E:\Develop\apache-jmeter-5.6.3 --threads 20 --loops 50
```

脚本在 target/perf-日期-时间 下复制构建所需的源码，创建独立容器和本地随机端口的应用。退出时停止本次应用与临时容器，Docker 自动回收这两个容器。报告和临时构建保留在 target 下。模拟登录令牌只对本次隔离 Redis 有效，避免分享 users.csv 和原始日志。

## 读懂结果

线程数乘每线程循环次数等于每场请求总数。默认 20 个线程连续请求，每场 1000 次。每个场景单独启动 JMeter 进程，应用持续运行。warmup 用于预热应用，不计入正式结果。JMeter 使用闭环请求，响应变慢时发出的请求也会变少。

| 场景 | 初始库存 | 用户 | 预期预扣件数 | 预期售罄响应 | 剩余 |
| --- | ---: | --- | ---: | ---: | ---: |
| limited | 100 | 1000 人各请求一次 | 100 | 900 | 0 |
| repeat | 1000 | 同一个人请求 1000 次 | 1 | 0 | 999 |
| full | 1000 | 1000 人各请求一次 | 1000 | 0 | 0 |

先看脚本退出状态和 summary.json 是否有四组结果。每组都会比对订单号、用户、购买标记、pending 成员与剩余库存。只有 409 且提示“库存不足”才按预期售罄统计，其他异常会停止本轮。重复请求应返回同一个订单号。

- qps 采用总请求数除以首个请求发出到最后一个请求返回的时间，含售罄与重复请求。
- p95_ms、p99_ms 为 HTTP 样本耗时的最近秩分位数。不同场景分开比较。
- reserved 为实际预扣件数，pending 为待投递记录条数。每场的 result.jtl 保存请求明细，app.log 保存应用日志。
- 定位问题先看对应场次的 jmeter.log 和 result.jtl。若有 401 检查会话，若有 500 或 503 查看 app.log。
- 需要对比并发时可改为 10 线程 100 轮、20 线程 50 轮、50 线程 20 轮，保持请求量一致。每档重复三次，记录中位数。短测只能用于初步验证，不能推断系统最大容量。

如需学习计划结构，可用 JMeter GUI 打开 perf/reserve.jmx，查看线程组、CSV 数据源、请求头和响应分类脚本。实际执行请使用上面的 Python 命令，它会传入动态端口和活动 ID 并生成对应会话。

包含 RocketMQ 的下单、超时取消和拉取间隔实验见[异步下单压测报告](batch-orders.md)。这些实验使用独立 Topic 和消费组，另行记录预扣、发送确认、消费开始和事务提交时间。当前脚本只测预扣。
