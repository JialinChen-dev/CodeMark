# scripts/jmeter 使用说明

> 压测方案与原理见 `每日工程/Day35-JMeter压测计划.md`、`每日工程/Day35-压测原理与面试拷问.md`。
> 本目录只放可执行资产：数据准备脚本、阶段一 `.jmx`、数据 CSV、结果目录。

## 1. 前置条件

- 四个服务在跑：gateway 8080、user 8081、content 8082、interaction 8083。
- MySQL / Redis / Kafka / Nacos 在跑；`.env` 中 `CODEMARK_KAFKA_ENABLED=true`。
- JMeter 5.6.3：`D:\JMeter\apache-jmeter-5.6.3\bin\jmeter.bat`。
- **所有命令都在仓库根目录执行**（CSV 默认相对路径是 `scripts/jmeter/data`）。

## 2. 准备测试数据

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\jmeter\prepare-data.ps1
```

产出：

- `data/users.csv`：110 个测试用户 + token（token 有效期 2 小时，过期后重跑脚本刷新）。
- `data/contents-hot.csv`、`contents-cold-10/50/100.csv`、`contents-cold-reserve.csv`、`videos.csv`、`contents.csv`。
- `data/pairs.csv`（110 用户 × 400 内容唯一配对）、`hot.csv`（同内容不同用户）、`danmaku-users.csv`、`rate-limit.csv`、`keywords.csv`。
- 数据库：110 个 `u_bench*` 用户、400 条 `[BENCH]` 内容（status=1）、8000 条历史弹幕。

脚本可重跑：用户已存在会跳过注册；内容已存在会跳过发布；弹幕用确定性 ID + `INSERT IGNORE`。

**冷集合口径（Day35 修正）**：热集合是 1–20 + 161–170，冷集合只从 201–400 的「未访问池」取（`-10`=201–210、`-50`=211–260、`-100`=261–360），严格不相交；`contents-cold-reserve.csv` 是 184–200 + 361–400 的预留池，供后续轮次换新冷数据。冷数据每跑一轮即被写入缓存，不能重复使用。

## 3. 冒烟（每次开压前先跑）

```powershell
& 'D:\JMeter\apache-jmeter-5.6.3\bin\jmeter.bat' -n `
  -t scripts\jmeter\scenarios\C-detail-hot-ramp.jmx `
  -Jthreads=1 -Jramp=1 -Jduration=5 `
  -l scripts\jmeter\results\smoke-detail.jtl `
  -e -o scripts\jmeter\reports\smoke-detail
```

判定：`Err: 0`，且 HTTP 200 + 业务 `code=200`。

## 4. 阶段一：分层容量

统一参数：`-Jthreads` / `-Jramp` / `-Jduration` / `-Jhost` / `-Jport` / `-JdataDir`。

| 场景 | 脚本 | 入口 | 关键参数 |
|---|---|---|---|
| C1 详情热 | `C-detail-hot-ramp.jmx` | 8082 | `-Jthreads=10/50/100/200/400 -Jramp=30 -Jduration=180` |
| C2 详情冷启动 | `C-detail-cold.jmx` | 8082 | `-Jthreads=10/50/100 -Jdata=contents-cold-10.csv`（再换 `-50` / `-100`） |
| C3/C4 列表 | `C-list-ramp.jmx` | 8082 | `-Jsort=latest` 或 `-Jsort=hot` |
| C5 搜索 | `C-search-ramp.jmx` | 8082 | `-Jthreads=10/50/100/200` |
| C6 弹幕历史 | `C-danmaku-list-ramp.jmx` | 8083 | `-Jthreads=10/50/100/200` |
| C7 点赞分散 | `C-like-ramp.jmx` | 8083 | `-Jdata=pairs.csv -Jthreads=10/20/50/100` |
| C8 点赞热点 | `C-like-ramp.jmx` | 8083 | `-Jdata=hot.csv -Jthreads=10/20/50/100` |
| C9 弹幕合规 | `C-danmaku-send-ramp.jmx` | 8083 | `-Jthreads=10/50/100 -Jduration=120`（每用户 3.5 秒一次） |
| C10 频控正确性 | `C-danmaku-rate-limit.jmx` | 8083 | 无参数；预期 3 × 200 + 7 × 3006 |

每档之间至少空闲 60 秒；写场景要等 Kafka lag 归零后再进下一档。

## 5. 结果

- 原始数据：`results/*.jtl`
- HTML 报告：`reports/<run-name>/index.html`
- P95 = Aggregate Report 的 `95% Line`；有效吞吐按 `success=true` 统计。

## 6. 清理

```powershell
# 只清点赞 / 弹幕 / 通知并重置计数（保留用户和内容，方便复跑）
powershell -ExecutionPolicy Bypass -File .\scripts\jmeter\cleanup-bench-data.ps1

# 全部清掉（内容 + 用户）
powershell -ExecutionPolicy Bypass -File .\scripts\jmeter\cleanup-bench-data.ps1 -DropContent -DropUsers
```

清理前先确认 Kafka 消费 lag = 0，否则异步事件会再次改写计数。

## 7. 注意

- 直连写接口（点赞 / 弹幕）手工带 `X-User-Id`，只用于容量隔离；最终对外口径仍以 8080 端到端为准。
- 冷启动脚本是**一次性探针**（`loops=1`），不要当持续容量测试使用。
- 不要把 `results/`、`reports/` 提交到 git（已加 `.gitignore`）。
