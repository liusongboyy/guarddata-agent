package com.liusongboyy.guarddata.service.permission;

import com.liusongboyy.iam.client.IamPermissionReporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动时把本平台的权限清单与导航上报给 IAM。
 *
 * <h2>失败绝不拦启动</h2>
 *
 * <p>上报是"让管理台知道有哪些权限"，**不是运行时的依赖**：权限判定读的是
 * 令牌内省回来的 {@code PERM_*}，而那份判定依据是 IAM 库里的数据——
 * 上一次上报（或管理员手工灌的种子）早就有了。这次上报失败不影响任何已有权限。
 *
 * <p>拦启动的后果很具体：一次 IAM 抖动 → 所有实例起不来 → 用户全挂，
 * 而真实原因只是"权限清单没同步"，那个问题下次重启就自愈。
 *
 * <h2>为什么不异步</h2>
 *
 * <p>{@code ApplicationRunner} 是同步的，上报要几百毫秒。但那是在启动路径上，
 * 一次 HTTP 往返换来"启动日志里能看到上报结果"，值得。改成异步的话，
 * "上报失败"会变成启动完成后才出现的日志，与其它启动日志的时序对不上，
 * 排查时容易误判。
 *
 * <h2>超时在客户端里</h2>
 *
 * <p>{@link IamPermissionReporter} 显式设了 2s 连接 / 5s 读取。没有超时的话，
 * 一个不响应的 IAM 会让启动线程永久阻塞——表现是 {@code Started} 打出来了，
 * 但 {@code /actuator/health} 永远 {@code OUT_OF_SERVICE}。
 */
@Component
public class PermissionReporter implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PermissionReporter.class);

    /**
     * 上报用的客户端。
     *
     * <p>用 {@code ObjectProvider}：密钥没配时 bean 就不存在（见 IamClientConfig），
     * 而"没配"不该让应用起不来——本地只跑服务、不连 IAM 是正常场景。
     */
    private final ObjectProvider<IamPermissionReporter> reporter;

    /** 应用版本。读不到就写 unknown，只用于排障。 */
    private final String appVersion;

    public PermissionReporter(ObjectProvider<IamPermissionReporter> reporter,
                              @Value("${guarddata.version:unknown}") String appVersion) {
        this.reporter = reporter;
        this.appVersion = appVersion;
    }

    @Override
    public void run(ApplicationArguments args) {
        IamPermissionReporter client = reporter.getIfAvailable();
        if (client == null) {
            log.info("未配置权限上报客户端（缺 IAM_RESOURCE_SECRET），跳过权限上报");
            return;
        }

        List<IamPermissionReporter.Item> items = GuardPermissionCatalog.ALL.stream()
                .map(i -> new IamPermissionReporter.Item(
                        i.code(), i.label(), i.kind().name(), i.parent(), i.sensitive()))
                .toList();

        List<IamPermissionReporter.NavEntry> nav = GuardPermissionCatalog.NAV.stream()
                .map(n -> new IamPermissionReporter.NavEntry(
                        n.label(), n.path(), n.permission(), n.anyPermission()))
                .toList();

        try {
            IamPermissionReporter.Result r = client.report(appVersion, items, nav);
            if (r.pendingAdded() > 0) {
                // 有待审核的新码：**说清楚要去哪处理**，而不是只报个数字
                log.warn("权限上报完成：{} 个新权限码待审核，请在 IAM 管理台的「权限审核」页确认",
                        r.pendingAdded());
            } else {
                log.info("权限上报完成：{} 个权限码、{} 个导航项，{} 处变更",
                        items.size(), nav.size(), r.updated());
            }
        } catch (RuntimeException e) {
            // **不抛。** 见类注释：上报失败不影响已有权限，拦启动的代价远大于收益
            log.warn("权限上报失败（不影响启动与已有权限）：{}", e.getMessage());
        }
    }
}
