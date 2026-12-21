# 秒杀系统压测

[异步下单压测报告](batch-orders.md)记录云端 RocketMQ 批量写入对照、合并超时提醒及集中取消结果。[万笔订单测试](batch-orders.md#local-pull)对比拉取间隔与入口速率对落库吞吐和延迟的影响。

[抢购接口复测](batch-orders.md#http-retest)对比仅执行 Redis 预扣和启用本地 RocketMQ 异步下单两种模式，每轮 20,000 次请求。

## 文件说明

| 文件 | 用途 |
| --- | --- |
| [baseline.py](baseline.py) | 构建应用，启动隔离的 MySQL 和 Redis，预置会话、商品及活动，调用 JMeter 并核对 Redis 数据 |
| [reserve.jmx](reserve.jmx) | JMeter 测试计划，读取用户令牌，向 `POST /activities/{id}/seckill` 发送请求并分类记录响应 |
| [test_baseline.py](test_baseline.py) | 验证统计脚本对限量抢购、重复请求和不一致数据的判定 |
| [batch-orders.md](batch-orders.md) | 异步下单与超时取消的测试环境、逐轮数据、指标口径和结果分析 |

## 本地预扣测试

计时范围从 HTTP 请求发出到收到抢购回执，包含会话校验与续期、活动校验、限购判断、订单号生成及 Redis 预扣。MySQL 用于准备商品和活动。测试关闭 RocketMQ，预扣记录保留在 `pending` 中。

异步下单测试另行配置 RocketMQ Topic 和消费组，并在应用中记录预扣、消息投递、事务提交和库存释放时间。

### 运行环境

Windows PowerShell、Python 3.12、JDK 21、Maven、Docker Desktop 和 JMeter 5.6.3。容器镜像为 `mysql:8.4` 和 `redis:7-alpine`。启动 Docker Desktop 后，在仓库根目录执行以下命令，`JMETER_HOME` 指向 JMeter 安装目录。

```powershell
python -B perf/test_baseline.py
python -B perf/baseline.py --jmeter "$env:JMETER_HOME" --threads 20 --loops 50
```

`--threads` 指定并发线程数（1～100），`--loops` 指定每线程请求次数。两者乘积为每场请求数（10～10,000）。每个线程收到响应后发起下一次请求。脚本为各场景分别启动 JMeter，共用同一应用实例，结束后停止应用并回收临时容器。

### 测试场景

默认每场 1,000 次请求。预热场景 `warmup` 单独记录，下表为三个正式场景的预期结果。

| 场景 | 用户请求分布 | 初始库存 | 成功预扣 | 售罄响应 | 剩余库存 |
| --- | --- | ---: | ---: | ---: | ---: |
| `limited` | 1,000 人各请求一次 | 100 | 100 | 900 | 0 |
| `repeat` | 同一用户请求 1,000 次 | 1,000 | 1 | 0 | 999 |
| `full` | 1,000 人各请求一次 | 1,000 | 1,000 | 0 | 0 |

重复请求应返回同一订单号。仅 HTTP 409 且业务提示为“库存不足”的响应计入售罄。各场景核对响应订单号、购买标记、待投递记录和剩余库存。

### 输出与指标

结果保存在 `target/perf-日期-时间/`。`summary.json` 按场景汇总统计，各场景的 `result.jtl` 保存请求明细，`jmeter.log` 和 `app.log` 分别记录压测端和应用日志。`users.csv` 包含测试令牌，不随报告发布。

| 字段 | 统计口径 |
| --- | --- |
| `requests`、`duration_ms` | 请求总数、首个请求发出至最后一个响应返回的时间 |
| `qps` | 请求总数除以场景耗时（秒），包含售罄和重复请求 |
| `p95_ms`、`p99_ms` | HTTP 请求耗时的第 95 和第 99 百分位数，采用最近秩法 |
| `reserved`、`pending` | 购买标记数和待投递记录数 |
| `sold_out`、`remaining` | 售罄响应数和 Redis 剩余库存 |
