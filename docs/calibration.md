# 阈值校准

阈值只能在真实数据上定。这份文档说明怎么用 `Calibrate` 做这件事。

## 为什么需要它

没有校准，「把 z 阈值从 3.0 调到 3.5 会怎样」这个问题**无法回答**——
任何基线算法调整都是盲改，改完只能等线上跑几天看有没有人抱怨。

有了它，改完立刻能看到：在历史上，新阈值会触发几次。

## 前置：灰度期先只记录

```yaml
# gd_check.detect_json
{"mode": "AUTO", "thresholds": {"zFull": 3.0}, ...}
```

灰度期所有检查都应当**只记录不判定**（状态 `OBSERVING`）。
理由：阈值还没定，此时判出来的异常没有参考价值，而它们会污染
误报率的统计口径。

攒够 **4 周**的指标点后再校准——少于 4 周，MAD 基线本身不稳。

## 跑

```bash
CP=~/.m2/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar

java -cp "guarddata-engine/target/classes:$CP" \
  com.liusongboyy.guarddata.engine.calibrate.Calibrate \
  --jdbc "jdbc:mysql://127.0.0.1:3306/guarddata_ask" \
  --user root --password root \
  --check 1 --from 2026-10-01 --to 2026-11-30 \
  --threshold 2.0,2.5,3.0,3.5,4.0
```

参数：

| 参数 | 说明 |
|---|---|
| `--jdbc` / `--user` / `--password` | 连的是**本系统的库**（`guarddata_ask`），不是业务库 |
| `--check` | 检查 id |
| `--from` / `--to` | 指标点的时间范围 |
| `--threshold` | 要扫的阈值，逗号分隔。省略用 2.0/2.5/3.0/3.5/4.0 |
| `--no-detail` | 只给统计，不列明细 |

**它只读 `gd_metric_point` 与 `gd_check`，不碰业务库**——所以能在任何环境安全跑。

## 读输出

```
── 阈值扫描 ──
  z≥2.0  FAIL 1 次 · WARN 1 次 / 共 10 点（FAIL 率 10.0%）
  z≥3.0  FAIL 1 次 · WARN 0 次 / 共 10 点（FAIL 率 10.0%）
```

**判定有两档**：

- `z ≥ 阈值` → FAIL，**进告警卡片**
- `z ≥ 阈值的一半` → WARN，只是"留意一下"

调阈值要看 **FAIL 率**。把 WARN 当误报统计会让阈值定得偏高——
那会让真异常漏掉。

明细里的每一条都标了 FAIL / WARN，并带上当日值、基线中心与 z 值。

## 定阈值

1. 逐条看明细，人工标「真异常」还是「误报」
2. 选让**误报率 < 15%** 且漏报可接受的那个阈值
3. 写进检查的 `detect_json`：

```json
{"mode": "AUTO", "thresholds": {"zFull": 3.5}, ...}
```

**工具只给数据，不替你决定。** 阈值取决于业务能容忍多少误报——
一个每天报 5 次的检查会被静音，而静音之后真异常也看不见了。

## 已知的局限

**前十几个点的触发偏多。** 基线至少要 8 个历史点才算得出来，
而刚刚够 8 个点时 MAD 估计不稳，容易误报。

所以：

- 校准窗口要**跳过最早的那批点**，或者
- 门槛提高（用更高的 `minHistoryForMad`）

这条在 `CalibrationSweepTest` 里有断言（`z≥4.0 在纯噪声上一次都不触发`
是不现实的要求），也是 M5 要用**真实数据**而不是合成数据定阈值的原因。
