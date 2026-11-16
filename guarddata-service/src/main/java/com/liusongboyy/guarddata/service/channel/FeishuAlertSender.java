package com.liusongboyy.guarddata.service.channel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 飞书发送器。**HTTP 直连，不引 Lark SDK。**
 *
 * <h2>为什么不引 SDK</h2>
 *
 * <p>SDK 的价值在"完整的 API 覆盖"，而我们只用两个端点：
 * {@code /open-apis/auth/v3/tenant_access_token/internal} 与
 * {@code /open-apis/im/v1/messages}。为一个卡片推送引入几百个消息模型的
 * 依赖面，代价是版本跟进与依赖冲突——而收益是零。
 *
 * <h2>tenant_access_token 要缓存</h2>
 *
 * <p>有效期 2 小时，限流严格（每天几千次）。每次发送都换一次 token 会在
 * 告警风暴时把自己 rate limit 掉，而症状是"告警发不出去"——
 * 恰好在最需要它的时候失效。
 *
 * <h2>失败不抛异常</h2>
 *
 * <p>发消息失败在这条链路上是常见的（网络抖动、被移出群、限流）。
 * 记 ERROR 并返回 null，由调用方决定要不要重试。抛异常会让上层
 * "顺手 catch 掉"，于是失败彻底消失。
 */
@Component
public class FeishuAlertSender implements AlertSender {

    private static final Logger log = LoggerFactory.getLogger(FeishuAlertSender.class);

    /** 渠道标识。写进日志与诊断输出。**改了会让历史记录对不上。** */
    public static final String CHANNEL = "feishu";

    /** token 提前 5 分钟过期，避免"刚好在发送时失效"。 */
    private static final Duration TOKEN_SAFETY = Duration.ofMinutes(5);

    private final FeishuProperties props;
    private final ObjectMapper json;
    private final HttpClient http;

    private volatile String token;
    private volatile long tokenExpiresAtMillis;

    public FeishuAlertSender(FeishuProperties props, ObjectMapper json) {
        this.props = props;
        this.json = json;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public boolean enabled() {
        return props.usable();
    }

    /**
     * 发送交互式卡片。
     *
     * @return 飞书侧 message_id；失败返回 null
     */
    @Override
    public String send(String receiveIdType, String receiveId, AlertCard card) {
        if (!enabled()) {
            log.debug("飞书未启用或配置不全，跳过发送");
            return null;
        }
        if (!CHANNEL.equals(card.channel())) {
            throw new IllegalArgumentException(
                    "飞书发送器收到了「" + card.channel() + "」的卡片。"
                            + "渲染器与发送器必须是同一个渠道的实现");
        }
        String cardJson = String.valueOf(card.payload());

        try {
            String accessToken = accessToken();
            if (accessToken == null) {
                return null;
            }

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("receive_id", receiveId);
            body.put("msg_type", "interactive");
            // content 是**字符串**（卡片 JSON 的字符串形式），不是对象。
            // 传对象会得到 "invalid content"，而报错不会说该传字符串
            body.put("content", cardJson);

            HttpResponse<String> resp = http.send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(props.getBaseUrl()
                                    + "/open-apis/im/v1/messages?receive_id_type="
                                    + props.getReceiveIdType()))
                            .timeout(Duration.ofSeconds(10))
                            .header("Authorization", "Bearer " + accessToken)
                            .header("Content-Type", "application/json; charset=utf-8")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    json.writeValueAsString(body)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());

            JsonNode node = json.readTree(resp.body());
            int code = node.path("code").asInt(-1);
            if (code != 0) {
                log.error("飞书发送失败 code={} msg={}", code, node.path("msg").asText());
                // token 失效要清掉缓存，否则后面全部发送都会失败
                if (code == 99991663 || code == 99991661) {
                    token = null;
                    tokenExpiresAtMillis = 0;
                }
                return null;
            }
            String messageId = node.path("data").path("message_id").asText(null);
            log.info("飞书告警已发送 messageId={} receive={}", messageId, receiveId);
            return messageId;
        } catch (Exception e) {
            log.error("飞书发送异常：{}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * 取 tenant_access_token，带缓存。
     *
     * @return token；取不到时 null（已记日志）
     */
    private String accessToken() {
        long now = System.currentTimeMillis();
        if (token != null && now < tokenExpiresAtMillis) {
            return token;
        }
        synchronized (this) {
            if (token != null && System.currentTimeMillis() < tokenExpiresAtMillis) {
                return token;
            }
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("app_id", props.getAppId());
                body.put("app_secret", props.getAppSecret());

                HttpResponse<String> resp = http.send(
                        HttpRequest.newBuilder()
                                .uri(URI.create(props.getBaseUrl()
                                        + "/open-apis/auth/v3/tenant_access_token/internal"))
                                .timeout(Duration.ofSeconds(10))
                                .header("Content-Type", "application/json; charset=utf-8")
                                .POST(HttpRequest.BodyPublishers.ofString(
                                        json.writeValueAsString(body)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());

                JsonNode node = json.readTree(resp.body());
                int code = node.path("code").asInt(-1);
                if (code != 0) {
                    log.error("取飞书 tenant_access_token 失败 code={} msg={}",
                            code, node.path("msg").asText());
                    return null;
                }
                String t = node.path("tenant_access_token").asText(null);
                long expireSeconds = node.path("expire").asLong(7200);
                if (t == null || t.isBlank()) {
                    log.error("飞书返回了空的 tenant_access_token");
                    return null;
                }
                this.token = t;
                this.tokenExpiresAtMillis = System.currentTimeMillis()
                        + Duration.ofSeconds(expireSeconds).minus(TOKEN_SAFETY).toMillis();
                log.info("已刷新飞书 tenant_access_token，有效期 {} 秒", expireSeconds);
                return t;
            } catch (Exception e) {
                log.error("取飞书 tenant_access_token 异常：{}", e.getMessage(), e);
                return null;
            }
        }
    }
}
