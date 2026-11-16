package com.liusongboyy.guarddata.iam.permission;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 功能权限目录：**唯一的一份定义**。
 *
 * <h2>它同时是三样东西</h2>
 *
 * <ol>
 *   <li>角色权限配置界面的数据源</li>
 *   <li>保存时的校验基准——未知权限码直接拒绝，库里不会积累永远不会生效的脏码</li>
 *   <li>{@code @PreAuthorize("@perm.has(...)")} 里那些字符串的出处</li>
 * </ol>
 *
 * <h2>粒度：模块 → 页面 → 动作</h2>
 *
 * <p>模块节点只是分组，**不可勾选**；它的码不会出现在任何 {@code @PreAuthorize} 里。
 *
 * <p>「创建」与「编辑」合成一个码，「删除」单独留下——前者几乎总是一起授予，
 * 拆开只会让配置界面从 3 行变成 9 行；后者不可逆。
 *
 * <h2>码前缀用 guard.*，与 chatdata 的 ask.* 无命名约束</h2>
 *
 * <p>ADR-0004 决定自建 IAM 之后，两边的功能权限码本来就是两套。
 * 刻意不统一命名——统一会诱使有人去做"两边权限对照表"，
 * 而那张表正是耦合的开始。
 */
public final class PermissionCatalog {

    // ── IAM 账号中心 ──
    public static final String IAM_USERS = "iam.users";
    public static final String IAM_USERS_WRITE = "iam.users.write";
    public static final String IAM_USERS_ROLES = "iam.users.roles";
    public static final String IAM_USERS_RESET_PASSWORD = "iam.users.resetPassword";
    public static final String IAM_ORGS = "iam.orgs";
    public static final String IAM_ORGS_WRITE = "iam.orgs.write";
    public static final String IAM_ROLES = "iam.roles";
    public static final String IAM_ROLES_WRITE = "iam.roles.write";
    public static final String IAM_ROLES_PERMISSIONS = "iam.roles.permissions";

    // ── 数据质量管理台 ──
    /** 数据源列表（只读，不含密钥）。 */
    public static final String GUARD_ADMIN_DATASOURCES = "guard.admin.datasources";
    public static final String GUARD_ADMIN_DATASOURCES_WRITE = "guard.admin.datasources.write";
    /** 删除数据源不可逆，单独一个码。 */
    public static final String GUARD_ADMIN_DATASOURCES_DELETE = "guard.admin.datasources.delete";
    /**
     * 测试连接。**单独一个码**：它会真的去连一个受控库，
     * 等于一次受限的探测能力（能探内网端口是否可达）。
     */
    public static final String GUARD_ADMIN_DATASOURCES_TEST = "guard.admin.datasources.test";

    /** 接入的表。 */
    public static final String GUARD_ADMIN_TABLES = "guard.admin.tables";
    public static final String GUARD_ADMIN_TABLES_WRITE = "guard.admin.tables.write";
    public static final String GUARD_ADMIN_TABLES_DELETE = "guard.admin.tables.delete";
    /** 跑画像。代价是真实扫表，故单列。 */
    public static final String GUARD_ADMIN_TABLES_PROFILE = "guard.admin.tables.profile";

    /** 检查配置。 */
    public static final String GUARD_ADMIN_CHECKS = "guard.admin.checks";
    public static final String GUARD_ADMIN_CHECKS_WRITE = "guard.admin.checks.write";
    public static final String GUARD_ADMIN_CHECKS_DELETE = "guard.admin.checks.delete";
    /** 试跑：会真发一次查询，故单列。 */
    public static final String GUARD_ADMIN_CHECKS_TRYRUN = "guard.admin.checks.tryrun";

    /** 异常与事件。 */
    public static final String GUARD_ALERT_VIEW = "guard.alert.view";
    /** 确认 / 标记已修复。 */
    public static final String GUARD_ALERT_HANDLE = "guard.alert.handle";
    /** 忽略与静默——它们会让一类告警从此不再出现，故单列。 */
    public static final String GUARD_ALERT_SILENCE = "guard.alert.silence";
    /** 提交「这是误报」。 */
    public static final String GUARD_ALERT_FEEDBACK = "guard.alert.feedback";

    /**
     * 内置超管角色码。
     *
     * <p>持有它的用户**自动拥有全部权限**：不落 {@code iam_role_permission}、
     * 界面只读、不可停用。这样改错任何别的角色，都还有一条路进来。
     *
     * <p>与 chatdata 用同一个码（{@code super_admin}）而不是各自的：
     * 它是"这个系统里的兜底账号"这个概念，不同系统里含义相同。
     * 但它**不是**共享的角色——两个库里各有一行，互不影响。
     */
    public static final String BUILTIN_SUPER_ROLE = "super_admin";

    /** 内置超管的显示名。 */
    public static final String BUILTIN_SUPER_ROLE_NAME = "超级管理员";

    /** 节点类型。模块节点只用于分组，不可勾选。 */
    public enum Kind {
        MODULE,
        PAGE,
        ACTION
    }

    /**
     * @param code      权限码；模块节点也有码但不可选
     * @param label     显示名
     * @param kind      节点类型
     * @param sensitive 是否是"等于部分超管能力"的码。配置界面要单独提示
     * @param children  子节点
     */
    public record Node(String code, String label, Kind kind, boolean sensitive,
                       List<Node> children) {
        public Node {
            children = children == null ? List.of() : List.copyOf(children);
        }

        static Node module(String code, String label, Node... children) {
            return new Node(code, label, Kind.MODULE, false, List.of(children));
        }

        static Node page(String code, String label, Node... children) {
            return new Node(code, label, Kind.PAGE, false, List.of(children));
        }

        static Node action(String code, String label) {
            return new Node(code, label, Kind.ACTION, false, List.of());
        }

        static Node sensitiveAction(String code, String label) {
            return new Node(code, label, Kind.ACTION, true, List.of());
        }
    }

    /**
     * 目录树。顺序即界面顺序。
     *
     * <p>{@code sensitive} 的判据是"漏授/误授会造成实质损害"：
     * 重置密码能接管账号、配角色权限等于给自己发权限、改数据源能改连接受控库、
     * 试跑与画像会真的对业务库发查询、忽略与静默会让一类告警从此消失。
     */
    public static final List<Node> TREE = List.of(
            Node.module("iam", "IAM 账号中心",
                    Node.page(IAM_USERS, "用户管理",
                            Node.action(IAM_USERS_WRITE, "新增 / 编辑用户"),
                            Node.sensitiveAction(IAM_USERS_ROLES, "分配角色"),
                            Node.sensitiveAction(IAM_USERS_RESET_PASSWORD, "重置密码")),
                    Node.page(IAM_ORGS, "组织管理",
                            Node.action(IAM_ORGS_WRITE, "新增 / 编辑组织")),
                    Node.page(IAM_ROLES, "角色管理",
                            Node.action(IAM_ROLES_WRITE, "新增 / 编辑角色"),
                            Node.sensitiveAction(IAM_ROLES_PERMISSIONS, "配置功能权限"))),

            Node.module("guard.admin", "数据质量管理台",
                    Node.page(GUARD_ADMIN_DATASOURCES, "数据源",
                            Node.action(GUARD_ADMIN_DATASOURCES_WRITE, "新增 / 编辑数据源"),
                            Node.action(GUARD_ADMIN_DATASOURCES_DELETE, "删除数据源"),
                            Node.sensitiveAction(GUARD_ADMIN_DATASOURCES_TEST, "测试连接")),
                    Node.page(GUARD_ADMIN_TABLES, "接入的表",
                            Node.action(GUARD_ADMIN_TABLES_WRITE, "接入 / 编辑表"),
                            Node.action(GUARD_ADMIN_TABLES_DELETE, "移除接入"),
                            Node.sensitiveAction(GUARD_ADMIN_TABLES_PROFILE, "跑画像（会扫表）")),
                    Node.page(GUARD_ADMIN_CHECKS, "检查",
                            Node.action(GUARD_ADMIN_CHECKS_WRITE, "新增 / 编辑检查"),
                            Node.action(GUARD_ADMIN_CHECKS_DELETE, "删除检查"),
                            Node.sensitiveAction(GUARD_ADMIN_CHECKS_TRYRUN, "试跑（会真发查询）"))),

            Node.module("guard.alert", "异常与事件",
                    Node.action(GUARD_ALERT_VIEW, "查看异常与事件"),
                    Node.action(GUARD_ALERT_HANDLE, "确认 / 标记已修复"),
                    Node.sensitiveAction(GUARD_ALERT_SILENCE, "忽略 / 静默"),
                    Node.action(GUARD_ALERT_FEEDBACK, "提交「这是误报」"))
    );

    private PermissionCatalog() {
    }

    /** 全部可勾选的码（不含模块节点）。 */
    public static Set<String> allCodes() {
        Set<String> out = new LinkedHashSet<>();
        collect(TREE, out);
        return Set.copyOf(out);
    }

    /** 所有管理台的页面码。用于"有任一管理页权限即可进入管理台"。 */
    public static List<String> adminPageCodes() {
        List<String> out = new ArrayList<>();
        for (Node module : TREE) {
            if (!"guard.alert".equals(module.code())) {
                for (Node page : module.children()) {
                    out.add(page.code());
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * 「数据管理员」角色的预置权限：管理面的一切 + 查看异常，但不含忽略/静默。
     *
     * <p>忽略与静默是**会让一类告警从此不再出现**的动作，不该作为默认授予——
     * 它应该是一次显式决定。这与"删除单独一个码"同一个判断。
     */
    public static Set<String> dataStewardPreset() {
        Set<String> out = new LinkedHashSet<>();
        for (String code : allCodes()) {
            if (!GUARD_ALERT_SILENCE.equals(code)) {
                out.add(code);
            }
        }
        return Set.copyOf(out);
    }

    public static boolean contains(String code) {
        return allCodes().contains(code);
    }

    /**
     * 把角色展开成权限集合。
     *
     * <p>持有 {@link #BUILTIN_SUPER_ROLE} 就是全部权限——**不看库**。
     * 这是防锁死的那道保险：它的存在意义就是"即使权限表被改坏了也能进来"。
     */
    public static Set<String> expand(Set<String> roleCodes, Set<String> configured) {
        if (roleCodes != null && roleCodes.contains(BUILTIN_SUPER_ROLE)) {
            return allCodes();
        }
        return configured == null ? Set.of() : Set.copyOf(configured);
    }

    /**
     * 补全父级：勾了子项页面就必须能看到。
     *
     * <p>不补的话会出现"能点新增但看不到那个页面"的自相矛盾状态。
     */
    public static Set<String> withParents(Set<String> codes) {
        Set<String> out = new LinkedHashSet<>(codes == null ? Set.of() : codes);
        for (String code : new LinkedHashSet<>(out)) {
            String parent = parentOf(code);
            if (parent != null) {
                out.add(parent);
            }
        }
        return out;
    }

    /** @return 该码所属的页面码；本身是页面码或未知时返回 {@code null} */
    public static String parentOf(String code) {
        for (Node module : TREE) {
            for (Node page : module.children()) {
                for (Node action : page.children()) {
                    if (action.code().equals(code)) {
                        return page.code();
                    }
                }
            }
        }
        return null;
    }

    private static void collect(List<Node> nodes, Set<String> out) {
        for (Node node : nodes) {
            if (node.kind() != Kind.MODULE) {
                out.add(node.code());
            }
            collect(node.children(), out);
        }
    }
}
