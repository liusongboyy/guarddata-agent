package com.liusongboyy.guarddata.service.permission;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 权限清单的自洽性。
 *
 * <h2>它挡的是三类"看起来正常"的错误</h2>
 *
 * <ol>
 *   <li><b>代码里用了但清单里没有</b>：IAM 里没这个码 → 角色配不了 →
 *       那个接口<b>谁也调不通</b>。而症状只是 403，看不出是权限码缺失</li>
 *   <li><b>清单里有但代码里没用</b>：配置界面多一个勾了没反应的选项。
 *       它不报错，只会让管理员反复试</li>
 *   <li><b>前端与服务两份清单不一致</b>：导航里看得见、点进去被弹回</li>
 * </ol>
 *
 * <h2>为什么扫源码而不是维护一份"用到的码"常量</h2>
 *
 * <p>常量列表本身也会漂移，而且漂移时没有任何信号。扫 {@code @PreAuthorize}
 * 与前端 {@code permissions.ts} 是**从事实反推**——加了一个注解但忘了登记，
 * 这里就会红。
 */
class GuardPermissionCatalogTest {

    /** {@code @PreAuthorize("@perm.has('guard.…')")} 里的码。 */
    private static final Pattern PRE_AUTHORIZE =
            Pattern.compile("@perm\\.has\\('(guard\\.[A-Za-z0-9_.]+)'\\)");

    /** 前端 {@code P.XXX: 'guard.…'} 里的码。 */
    private static final Pattern TS_CODE =
            Pattern.compile("'(guard\\.[A-Za-z0-9_.]+)'");

    @Test
    @DisplayName("★ 权限码唯一")
    void codesAreUnique() {
        Set<String> seen = new LinkedHashSet<>();
        for (var item : GuardPermissionCatalog.ALL) {
            assertThat(seen.add(item.code()))
                    .as("重复的权限码：%s", item.code())
                    .isTrue();
        }
    }

    @Test
    @DisplayName("★ 都以 guard. 开头（IAM 会按 appCode 前缀校验，不合规直接拒收整批）")
    void allPrefixedWithGuard() {
        for (var item : GuardPermissionCatalog.ALL) {
            assertThat(item.code())
                    .as("IAM 会拒收非 guard. 前缀的码——而那是整批拒收")
                    .startsWith("guard.");
        }
    }

    @Test
    @DisplayName("★ parent 都在清单里（否则 IAM 拒收整批）")
    void parentsExist() {
        Set<String> codes = new LinkedHashSet<>();
        GuardPermissionCatalog.ALL.forEach(i -> codes.add(i.code()));

        for (var item : GuardPermissionCatalog.ALL) {
            if (item.parent() != null && !item.parent().isBlank()) {
                assertThat(codes)
                        .as("%s 的 parent「%s」不在清单里", item.code(), item.parent())
                        .contains(item.parent());
            }
        }
    }

    @Test
    @DisplayName("★ 模块节点都有子项（没有子项的模块是配置界面里的一行死行）")
    void modulesHaveChildren() {
        for (var module : GuardPermissionCatalog.ALL) {
            if (module.kind() != GuardPermissionCatalog.Kind.MODULE) {
                continue;
            }
            assertThat(childrenOf(module.code()))
                    .as("模块「%s」没有任何子项", module.code())
                    .isNotEmpty();
        }
    }

    @Test
    @DisplayName("★ 服务里 @PreAuthorize 用到的码全部在清单里")
    void preAuthorizeCodesAreDeclared() throws IOException {
        Set<String> used = scan(sourceRoot(Path.of("src", "main", "java")), PRE_AUTHORIZE);
        assertThat(used)
                .as("@PreAuthorize 用到的码没登记 → IAM 里没有 → 那个接口谁也调不通")
                .isNotEmpty()
                .isSubsetOf(declared());

        for (String code : used) {
            assertThat(kindOf(code))
                    .as("%s 被当成接口的准入判据，但它必须是可勾选的（MODULE 不该出现）",
                            code)
                    .isNotEqualTo(GuardPermissionCatalog.Kind.MODULE);
        }
    }

    @Test
    @DisplayName("★ 前端 permissions.ts 的码与服务端清单完全一致")
    void frontendCodesMatch() throws IOException {
        Path ts = Path.of("..", "guarddata-web", "src", "permissions.ts");
        assertThat(ts)
                .as("找不到前端权限常量——路径变了就要同步改这个断言，"
                        + "否则它会静默通过（一个空集合是任何集合的子集）")
                .exists();

        Set<String> frontend = scan(ts, TS_CODE);
        // 前端不需要 MODULE 节点：模块只做权限树分组，前端从不拿它判按钮
        Set<String> backend = GuardPermissionCatalog.selectableCodes();

        Set<String> onlyFrontend = new LinkedHashSet<>(frontend);
        onlyFrontend.removeAll(backend);
        assertThat(onlyFrontend)
                .as("前端有、后端没有 → 那个按钮永远不出现，也不报错")
                .isEmpty();
        assertThat(frontend)
                .as("前端权限常量一个都没扫到 → 正则或路径失效，这个测试会永远绿")
                .isNotEmpty();
        assertThat(backend)
                .as("后端有、前端没有 → 配置界面多一个勾了没反应的选项")
                .isSubsetOf(frontend);
    }

    @Test
    @DisplayName("★ 导航项引用的码都在清单里（否则那一项永远不会显示）")
    void navCodesAreDeclared() {
        Set<String> declared = declared();
        for (var entry : GuardPermissionCatalog.NAV) {
            List<String> codes = entry.anyPermission() != null && !entry.anyPermission().isEmpty()
                    ? entry.anyPermission()
                    : (entry.permission() == null ? List.of() : List.of(entry.permission()));

            assertThat(codes)
                    .as("导航项「%s」必须给 permission 或 anyPermission", entry.label())
                    .isNotEmpty();
            assertThat(declared)
                    .as("导航项「%s」引用了未声明的码", entry.label())
                    .containsAll(codes);
        }
    }

    @Test
    @DisplayName("★ 导航路径都带 /app 前缀（IAM 渲染成 <a href>，没有 base 可加）")
    void navPathsAreAbsolute() {
        for (var entry : GuardPermissionCatalog.NAV) {
            assertThat(entry.path())
                    .as("导航「%s」的路径必须以 /app/ 开头——IAM 拼不出本应用的 base",
                            entry.label())
                    .startsWith("/app/");
        }
    }

    @Test
    @DisplayName("★ adminPageCodes 与清单里 KIND=PAGE 的项一致")
    void adminPageCodesMatchPages() {
        Set<String> pages = new LinkedHashSet<>();
        for (var item : GuardPermissionCatalog.ALL) {
            if (item.kind() == GuardPermissionCatalog.Kind.PAGE) {
                pages.add(item.code());
            }
        }
        assertThat(GuardPermissionCatalog.adminPageCodes())
                .as("「能不能进管理台」的判据必须覆盖全部页面，否则某个页面的人进不来")
                .containsExactlyInAnyOrderElementsOf(pages);
    }

    // ── 辅助 ──

    private static Set<String> declared() {
        Set<String> out = new LinkedHashSet<>();
        GuardPermissionCatalog.ALL.forEach(i -> out.add(i.code()));
        return out;
    }

    private static List<String> childrenOf(String code) {
        return GuardPermissionCatalog.ALL.stream()
                .filter(i -> code.equals(i.parent()))
                .map(GuardPermissionCatalog.Item::code)
                .toList();
    }

    private static GuardPermissionCatalog.Kind kindOf(String code) {
        return GuardPermissionCatalog.ALL.stream()
                .filter(i -> i.code().equals(code))
                .map(GuardPermissionCatalog.Item::kind)
                .findFirst()
                .orElseThrow(() -> new AssertionError("清单里没有这个码：" + code));
    }

    /** 服务模块的工作目录是模块根；仓库根时 src 在 guarddata-service 下。 */
    private static Path sourceRoot(Path relative) {
        return Files.isDirectory(relative) ? relative : Path.of("guarddata-service").resolve(relative);
    }

    private static Set<String> scan(Path root, Pattern pattern) throws IOException {
        Set<String> out = new LinkedHashSet<>();
        try (Stream<Path> files = root.toString().endsWith(".ts")
                ? Stream.of(root)
                : Files.walk(root)) {
            for (Path p : files.filter(Files::isRegularFile).toList()) {
                Matcher m = pattern.matcher(Files.readString(p));
                while (m.find()) {
                    out.add(m.group(1));
                }
            }
        }
        return out;
    }
}
