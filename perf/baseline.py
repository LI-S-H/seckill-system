"""隔离环境中的 Redis 预扣测试。只使用本地回环地址。"""
import argparse
import csv
import json
import math
import os
import re
import secrets
import shutil
import subprocess
import time
import urllib.request
from contextlib import ExitStack
from datetime import datetime, timedelta, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent


def verify(messages, count, repeat, initial, stock, buyers, pending):
    """校验每个用户收到的订单号以及库存、购买标记、待投递成员。"""
    expected = min(initial, 1 if repeat else count)
    required = {("1" if repeat else str(i)) for i in range(1, count + 1)}
    receipts = set()
    seen = set()
    accepted = 0
    for message in messages:
        uid, _, order = message.partition(":")
        if order != "sold":
            if not order.isdecimal() or buyers.get(uid) != order:
                raise ValueError(f"无效回执或购买标记不符 {message}")
            receipts.add(message)
            accepted += 1
        seen.add(uid)
    if (len(messages) != count or seen != required or stock != initial - expected
            or accepted != (count if repeat else expected)
            or len(buyers) != expected or len(set(buyers.values())) != expected
            or receipts != pending or len(receipts) != expected):
        raise ValueError(f"数量或成员不符 {len(messages)=} {stock=} {len(buyers)=} {len(pending)=} {accepted=}")


def run(*cmd, **kwargs):
    return subprocess.check_output(cmd, **kwargs).decode("utf8", "replace").strip()


def launch(stack, image, port, *args, env=None, options=()):
    cid = run("docker", "run", "-d", "--rm", "-p", f"127.0.0.1::{port}",
              *options, image, *args, env=env)
    stack.callback(run, "docker", "stop", cid)
    address = run("docker", "port", cid, str(port))
    if not address.startswith("127.0.0.1:"):
        raise RuntimeError(address)
    return cid, address.split(":")[1]


def report(folder, total, repeat, stock, activity, redis):
    with (folder / "result.jtl").open(encoding="utf-8-sig") as f:
        rows = list(csv.DictReader(f))
    if not rows or any(row["success"] != "true" for row in rows):
        raise ValueError(f"请求异常，查看 {folder}/result.jtl 和 jmeter.log")
    prefix = lambda key: f"seckill:{key}:{{{activity}}}"
    pairs = redis("HGETALL", prefix("buyers")).splitlines()
    buyers = dict(zip(pairs[::2], pairs[1::2], strict=True))
    pending = set(redis("ZRANGE", prefix("pending"), "0", "-1").splitlines())
    left = int(redis("HGET", prefix("activity"), "stock"))
    messages = [r["responseMessage"] for r in rows]
    verify(messages, total, repeat, stock, left, buyers, pending)
    times = sorted(int(r["elapsed"]) for r in rows)
    duration = max(int(r["timeStamp"]) + int(r["elapsed"]) for r in rows) - min(int(r["timeStamp"]) for r in rows)
    return dict(case=folder.name, requests=total, duration_ms=duration,
                qps=round(total * 1000 / max(duration, 1), 1),
                p95_ms=times[math.ceil(total * .95)-1], p99_ms=times[math.ceil(total * .99)-1],
                sold_out=sum(m.endswith(":sold") for m in messages),
                reserved=len(buyers), remaining=left, pending=len(pending))


def baseline(args, stack):
    out = ROOT / "target" / ("perf-" + datetime.now().strftime("%Y%m%d-%H%M%S"))
    out.mkdir(parents=True)
    print(out, flush=True)
    # 拒绝远程 Docker 上下文，避免临时容器在其他主机启动。
    endpoint = run("docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}")
    if os.getenv("DOCKER_HOST") or not endpoint.startswith("npipe://"):
        raise RuntimeError("需要本机 Docker Desktop 命名管道，请检查 DOCKER_HOST 和 docker context")
    env = {k: v for k, v in os.environ.items()
           if k.upper() not in {"JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "JAVA_OPTIONS"}
           and not k.upper().startswith(("SPRING_", "SECKILL_", "ROCKETMQ_", "MYSQL_", "REDIS_"))}
    password = secrets.token_hex(20)
    env.update(MYSQL_DATABASE="seckill_system", MYSQL_USER="seckill",
               MYSQL_ROOT_PASSWORD=secrets.token_hex(24), MYSQL_PASSWORD=password,
               REDIS_PASSWORD=password, REDISCLI_AUTH=password)
    # 新副本只含项目源码和构建描述，不读取开发目录下的 .env 和旧 class。
    shutil.copy(ROOT / "pom.xml", out)
    shutil.copytree(ROOT / "src" / "main", out / "src" / "main")
    subprocess.run(["mvn.cmd", "-q", "-DskipTests", "package"], cwd=out, env=env, check=True)
    jar, = (out / "target").glob("*.jar")
    db, env["MYSQL_PORT"] = launch(stack, "mysql:8.4", 3306, env=env, options=(
        "-e", "MYSQL_DATABASE", "-e", "MYSQL_USER", "-e", "MYSQL_ROOT_PASSWORD", "-e", "MYSQL_PASSWORD",
        "-e", "TZ=Asia/Shanghai", "--mount",
        f"type=bind,src={ROOT / 'sql' / '001_init.sql'},dst=/docker-entrypoint-initdb.d/001.sql,readonly"))
    cache, env["REDIS_PORT"] = launch(stack, "redis:7-alpine", 6379, "sh", "-c",
        'exec redis-server --requirepass "$REDISCLI_AUTH"', options=("-e", "REDISCLI_AUTH"), env=env)

    def redis(*args):
        return run("docker", "exec", cache, "redis-cli", "--raw", *args)

    for _ in range(90):
        if run("docker", "exec", db, "sh", "-c",
               'MYSQL_PWD="$MYSQL_PASSWORD" mysql -h127.0.0.1 -useckill seckill_system -Nse "select count(id) from tb_user" || true',
               stderr=subprocess.DEVNULL) == "0":
            break
        time.sleep(1)
    else:
        raise TimeoutError("隔离库启动失败")
    if redis("PING") != "PONG":
        raise RuntimeError("Redis 未就绪")
    app_log = stack.enter_context((out / "app.log").open("wb"))
    app = subprocess.Popen(["java", "-Duser.timezone=Asia/Shanghai", "-jar", str(jar),
                            "--server.port=0", "--spring.profiles.active=local-perf"],
                           cwd=out, env=env, stdout=app_log, stderr=subprocess.STDOUT)
    stack.callback(app.wait, 15)
    stack.callback(app.terminate)
    for _ in range(90):
        match = re.search(r"Tomcat started on port (\d+)", (out / "app.log").read_text("utf8", errors="replace"))
        if match:
            port = match[1]
            break
        if app.poll() is not None:
            raise RuntimeError("应用启动失败，查看 app.log")
        time.sleep(1)
    else:
        raise TimeoutError("应用启动超时")
    total = args.threads * args.loops
    # 预置临时登录会话，保留真实的登录拦截和续期，不测验证码发送。
    tokens = [secrets.token_hex(16) for _ in range(total)]
    lines = "".join(f"HSET seckill:token:{token} id {i} nickName perf icon test\nEXPIRE seckill:token:{token} 1800\n"
                    for i, token in enumerate(tokens, 1))
    result = run("docker", "exec", "-i", cache, "redis-cli", "--raw", input=lines.encode())
    if result.splitlines() != ["3", "1"] * total:
        raise RuntimeError("预置会话失败")
    http = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def post(path, body=None):
        req = urllib.request.Request(f"http://127.0.0.1:{port}/admin/{path}",
            data=json.dumps(body).encode() if body else b"",
            headers={"authorization": tokens[0], "Content-Type": "application/json"})
        with http.open(req, timeout=10) as res:
            obj = json.load(res)
        if not obj["success"]:
            raise RuntimeError(obj)
        return obj.get("data")

    product = post("products", dict(name="perf", originalPrice=1000))
    summary = []
    for name, stock, repeat in [("warmup", total, False), ("limited", total // 10, False),
                                ("repeat", total, True), ("full", total, False)]:
        now = datetime.now(timezone(timedelta(hours=8)))
        aid = post("activities", dict(productId=product, title=name, seckillPrice=500, stock=stock,
            beginTime=(now - timedelta(minutes=1)).strftime("%Y-%m-%d %H:%M:%S"),
            endTime=(now + timedelta(hours=1)).strftime("%Y-%m-%d %H:%M:%S")))
        post(f"activities/{aid}/publish")
        folder = out / name
        folder.mkdir()
        shutil.copy(HERE / "reserve.jmx", folder)
        (folder / "users.csv").write_text("".join(f"{i},{tokens[i-1]}\n" for i in
            ([1] * total if repeat else range(1, total+1))), encoding="ascii")
        print(name, flush=True)
        subprocess.run(["java", "-jar", str(args.jmeter.resolve() / "bin/ApacheJMeter.jar"),
            "-n", "-t", "reserve.jmx", "-l", "result.jtl", "-j", "jmeter.log",
            f"-Jthreads={args.threads}", f"-Jloops={args.loops}", f"-Jactivity={aid}", f"-Jport={port}",
            "-Jjmeter.save.saveservice.timestamp_format=ms", "-Jsampleresult.timestamp.start=true"],
            cwd=folder, env=env, check=True, timeout=240)
        row = report(folder, total, repeat, stock, aid, redis)
        print(row, flush=True)
        summary.append(row)
        (out / "summary.json").write_text(json.dumps(summary, indent=2), encoding="utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--jmeter", type=Path, required=True, help="JMeter 安装目录")
    parser.add_argument("--threads", type=int, default=20)
    parser.add_argument("--loops", type=int, default=50)
    args = parser.parse_args()
    if not (args.jmeter / "bin/ApacheJMeter.jar").is_file():
        parser.error("请指定 JMeter 根目录")
    if not (1 <= args.threads <= 100 and 10 <= args.threads * args.loops <= 10000):
        parser.error("线程数 1 到 100，每场请求总数 10 到 10000")
    with ExitStack() as stack:
        baseline(args, stack)
