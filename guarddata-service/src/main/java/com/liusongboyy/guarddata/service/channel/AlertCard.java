package com.liusongboyy.guarddata.service.channel;

/**
 * 一张已经渲染好的告警卡片。
 *
 * <h2>为什么是不透明包装</h2>
 *
 * <p>每个渠道的卡片格式完全不同（飞书 JSON、钉钉 markdown、企微另一种 JSON）。
 * 抽一个"通用卡片模型"等于取三家的交集——交集一定小于任何一家，
 * 于是每个渠道都要为自己的特有能力另开旁路。
 *
 * <p>所以这里只做一件事：**把渠道自己生成的载荷包起来，让上层能传但看不懂**。
 * 生成它的是 {@link AlertRenderer}，消费它的是 {@link AlertSender}，
 * 两者必须是同一个渠道的实现。
 *
 * @param channel 产出这张卡片的渠道标识，如 {@code feishu}
 * @param payload 渠道自己的载荷
 */
public record AlertCard(String channel, Object payload) {

    public AlertCard {
        if (channel == null || channel.isBlank()) {
            throw new IllegalArgumentException("告警卡片必须带渠道标识");
        }
        if (payload == null) {
            throw new IllegalArgumentException("告警卡片的载荷不能为空");
        }
    }
}
