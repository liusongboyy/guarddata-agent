package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.ObjectAlreadyExistsException;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * 检查的执行计划——读写 Quartz。
 *
 * <h2>为什么走 Scheduler API 而不是直接改 QRTZ_ 表</h2>
 *
 * <p>配置确实存在 Quartz 的表里（JDBC JobStore），但**必须通过
 * {@link Scheduler} 读写**。Quartz 在内存里维护着
 * {@code NEXT_FIRE_TIME} / {@code TRIGGER_STATE} / 行锁，
 * 直接 {@code UPDATE QRTZ_CRON_TRIGGERS} 会让库与内存不一致——
 * 症状是"改了计划不生效"或"触发器无故消失"，而两者都不报错。
 *
 * <p>Quartz 官方文档对此的措辞是"running schedulers must not be modified
 * directly in the database"。
 *
 * <h2>命名约定</h2>
 *
 * <p>一个检查 = 一个 Job + 一个 Trigger，名字都由 checkId 派生：
 * <ul>
 *   <li>Job: {@code check-<id>}，group {@code guard-check}</li>
 *   <li>Trigger: {@code trigger-<id>}，group {@code guard-check}</li>
 * </ul>
 * 用 id 而不是检查名：检查名可以改，而 JobKey 改了等于新建一个 Job，
 * 旧的 Trigger 会留在库里变成孤儿。
 */
@Service
public class CheckScheduleService {

    private static final Logger log = LoggerFactory.getLogger(CheckScheduleService.class);

    /** Job 与 Trigger 的组名。集中在这里，改一处即可。 */
    static final String GROUP = "guard-check";

    private final Scheduler scheduler;
    private final ObjectMapper json;
    private final CheckMapper checkMapper;

    public CheckScheduleService(Scheduler scheduler, ObjectMapper json,
                                CheckMapper checkMapper) {
        this.scheduler = scheduler;
        this.json = json;
        this.checkMapper = checkMapper;
    }

    static JobKey jobKey(long checkId) {
        return JobKey.jobKey("check-" + checkId, GROUP);
    }

    static TriggerKey triggerKey(long checkId) {
        return TriggerKey.triggerKey("trigger-" + checkId, GROUP);
    }

    /**
     * 把一条检查的计划同步进 Quartz。
     *
     * <p>**幂等**：已存在就覆盖。保存检查时无条件调它即可，
     * 不需要在调用点判断"是新建还是编辑"。
     *
     * @param checkId     检查 id
     * @param scheduleJson 执行计划；null 用默认（每天 06:00）
     * @param enabled     检查是否启用。停用的检查会暂停它的 Trigger
     */
    public void sync(long checkId, String scheduleJson, boolean enabled) {
        Schedule s = parse(scheduleJson);

        JobDetail job = JobBuilder.newJob(CheckRunJob.class)
                .withIdentity(jobKey(checkId))
                .usingJobData(CheckRunJob.KEY_CHECK_ID, checkId)
                .withDescription("数据质量检查 #" + checkId)
                .build();

        CronTrigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(triggerKey(checkId))
                .forJob(job)
                .withSchedule(CronScheduleBuilder
                        .cronSchedule(s.cron())
                        // 时区显式给：不设的话用 JVM 默认，而服务器时区与
                        // 用户配置的时区不一致时，表现为"检查在凌晨三点跑"
                        .inTimeZone(TimeZone.getTimeZone(s.zone()))
                        // misfire：错过的触发**立即补一次**而不是全丢。
                        // 检查是"补跑覆盖"的（gd_check_run 唯一键），
                        // 补跑一次没有副作用；而 DO_NOTHING 会让停电后
                        // 那天的数据永远没人看过
                        .withMisfireHandlingInstructionFireAndProceed())
                .build();

        try {
            // **已有 Trigger 时用 rescheduleJob，而不是先删后建。**
            //
            // 先 deleteJob 再 scheduleJob 有一个真实的失败形态：
            // 如果那一刻 Job 正在被 Worker 执行（或刚触发、事务未提交），
            // deleteJob 会成功而 scheduleJob 因为 Job 仍被占用而**静默不生效**。
            // 实测踩到：日志打出了"已同步 cron=0 0 6 * * ?"，
            // 而 Quartz 表里还是旧的 `0 * * * * ?`——**没有任何错误日志**。
            //
            // rescheduleJob 是原子的：换 Trigger 而不动 Job，
            // 正在执行的那次不受影响，下一次按新 cron 走。
            if (scheduler.checkExists(triggerKey(checkId))) {
                // **只换 Trigger，不动 JobDetail。**
                //
                // 曾经试图 addJob(job, replace=true) 先更新 JobDetail，报
                // 「Jobs added with no trigger must be durable」——单独 addJob
                // 的 Job 必须是 durable，而 durable 的 Job 在没有 Trigger 时
                // 会永久驻留（删 Trigger 后删不掉），那不划算。
                //
                // 而且没必要：JobData 里只有 checkId，它不会变。
                // 需要变的是 cron 与时区，而那两样都在 Trigger 上。
                //
                // rescheduleJob 是原子的：正在执行的那次不受影响，
                // 下一次按新 cron 走
                scheduler.rescheduleJob(triggerKey(checkId), trigger);
            } else {
                scheduler.scheduleJob(job, trigger);
            }

            // 停用的检查：Job 建出来但立刻暂停。
            // 不建 Job 的话，重新启用时需要额外的"补建"逻辑，
            // 而那种"状态与配置不同步"正是最难查的一类问题
            if (!enabled) {
                scheduler.pauseTrigger(triggerKey(checkId));
            }
            log.info("已同步检查 {} 的计划：cron={} tz={} 启用={}",
                    checkId, s.cron(), s.zone(), enabled);
        } catch (SchedulerException e) {
            // 同步失败不该让"保存检查"整体失败——配置已经存进 gd_check 了。
            // 但要明确记下：这时 Quartz 与配置不一致，需要重新保存或重启修复
            log.error("同步检查 {} 的计划失败（配置已保存，Quartz 未更新）：{}",
                    checkId, e.getMessage());
        }
    }

    /** 删除一条检查的计划。检查被删时调用，否则会留下一个空跑的 Job。 */
    public void remove(long checkId) {
        try {
            boolean deleted = scheduler.deleteJob(jobKey(checkId));
            if (deleted) {
                log.info("已删除检查 {} 的调度", checkId);
            }
        } catch (SchedulerException e) {
            log.warn("删除检查 {} 的调度失败：{}", checkId, e.getMessage());
        }
    }

    /**
     * 启动时的全量对账。
     *
     * <p>数据库才是配置的事实来源。Quartz 表里可能有：
     * <ul>
     *   <li>检查已删但 Job 还在（孤儿）→ 删掉</li>
     *   <li>检查改了但 Job 没更新（例如直接改库）→ 覆盖</li>
     *   <li>检查新建但 Job 没建（例如上次同步失败）→ 补建</li>
     * </ul>
     *
     * @return 对账统计
     */
    public ReconcileResult reconcile() {
        List<CheckRow> checks = checkMapper.selectAllEnabled();
        Set<Long> alive = new HashSet<>();
        int synced = 0;

        for (CheckRow c : checks) {
            alive.add(c.id());
            sync(c.id(), c.scheduleJson(), c.enabled());
            synced++;
        }

        // 清理孤儿
        int orphans = 0;
        try {
            for (String group : scheduler.getJobGroupNames()) {
                if (!GROUP.equals(group)) {
                    continue;
                }
                for (JobKey key : scheduler.getJobKeys(
                        org.quartz.impl.matchers.GroupMatcher.jobGroupEquals(group))) {
                    long id = idOf(key);
                    if (id > 0 && !alive.contains(id)) {
                        scheduler.deleteJob(key);
                        orphans++;
                    }
                }
            }
        } catch (SchedulerException e) {
            log.warn("清理孤儿调度失败：{}", e.getMessage());
        }

        log.info("调度对账完成：同步 {} 条检查，清理 {} 个孤儿 Job", synced, orphans);
        return new ReconcileResult(synced, orphans);
    }

    /** 对账统计。 */
    public record ReconcileResult(int synced, int orphansRemoved) {
    }

    /**
     * 某个检查的下次触发时间。
     *
     * <p>管理台要显示它——"这条检查什么时候会跑"是配置页该回答的问题，
     * 而只有 Quartz 知道答案（它算了 misfire、时区、cron 的下一次）。
     */
    public Date nextFireTime(long checkId) {
        try {
            Trigger t = scheduler.getTrigger(triggerKey(checkId));
            return t == null ? null : t.getNextFireTime();
        } catch (SchedulerException e) {
            log.debug("读取检查 {} 的下次触发时间失败：{}", checkId, e.getMessage());
            return null;
        }
    }

    /** 触发器的状态（NORMAL / PAUSED / …）。查不到时返回 null。 */
    public String triggerState(long checkId) {
        try {
            return scheduler.getTriggerState(triggerKey(checkId)).name();
        } catch (SchedulerException e) {
            return null;
        }
    }

    /** 立即执行一次（不改变 cron）。管理台的「立即执行」走这条路。 */
    public void triggerNow(long checkId) {
        try {
            if (!scheduler.checkExists(jobKey(checkId))) {
                throw new BusinessException(40902,
                        "检查 " + checkId + " 还没有调度记录，请先保存一次");
            }
            scheduler.triggerJob(jobKey(checkId));
        } catch (SchedulerException e) {
            throw new BusinessException(50000, "触发失败：" + e.getMessage());
        }
    }

    // ── 内部 ──

    /** 从 JobKey 里解出 checkId（`check-42` → 42）。解不出返回 -1。 */
    private static long idOf(JobKey key) {
        String name = key.getName();
        if (!name.startsWith("check-")) {
            return -1;
        }
        try {
            return Long.parseLong(name.substring("check-".length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 解析执行计划。无法解析时用默认值——不让一条坏配置让检查彻底不跑。 */
    Schedule parse(String scheduleJson) {
        if (scheduleJson == null || scheduleJson.isBlank()) {
            return new Schedule("0 0 6 * * ?", "Asia/Shanghai");
        }
        try {
            JsonNode node = json.readTree(scheduleJson);
            String cron = node.path("cron").asString("");
            String tz = node.path("timezone").asString("");
            if (cron.isBlank()) {
                return new Schedule("0 0 6 * * ?", "Asia/Shanghai");
            }
            if (tz.isBlank()) {
                tz = "Asia/Shanghai";
            }
            // 提前校验时区：Quartz 拿到非法时区会在调度时抛，而那时
            // 错误信息指向 TimeZone 内部，看不出是哪条检查
            ZoneId.of(tz);
            return new Schedule(toQuartzCron(cron), tz);
        } catch (RuntimeException e) {
            log.warn("执行计划无法解析，按默认每天 06:00 处理：{}", e.getMessage());
            return new Schedule("0 0 6 * * ?", "Asia/Shanghai");
        }
    }

    record Schedule(String cron, String zone) {
    }

    /** 星期名字，下标与 {@code DayOfWeek.getValue() % 7} 对齐（周日=0）。 */
    private static final List<String> DOW_NAMES =
            List.of("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT");

    /**
     * 把「周」段的数字写法翻成英文缩写。
     *
     * <h2>为什么必须翻</h2>
     *
     * <p>两个 cron 方言对星期的编号**完全不同**：
     *
     * <pre>
     *   值   Spring        Quartz
     *   0    周日           不接受（要求 1–7）
     *   1    周一           周日
     *   7    周日           周六
     * </pre>
     *
     * <p>而本项目的分工是「保存时用 Spring 校验、执行时用 Quartz」——
     * 于是 {@code 0 0 6 ? * 1} 会**保存成功、却跑在周日而不是周一**。
     * 这正是本项目最忌讳的失败形态：界面一切正常，结果是错的。
     *
     * <h2>为什么用「展开成集合」而不是「把数字加一」</h2>
     *
     * <p>因为还支持步长与范围。{@code 1/2} 按 Spring 是
     * 周一、周三、周五、周日；直接映射成 {@code MON/2} 交给 Quartz，
     * 会从 Quartz 的周一（数字 2）开始每 2 天，得到周一、周三、周五——
     * **周日被吞掉了**。所以这里借用 Spring 自己的解析器把该段
     * 实际匹配的星期枚举出来，再写成名字列表，语义逐字保留。
     *
     * <h2>含 {@code L} / {@code #} / {@code W} 时不翻</h2>
     *
     * <p>这些修饰词依赖底层编号（Spring 的 {@code 6L} 是最后一个周六，
     * Quartz 的 {@code 6L} 是最后一个周五），枚举展开会把"最后一个"
     * 这个语义丢掉，反而更糟。这类写法交给保存时的校验去拦。
     *
     * @return 没有数字、或含 {@code L/#/W}、或解析失败时原样返回
     */
    static String normalizeDow(String dow) {
        // 没有数字：已经是名字或 * / ?，无需处理
        if (dow == null || !dow.matches(".*\\d.*")) {
            return dow;
        }
        // 含 L / # / W：语义依赖编号，翻了会丢信息，原样交给校验拦
        String upper = dow.toUpperCase(Locale.ROOT);
        if (upper.contains("L") || upper.contains("#") || upper.contains("W")) {
            return dow;
        }
        try {
            // 用 Spring 自己的解析器枚举一周里实际命中的星期。
            // 日和月填 ? 与 *，让「周」段是唯一决定因素
            var expr = CronExpression.parse("0 0 0 ? * " + dow);
            var t = java.time.ZonedDateTime.of(
                    2024, 1, 6, 23, 59, 59, 0, java.time.ZoneOffset.UTC);
            var days = new java.util.LinkedHashSet<String>();
            // 连取 7 次必然覆盖该段匹配的全部星期（每天最多命中一个）
            for (int i = 0; i < 7; i++) {
                t = expr.next(t);
                if (t == null) {
                    break;
                }
                days.add(DOW_NAMES.get(t.getDayOfWeek().getValue() % 7));
                t = t.plusSeconds(1);
            }
            return days.isEmpty() ? dow : String.join(",", days);
        } catch (RuntimeException e) {
            // 解析不了就原样返回，让保存时的校验去报错——
            // 这里静默改成别的东西比报错更危险
            return dow;
        }
    }

    /**
     * 把 Spring 风格的 cron 转成 Quartz 能接受的写法。
     *
     * <h2>为什么要转</h2>
     *
     * <p>两套 cron 在这个位置**不兼容**：Spring 的 {@code CronExpression}
     * 接受 {@code 0 0 6 * * *}（日与周同时为 {@code *}），而 Quartz
     * 直接抛 {@code CronExpression '0 0 6 * * *' is invalid}——
     * 它要求日、周两段**不能同时为 {@code *}**，必须有一个是 {@code ?}。
     *
     * <p>而前端生成的是 Spring 风格（{@code ScheduleEditor} 用
     * {@code 0 mm hh * * *}）。不转换的话，**每一条检查都注册不进 Quartz**，
     * 而保存检查是成功的——症状是"配了但不跑"。
     *
     * <p>实测踩到：老数据本来就是 {@code 0 30 6 * * ?}（Quartz 风格），
     * 而这次统一成 {@code * * *} 之后反而全都不合法了。
     *
     * <h2>转换规则</h2>
     *
     * <p>只在「日 = {@code *} 且周 = {@code *}」时把周改成 {@code ?}。
     * 语义完全等价（Quartz 里 {@code ?} 就是"不指定"），其它情形原样返回——
     * 日或周有一个是具体值时，两套写法本来就一致。
     */
    static String toQuartzCron(String springCron) {
        String[] p = springCron.trim().split("\\s+");
        if (p.length != 6) {
            return springCron;   // 段数不对时交给 Quartz 自己报错
        }

        // **Quartz 的硬性约束：日与周不能同时被指定。**
        //
        // 它的两条报错都源于同一个限制，只是措辞不同：
        //   "Support for specifying both a day-of-week AND a day-of-month
        //    parameter is not implemented"
        //
        // 而 Spring 的 CronExpression 允许两者同时为 *，只在"两个都非 *"
        // 时才模糊。所以规则是：
        //
        //   · 周是 *        → 周改 ?   （按日执行，最常见）
        //   · 日是 * 且周非 * → 日改 ?   （按周执行）
        //   · 两个都非 *     → 保留日，周改 ?（按日执行；这种写法本身有歧义）
        String dom = p[3];
        String dow = p[5];

        // **先把数字星期翻成英文缩写。** 见 normalizeDow 的说明：
        // 两套 cron 的数字星期差一天，而「校验用 Spring、执行用 Quartz」，
        // 不翻的话 `? * 1` 会保存成功、却在错的那天跑
        p[5] = normalizeDow(dow);
        dow = p[5];

        // 已经是 Quartz 写法（有一个是 ?）：原样返回。
        // 不判这一条的话 `0 30 6 * * ?` 会走进下面的"日改 ?"分支，
        // 变成 `0 30 6 ? * ?`——两个都是 ?，Quartz 同样拒绝
        if ("?".equals(dom) || "?".equals(dow)) {
            // 仍要返回改写后的 p（周段的数字已经翻成名字）。
            // 直接返回 springCron 会让 `0 0 6 ? * 1` 躲过转换
            return String.join(" ", p);
        }

        boolean domWild = "*".equals(dom);
        boolean dowWild = "*".equals(dow);

        // **Quartz 的硬性约束：日与周不能同时被指定。**
        //   两个都 *        → 周改 ?（按日执行，最常见）
        //   日 * 且周有值    → 日改 ?（按周执行）
        //   日有值 且周 *    → 周改 ?（按月/日执行）
        //   两个都有值      → 周改 ?（按日执行；这种写法本身有歧义，
        //                     而用户配具体日期时通常更在意"几号"）
        if (dowWild) {
            p[5] = "?";
        } else if (domWild) {
            p[3] = "?";
        } else {
            p[5] = "?";
        }
        return String.join(" ", p);
    }
}
