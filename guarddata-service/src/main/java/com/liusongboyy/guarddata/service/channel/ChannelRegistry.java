package com.liusongboyy.guarddata.service.channel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 按渠道标识查实现。
 *
 * <h2>为什么要注册表，而不是注入具体实现</h2>
 *
 * <p>告警分发知道的是"这个事件该发到哪个渠道"，而它不该认识任何具体渠道的类型——
 * 否则接第二个渠道时又要改它，那就说明抽象没做成。
 *
 * <h2>重复渠道在启动时报错</h2>
 *
 * <p>两个实现声明同一个渠道 = 配置错了。启动时就该发现，
 * 而不是等到某条告警发出去、用户看到两种不同样式的卡片。
 */
@Component
public class ChannelRegistry {

    private static final Logger log = LoggerFactory.getLogger(ChannelRegistry.class);

    private final Map<String, AlertRenderer> renderers = new HashMap<>();
    private final Map<String, AlertSender> senders = new HashMap<>();

    public ChannelRegistry(List<AlertRenderer> rendererList, List<AlertSender> senderList) {
        for (AlertRenderer r : rendererList) {
            AlertRenderer prev = renderers.put(r.channel(), r);
            if (prev != null) {
                throw new IllegalStateException(
                        "渠道「" + r.channel() + "」有两个渲染器："
                                + prev.getClass().getName() + " 与 " + r.getClass().getName());
            }
        }
        for (AlertSender s : senderList) {
            AlertSender prev = senders.put(s.channel(), s);
            if (prev != null) {
                throw new IllegalStateException(
                        "渠道「" + s.channel() + "」有两个发送器："
                                + prev.getClass().getName() + " 与 " + s.getClass().getName());
            }
        }
        log.info("已注册告警渠道：渲染器 {} 个、发送器 {} 个", renderers.size(), senders.size());
    }

    public Optional<AlertRenderer> renderer(String channel) {
        return Optional.ofNullable(channel == null ? null : renderers.get(channel));
    }

    public Optional<AlertSender> sender(String channel) {
        return Optional.ofNullable(channel == null ? null : senders.get(channel));
    }

    /** 已注册且可用的渠道。诊断用。 */
    public java.util.Set<String> enabledChannels() {
        return senders.values().stream().filter(AlertSender::enabled)
                .map(AlertSender::channel)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
