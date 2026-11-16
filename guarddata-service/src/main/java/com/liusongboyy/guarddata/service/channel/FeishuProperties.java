package com.liusongboyy.guarddata.service.channel;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 飞书渠道配置。
 *
 * <h2>默认关闭</h2>
 *
 * <p>没配 {@code app-id} / {@code app-secret} 时 {@link FeishuAlertSender#enabled()}
 * 返回 false，告警走 {@link LoggingAlertSender}。让"没配置"表现为
 * "告警落在日志里"而不是"启动失败"或"静默丢弃"——后者会让人以为系统没在报。
 *
 * <h2>为什么没有 webhook 地址</h2>
 *
 * <p>用应用凭证（app_id/app_secret）而不是群机器人 webhook：webhook 只能发不能收，
 * 而「这是误报」按钮需要回调。M2 先把发送做通，按钮的接收端在 M4 的管理台里接。
 */
@ConfigurationProperties(prefix = "guarddata.channel.feishu")
public class FeishuProperties {

    /** 是否启用。默认关闭。 */
    private boolean enabled = false;

    /** 应用 app id。 */
    private String appId;

    /** 应用 app secret。 */
    private String appSecret;

    /**
     * 默认接收方 id 的类型。
     *
     * <p>{@code chat_id} 是群，{@code open_id} 是人。默认发给群——
     * 数据质量告警通常需要一个团队一起看，而不是私聊某一个人。
     */
    private String receiveIdType = "chat_id";

    /**
     * 默认接收方 id。**没有默认值**——不配就不会真的发出去。
     *
     * <p>给一个默认值（比如空串或占位）会让配置错误表现为
     * "发送失败：invalid receive_id"，而真实原因是根本没配。
     */
    private String receiveId;

    /** 飞书开放平台地址。海外版是 open.larksuite.com。 */
    private String baseUrl = "https://open.feishu.cn";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getAppId() {
        return appId;
    }

    public void setAppId(String appId) {
        this.appId = appId;
    }

    public String getAppSecret() {
        return appSecret;
    }

    public void setAppSecret(String appSecret) {
        this.appSecret = appSecret;
    }

    public String getReceiveIdType() {
        return receiveIdType;
    }

    public void setReceiveIdType(String receiveIdType) {
        this.receiveIdType = receiveIdType;
    }

    public String getReceiveId() {
        return receiveId;
    }

    public void setReceiveId(String receiveId) {
        this.receiveId = receiveId;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    /** 配置是否完整到可以发消息。 */
    public boolean usable() {
        return enabled
                && appId != null && !appId.isBlank()
                && appSecret != null && !appSecret.isBlank()
                && receiveId != null && !receiveId.isBlank();
    }
}
