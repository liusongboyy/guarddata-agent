package com.liusongboyy.guarddata.service.permission;

import com.liusongboyy.iam.client.IamPermissionReporter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 启动时的权限上报。
 *
 * <h2>最重要的断言是"失败不抛"</h2>
 *
 * <p>上报是"让管理台知道有哪些权限"，**不是运行时的依赖**：权限判定读的是
 * 令牌内省回来的 {@code PERM_*}，而 IAM 库里的那份数据上一次上报已经灌好了。
 *
 * <p>拦启动的后果很具体：一次 IAM 抖动 → 所有实例起不来 → 用户全挂，
 * 而真实原因只是"权限清单没同步"，那个问题下次重启就自愈。
 */
class PermissionReporterTest {

    @SuppressWarnings("unchecked")
    private static ObjectProvider<IamPermissionReporter> providerOf(IamPermissionReporter client) {
        ObjectProvider<IamPermissionReporter> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(client);
        return p;
    }

    @Test
    @DisplayName("★ IAM 不可用 → 不抛（否则一次抖动会让整个服务起不来）")
    void doesNotThrowWhenIamUnavailable() {
        IamPermissionReporter client = mock(IamPermissionReporter.class);
        when(client.report(anyString(), any(), any()))
                .thenThrow(new IllegalStateException("Connection refused"));

        var reporter = new PermissionReporter(providerOf(client), "1.0.0");

        assertThatCode(() -> reporter.run(null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("★ IAM 拒绝（前缀不对）→ 也不抛")
    void doesNotThrowWhenIamRejects() {
        IamPermissionReporter client = mock(IamPermissionReporter.class);
        when(client.report(anyString(), any(), any()))
                .thenThrow(new IllegalStateException(
                        "IAM 拒绝了权限上报（HTTP 400）：权限码必须以「guard.」开头"));

        var reporter = new PermissionReporter(providerOf(client), "1.0.0");

        assertThatCode(() -> reporter.run(null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("★ 没配密钥（客户端为 null）→ 跳过，不报错")
    void skipsWhenClientAbsent() {
        var reporter = new PermissionReporter(providerOf(null), "1.0.0");

        assertThatCode(() -> reporter.run(null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("正常上报：清单与导航原样传出去")
    void reportsFullCatalog() {
        IamPermissionReporter client = mock(IamPermissionReporter.class);
        when(client.report(anyString(), any(), any()))
                .thenReturn(new IamPermissionReporter.Result(0, 0, GuardPermissionCatalog.ALL.size()));

        var reporter = new PermissionReporter(providerOf(client), "1.0.0");
        reporter.run(null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<IamPermissionReporter.Item>> items = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<IamPermissionReporter.NavEntry>> nav = ArgumentCaptor.forClass(List.class);
        verify(client).report(eq("1.0.0"), items.capture(), nav.capture());

        assertThat(items.getValue()).hasSize(GuardPermissionCatalog.ALL.size());
        assertThat(nav.getValue())
                .as("导航与权限一起上报——两者是同一份代码的产物")
                .hasSize(GuardPermissionCatalog.NAV.size());
        assertThat(items.getValue())
                .allSatisfy(i -> assertThat(i.code()).startsWith("guard."));
    }
}
