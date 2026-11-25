package com.liusongboyy.guarddata.service.permission;

import java.util.List;

/**
 * 数据质量平台的权限清单：**权限码的事实来源**。
 *
 * <h2>它为什么在服务这边，而不是 IAM</h2>
 *
 * <p>权限码是代码的一部分——{@code @PreAuthorize("@perm.has('guard.admin.checks')")}
 * 写在控制器上，那个字符串就是事实。由 IAM 维护必然漂移：IAM 里少打一个 s，
 * 权限永远不生效，而症状是"按钮点了 403"，没人会想到去查 IAM 里的拼写。
 *
 * <p>所以本清单在启动时上报给 IAM（见 {@link PermissionReporter}），
 * 新码进「待审核」，管理员确认后生效。<b>改权限清单只改这个文件，
 * IAM 不用发版。</b>
 *
 * <h2>与自建 IAM 时期的关系</h2>
 *
 * <p>这份清单原先是 {@code guarddata-identity-service} 里
 * {@code PermissionCatalog.TREE} 的一部分（那份还含 IAM 自己的
 * {@code iam.*} 权限）。换用 iam-platform 之后，{@code iam.*} 由 IAM 自己管理，
 * 本平台只上报 {@code guard.*}——两条线各自是事实来源，互不推理。
 *
 * <h2>与前端的关系</h2>
 *
 * <p>前端 {@code guarddata-web/src/permissions.ts} 里有同样的码。两份都要改，
 * 但那是<b>编译期</b>的重复，不是运行时耦合：改错了前端的表现是"按钮不出现"，
 * 而权限静默失效是另一回事。由 {@link GuardPermissionCatalogTest} 扫描两侧兜住。
 */
public final class GuardPermissionCatalog {

    // ── 模块节点（不可勾选，只做分组）──
    public static final String ADMIN = "guard.admin";
    public static final String ALERT = "guard.alert";

    // ── 数据质量管理台 ──
    /** 数据源列表（只读，不含密钥）。 */
    public static final String ADMIN_DATASOURCES = "guard.admin.datasources";
    public static final String ADMIN_DATASOURCES_WRITE = "guard.admin.datasources.write";
    /** 删除数据源不可逆，单独一个码。 */
    public static final String ADMIN_DATASOURCES_DELETE = "guard.admin.datasources.delete";
    /**
     * 测试连接。**单独一个码**：它会真的去连一个受控库，
     * 等于一次受限的探测能力（能探内网端口是否可达）。
     */
    public static final String ADMIN_DATASOURCES_TEST = "guard.admin.datasources.test";

    /** 接入的表。 */
    public static final String ADMIN_TABLES = "guard.admin.tables";
    public static final String ADMIN_TABLES_WRITE = "guard.admin.tables.write";
    public static final String ADMIN_TABLES_DELETE = "guard.admin.tables.delete";
    /** 跑画像。代价是真实扫表，故单列。 */
    public static final String ADMIN_TABLES_PROFILE = "guard.admin.tables.profile";

    /** 检查配置。 */
    public static final String ADMIN_CHECKS = "guard.admin.checks";
    public static final String ADMIN_CHECKS_WRITE = "guard.admin.checks.write";
    public static final String ADMIN_CHECKS_DELETE = "guard.admin.checks.delete";
    /** 试跑：会真发一次查询，故单列。 */
    public static final String ADMIN_CHECKS_TRYRUN = "guard.admin.checks.tryrun";

    // ── 异常与事件 ──
    public static final String ALERT_VIEW = "guard.alert.view";
    /** 确认 / 标记已修复。 */
    public static final String ALERT_HANDLE = "guard.alert.handle";
    /** 忽略与静默——它们会让一类告警从此不再出现，故单列。 */
    public static final String ALERT_SILENCE = "guard.alert.silence";
    /** 提交「这是误报」。 */
    public static final String ALERT_FEEDBACK = "guard.alert.feedback";

    /** 节点类型。与 IAM 的 {@code PermissionKind} 一一对应。 */
    public enum Kind {
        MODULE,
        PAGE,
        ACTION
    }

    /**
     * 上报给 IAM 的一项。
     *
     * <p>{@code parent} 显式给，不从 code 推导：现在的命名恰好规整（去掉最后一段
     * 就是父），但某天出现一个不规整的码时，推导会让权限树显示错乱——
     * 而错乱不报错。
     *
     * @param sensitive 是否是"等于部分超管能力"的码。配置界面要单独提示
     */
    public record Item(String code, String label, Kind kind, String parent, boolean sensitive) {
    }

    private GuardPermissionCatalog() {
    }

    /**
     * 完整清单。顺序即权限树在界面里的顺序。
     *
     * <p>{@code sensitive} 的判据是"漏授/误授会造成实质损害"：
     * 改数据源能改连接受控库、试跑与画像会真的对业务库发查询、
     * 忽略与静默会让一类告警从此消失。
     */
    public static final List<Item> ALL = List.of(
            // 管理台
            new Item(ADMIN, "数据质量管理台", Kind.MODULE, null, false),

            new Item(ADMIN_DATASOURCES, "数据源", Kind.PAGE, ADMIN, false),
            new Item(ADMIN_DATASOURCES_WRITE, "新增 / 编辑数据源", Kind.ACTION,
                    ADMIN_DATASOURCES, false),
            new Item(ADMIN_DATASOURCES_DELETE, "删除数据源", Kind.ACTION,
                    ADMIN_DATASOURCES, false),
            new Item(ADMIN_DATASOURCES_TEST, "测试连接", Kind.ACTION,
                    ADMIN_DATASOURCES, true),

            new Item(ADMIN_TABLES, "接入的表", Kind.PAGE, ADMIN, false),
            new Item(ADMIN_TABLES_WRITE, "接入 / 编辑表", Kind.ACTION, ADMIN_TABLES, false),
            new Item(ADMIN_TABLES_DELETE, "移除接入", Kind.ACTION, ADMIN_TABLES, false),
            new Item(ADMIN_TABLES_PROFILE, "跑画像（会扫表）", Kind.ACTION, ADMIN_TABLES, true),

            new Item(ADMIN_CHECKS, "检查", Kind.PAGE, ADMIN, false),
            new Item(ADMIN_CHECKS_WRITE, "新增 / 编辑检查", Kind.ACTION, ADMIN_CHECKS, false),
            new Item(ADMIN_CHECKS_DELETE, "删除检查", Kind.ACTION, ADMIN_CHECKS, false),
            new Item(ADMIN_CHECKS_TRYRUN, "试跑（会真发查询）", Kind.ACTION, ADMIN_CHECKS, true),

            // 异常与事件
            new Item(ALERT, "异常与事件", Kind.MODULE, null, false),
            new Item(ALERT_VIEW, "查看异常与事件", Kind.ACTION, ALERT, false),
            new Item(ALERT_HANDLE, "确认 / 标记已修复", Kind.ACTION, ALERT, false),
            new Item(ALERT_SILENCE, "忽略 / 静默", Kind.ACTION, ALERT, true),
            new Item(ALERT_FEEDBACK, "提交「这是误报」", Kind.ACTION, ALERT, false)
    );

    /**
     * 管理页导航。与权限一起上报——两者是同一份代码的产物
     * （{@code router.ts} 里一页管理页同时声明了 path 与 permission）。
     *
     * <p>分成两个接口就要发两次请求、处理两个失败态，而且第二份迟早会漏报。
     *
     * @param path 浏览器里真实会访问的完整路径（含 {@code /app} 前缀）。
     *             不是前端内部的路由名——IAM 渲染成 {@code <a href>}，
     *             它不知道也不该知道本平台怎么部署
     */
    public static final List<NavEntry> NAV = List.of(
            new NavEntry("数据源", "/app/datasources", ADMIN_DATASOURCES, null),
            new NavEntry("检查", "/app/checks", ADMIN_CHECKS, null),
            // 接入向导是"检查"的入口页，权限却是「接入的表」——
            // 只给 checks 的人点进去会被 403，所以两个码任一即可
            new NavEntry("接入表", "/app/onboard", null,
                    List.of(ADMIN_TABLES, ADMIN_CHECKS)),
            new NavEntry("事件", "/app/incidents", ALERT_VIEW, null)
    );

    /**
     * 一个导航项。
     *
     * @param permission    单个码。与 {@code anyPermission} 二选一
     * @param anyPermission 任一即可
     */
    public record NavEntry(String label, String path, String permission,
                           List<String> anyPermission) {
        public NavEntry {
            anyPermission = anyPermission == null ? List.of() : List.copyOf(anyPermission);
        }
    }

    /** 全部可勾选的码（不含模块节点）。 */
    public static java.util.Set<String> selectableCodes() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (Item i : ALL) {
            if (i.kind() != Kind.MODULE) {
                out.add(i.code());
            }
        }
        return java.util.Set.copyOf(out);
    }

    /** 所有管理台页面码。「有任一管理页权限就能进管理台」的判据。 */
    public static List<String> adminPageCodes() {
        return List.of(ADMIN_DATASOURCES, ADMIN_TABLES, ADMIN_CHECKS);
    }
}
