package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.engine.incident.ScheduleTick;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 按检查的 cron 定时执行检查。
 *
 * <h2>为什么不用调度框架（Quartz / xxl-job / Spring 的 TaskScheduler）</h2>
 *
 * <p>核心矛盾：**检查是数据库里的配置，可以在运行时增删改**。
 * 而动态注册的调度（{@code TaskScheduler.schedule}）需要在增删改时同步，
 * 漏同步的表现是「新建的检查不生效，要重启服务」——
 * 那是最难被发现的一类失败（chatdata 的 {@code SubscriptionScheduler}
 * 注释里有完整论述）。
 *
 * <p>所以用**固定间隔轮询**：每 30 秒扫一遍启用的检查，问「这一分钟该不该跑」。
 * 配置改了下一轮自然生效，不需要任何注册/注销代码。
 *
 * <p>代价是轮询本身的开销（每 30 秒一次 {@code SELECT}），对百级检查可忽略。
 * 收益是**没有状态可不同步**。
 *
 * <p>Quartz 的持久化调度能省这次轮询，但它引入一整套表、一套线程池、
 * 以及"Quartz 里的配置与 gd_check 不一致"这个新问题——
 * 而那恰恰是我们要避免的（配置只有一个来源）。
 *
 * <h2>三个必须做对的细节</h2>
 *
 * <ol>
 *   <li><b>截断到分钟</b>：30 秒轮询不截断的话，同一个 cron 会在同一分钟
 *       内命中两次，检查跑两遍。用 {@link ScheduleTick#fires} 与
 *       {@code lastMinute} 双重保证</li>
 *   <li><b>去重靠数据库，不靠内存</b>：多实例部署时内存去重会漏。
 *       {@code countRunsAt(checkId, ts)} 是唯一依据</li>
 *   <li><b>一条检查失败不能停摆整轮</b>：逐条 try/catch。一条 SQL 写错的检查
 *       不该让其它 99 条都不跑</li>
 * </ol>
 *
 * <h2>串行执行，不并发</h2>
 *
 * <p>本类**不用线程池**：一轮里逐条执行。理由与 ADR-0003 同一个方向——
 * 监控系统不该因为自己跑得快而拖垮被监控的库。串行是最强的限流。
 *
 * <p>代价是一轮跑得慢（100 条 × 2 秒 = 200 秒），而 30 秒的 tick 间隔
 * 会让 {@code running} 标志跳过后续几轮。那是**正确的行为**：
 * 宁可检查晚几分钟，也不要同时向业务库发 100 条查询。
 */
@Component
public class CheckScheduler {

    private static final Logger log = LoggerFactory.getLogger(CheckScheduler.class);

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");

    private final CheckMapper checkMapper;
    private final CheckRunService runner;
    private final ObjectMapper json;
    private final boolean enabled;

    /** 上一轮的分钟。避免同一分钟内重复扫描。 */
    private volatile String lastMinute;

    /** 防止上一轮还没跑完就进下一轮。合并与检查执行都是数据库密集操作。 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    public CheckScheduler(CheckMapper checkMapper, CheckRunService runner, ObjectMapper json,
                          @Value("${guarddata.check.scheduler-enabled:true}") boolean enabled) {
        this.checkMapper = checkMapper;
        this.runner = runner;
        this.json = json;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${guarddata.check.tick-interval-ms:30000}",
            initialDelayString = "${guarddata.check.initial-delay-ms:45000}")
    public void tick() {
        if (!enabled) {
            return;
        }
        Instant now = Instant.now();
        String minute = ScheduleTick.minuteOf(now).toString();
        if (minute.equals(lastMinute)) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            // 上一轮还在跑：跳过而不是排队。排队会让积压越滚越大
            log.debug("上一轮检查执行尚未结束，跳过本次 tick");
            return;
        }
        lastMinute = minute;
        try {
            runDueChecks(now);
        } finally {
            running.set(false);
        }
    }

    /**
     * 跑这一分钟该跑的检查。
     *
     * @return 实际执行的条数（测试用）
     */
    int runDueChecks(Instant now) {
        List<CheckRow> checks;
        try {
            checks = checkMapper.selectAllEnabled();
        } catch (RuntimeException e) {
            // 读配置都失败了：记日志，下一轮重试。不让 @Scheduled 抛出去——
            // 抛出去在本实例上仍会继续，但日志会长得更难看
            log.error("读取启用的检查失败（下一轮重试）：{}", e.getMessage());
            return 0;
        }

        int ran = 0;
        int skippedDone = 0;
        int failed = 0;

        for (CheckRow check : checks) {
            Schedule schedule = scheduleOf(check);
            if (schedule == null) {
                continue;
            }
            if (!ScheduleTick.fires(schedule.cron(), now, schedule.zone())) {
                continue;
            }

            // 业务日期由 schedule 的 windowOffset 决定
            LocalDate day = ScheduleTick.businessDate(now, schedule.zone(), schedule.offset());
            LocalDateTime ts = day.atStartOfDay();

            // 已经跑过就跳过。**这是多实例去重的唯一依据**
            try {
                if (checkMapper.countRunsAt(check.id(), ts) > 0) {
                    skippedDone++;
                    continue;
                }
            } catch (RuntimeException e) {
                log.warn("检查 {} 的去重查询失败，本轮跳过：{}", check.id(), e.getMessage());
                continue;
            }

            try {
                runner.runOnce(check.id(), day);
                ran++;
                log.info("定时执行检查 id={} name={} 业务日期={}", check.id(), check.name(), day);
            } catch (RuntimeException e) {
                // **逐条 catch**：一条检查失败不能让其余的不跑
                failed++;
                log.warn("定时执行检查 id={} name={} 失败（继续执行其它检查）：{}",
                        check.id(), check.name(), e.getMessage());
            }
        }

        if (ran > 0 || failed > 0) {
            log.info("本轮检查执行完成：执行 {}，已存在跳过 {}，失败 {}",
                    ran, skippedDone, failed);
        }
        return ran;
    }

    /** 解析一条检查的执行计划。无法解析时返回 null（跳过它，不抛）。 */
    Schedule scheduleOf(CheckRow check) {
        String raw = check.scheduleJson();
        if (raw == null || raw.isBlank()) {
            // 没有计划 = 用默认（每天 06:00 查昨天）。不给默认的话
            // 老数据（早于 schedule 功能）会永远不跑，而没人知道为什么
            return new Schedule("0 0 6 * * *", DEFAULT_ZONE, -1);
        }
        try {
            JsonNode node = json.readTree(raw);
            String cron = node.path("cron").asString("");
            if (cron.isBlank()) {
                return new Schedule("0 0 6 * * *", DEFAULT_ZONE, -1);
            }
            String tz = node.path("timezone").asString("");
            ZoneId zone;
            try {
                zone = tz.isBlank() ? DEFAULT_ZONE : ZoneId.of(tz);
            } catch (RuntimeException e) {
                log.warn("检查 {} 的时区「{}」无效，按 {} 处理", check.id(), tz, DEFAULT_ZONE);
                zone = DEFAULT_ZONE;
            }
            JsonNode off = node.path("windowOffset");
            int offset = off.isIntegralNumber() ? off.asInt() : -1;
            return new Schedule(cron, zone, offset);
        } catch (RuntimeException e) {
            log.warn("检查 {} 的 scheduleJson 无法解析，按默认计划处理：{}",
                    check.id(), e.getMessage());
            return null;
        }
    }

    /** 一条检查的执行计划。 */
    record Schedule(String cron, ZoneId zone, int offset) {
    }
}
