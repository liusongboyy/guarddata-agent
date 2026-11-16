package com.liusongboyy.guarddata.service.channel;

/**
 * 把卡片送到人面前。
 *
 * <h2>返回 null 表示失败，不抛异常</h2>
 *
 * <p>发送失败在这条链路上是**常见**的（网络抖动、渠道限流），
 * 而不是异常情况。用返回值让调用方必须处理；用异常则会让人"顺手 catch 掉"。
 *
 * <p>但失败必须**显式记日志**——静默吞掉会让"用户说没收到"变成查不动的问题。
 */
public interface AlertSender {

    /** 渠道标识。 */
    String channel();

    /**
     * 发一条新消息。
     *
     * @param receiveIdType 接收方 id 的类型（飞书是 {@code chat_id} / {@code open_id}）
     * @param receiveId     接收方标识
     * @return 渠道侧消息 id；失败返回 {@code null}
     */
    String send(String receiveIdType, String receiveId, AlertCard card);

    /** 这个渠道当前能不能发（配置是否完整）。 */
    boolean enabled();
}
