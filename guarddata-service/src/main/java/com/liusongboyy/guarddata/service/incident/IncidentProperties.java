package com.liusongboyy.guarddata.service.incident;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 事件与告警的配置。
 *
 * <h2>每个值都对应一个具体数字，且都能在 M5 校准</h2>
 *
 * <p>没有"魔法值"散在代码里：合并窗口、冷却期、推送开关都在这。
 * 调值时改配置而不是发版，且改完能立刻在日志里看到效果。
 */
@ConfigurationProperties(prefix = "guarddata.incident")
public class IncidentProperties {

    /**
     * 合并时间窗（需求 F4.2 的 30 分钟）。
     *
     * <p>太小 → 同一个持续故障被切成十几个事件，人以为出了十几个问题；
     * 太大 → 相隔很久的两个不同问题被拼成一个，掩盖了"它好了又坏了"。
     */
    private Duration mergeWindow = Duration.ofMinutes(30);

    /**
     * 冷却期（需求 F4.4 的 2 小时 / 验收 A10）。
     *
     * <p>**只挡推送，不挡记录**——事件在冷却期内继续更新。
     */
    private Duration cooldown = Duration.ofHours(2);

    /**
     * 是否真的推送告警。
     *
     * <p>默认 true。关掉它的场景是明确知道的：接入新表时怕打扰、
     * 或 M5 灰度期只想记录（那时应该整条链路都关掉，而不是只关推送）。
     */
    private boolean pushEnabled = true;

    /**
     * 合并任务回溯多久内的未合并异常。
     *
     * <p>补跑历史分区会产生很久以前的异常，它们不该在下一个 tick
     * 被当成新告警推出去。默认只看最近 24 小时。
     */
    private Duration pendingLookback = Duration.ofHours(24);

    /**
     * 管理台地址。为空时卡片不带按钮。
     *
     * <p>**不给默认值**：一个默认的 127.0.0.1 会让卡片上的按钮指向
     * 用户自己的机器，点了打不开，而没人会想到是配置没改。
     */
    private String webBaseUrl;

    public Duration getMergeWindow() {
        return mergeWindow;
    }

    public void setMergeWindow(Duration mergeWindow) {
        this.mergeWindow = mergeWindow;
    }

    public Duration getCooldown() {
        return cooldown;
    }

    public void setCooldown(Duration cooldown) {
        this.cooldown = cooldown;
    }

    public boolean isPushEnabled() {
        return pushEnabled;
    }

    public void setPushEnabled(boolean pushEnabled) {
        this.pushEnabled = pushEnabled;
    }

    public Duration getPendingLookback() {
        return pendingLookback;
    }

    public void setPendingLookback(Duration pendingLookback) {
        this.pendingLookback = pendingLookback;
    }

    public String getWebBaseUrl() {
        return webBaseUrl;
    }

    public void setWebBaseUrl(String webBaseUrl) {
        this.webBaseUrl = webBaseUrl;
    }
}
