<script setup lang="ts">
/**
 * 可能原因列表。
 *
 * ## 为什么要按档分开呈现
 *
 * `SUPPORTED` 是 finding 的 evidence 能直接支撑的；`UNVERIFIED` 是模型补充的
 * 推理；`INSUFFICIENT` 是它自己说证据不足。
 *
 * 三档如果长得一样，用户就分不清哪些是系统算出来的、哪些是猜的——
 * 而那正是这个产品的立身之本（ADR-0002）。
 *
 * 所以：
 *   · SUPPORTED   正常字重、可展开 evidence
 *   · UNVERIFIED  弱化 + 明确标注「待验证」
 *   · INSUFFICIENT 用虚线框单独呈现，它是一条**结论**（"我不知道"），不是失败
 *
 * ## 被拒的假设默认收在折叠区里
 *
 * 它们不该出现在正常视图——那是系统**主动丢掉**的内容。
 * 但也不该完全消失：排查"为什么只给了 1 条"时需要看到它们和原因。
 */
import { computed } from 'vue'
import type { Hypothesis, HypothesisBundle, RejectedHypothesis } from '../api/types'
import { isRejected } from '../api/types'

const props = defineProps<{
  bundle: HypothesisBundle
}>()

/** 通过的假设，按档从强到弱。 */
const accepted = computed<Hypothesis[]>(() => {
  const list = props.bundle.items.filter((i): i is Hypothesis => !isRejected(i))
  const order: Record<string, number> = { SUPPORTED: 0, UNVERIFIED: 1, INSUFFICIENT: 2 }
  return [...list].sort((a, b) => (order[a.tier] ?? 9) - (order[b.tier] ?? 9))
})

const rejected = computed<RejectedHypothesis[]>(
  () => props.bundle.items.filter(isRejected),
)

/** 有证据支持的条数——卡片区头部要显示。 */
const supportedCount = computed(
  () => accepted.value.filter((h) => h.tier === 'SUPPORTED').length,
)
</script>

<template>
  <div class="hyp">
    <!--
      降级：模型未配置 / 调用失败。显示确定性文本。
      必须明确说"完整归因不可用"——否则用户会以为这就是模型写的。
    -->
    <div v-if="!bundle.modelUsed" class="hyp-fallback">
      <p class="hyp-fallback__label">
        <span class="hyp-tag hyp-tag--blind">模型未参与</span>
        {{ bundle.emptyReason }}
      </p>
      <p v-if="bundle.fallbackText" class="hyp-fallback__text">
        {{ bundle.fallbackText }}
      </p>
    </div>

    <!-- 通过闸门的假设 -->
    <ul v-if="accepted.length" class="hyp-list">
      <li
        v-for="(h, i) in accepted"
        :key="i"
        class="hyp-item"
        :class="`hyp-item--${h.tier.toLowerCase()}`"
      >
        <div class="hyp-item__head">
          <span class="hyp-tag" :class="`hyp-tag--${h.tier.toLowerCase()}`">
            {{ h.tierLabel }}
          </span>
          <span class="hyp-item__idx mono">{{ String(i + 1).padStart(2, '0') }}</span>
        </div>
        <p class="hyp-item__text">{{ h.text }}</p>
      </li>
    </ul>

    <!-- 全部不合格：明说「证据不足」，不编一个 -->
    <p v-else-if="bundle.modelUsed && bundle.emptyReason" class="hyp-empty">
      {{ bundle.emptyReason }}
    </p>

    <!--
      被拒的假设：收在折叠区。
      不该进正常视图（那是系统主动丢的），但也不该完全消失——
      排查"为什么只给了 1 条"时要看到它们和原因。
    -->
    <details v-if="rejected.length" class="hyp-rejected">
      <summary>
        另有 {{ rejected.length }} 条推断被丢弃
        <span class="hyp-rejected__hint">（引用了证据外的数字，或建议不可执行）</span>
      </summary>
      <ul class="hyp-rejected__list">
        <li v-for="(r, i) in rejected" :key="i" class="hyp-rejected__item">
          <p class="hyp-rejected__text">{{ r.text }}</p>
          <p class="hyp-rejected__reason">{{ r.rejectedReason }}</p>
        </li>
      </ul>
    </details>

    <!-- 摘要：一眼看出几条真的能信 -->
    <p v-if="accepted.length" class="hyp-summary">
      {{ accepted.length }} 条通过校验，其中
      <b>{{ supportedCount }}</b> 条有证据支持（可进告警卡片）
    </p>
  </div>
</template>

<style scoped>
.hyp {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

/* ── 降级 ── */
.hyp-fallback {
  padding: var(--space-3);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius);
  background: var(--surface-sunk);
}

.hyp-fallback__label {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-bottom: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-soft);
}

.hyp-fallback__text {
  font-size: var(--text-sm);
  line-height: 1.7;
  color: var(--ink);
}

/* ── 假设列表 ── */
.hyp-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: 0;
  padding: 0;
  list-style: none;
}

.hyp-item {
  padding: var(--space-3) var(--space-4);
  border-radius: var(--radius);
  background: var(--surface-sunk);
}

/* SUPPORTED：留白最舒服，因为它最值得读 */
.hyp-item--supported {
  background: var(--surface);
  border: 1px solid var(--line);
}

/* UNVERIFIED：弱一档——底色更浅、文字次要色 */
.hyp-item--unverified {
  background: transparent;
  border: 1px dashed var(--line-strong);
}

.hyp-item--unverified .hyp-item__text {
  color: var(--ink-soft);
}

/* INSUFFICIENT：它不是"弱假设"，是一条结论（"我不知道"）。
   用虚线与更淡的文字表达，但不隐藏——它本身是有价值的信息 */
.hyp-item--insufficient {
  background: transparent;
  border: 1px dashed var(--line);
}

.hyp-item--insufficient .hyp-item__text {
  color: var(--ink-faint);
}

.hyp-item__head {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: 6px;
}

.hyp-item__idx {
  margin-left: auto;
  font-size: 0.625rem;
  color: var(--ink-faint);
}

.hyp-item__text {
  font-size: var(--text-sm);
  line-height: 1.75;
  color: var(--ink);
}

/* ── 标签 ── */
.hyp-tag {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  font-size: 0.625rem;
  font-weight: 600;
  letter-spacing: 0.02em;
  white-space: nowrap;
}

/* 有证据支持：近黑实心，与主按钮同级 —— 这是唯一"能信"的一档 */
.hyp-tag--supported {
  background: var(--ink);
  color: var(--paper);
}

.hyp-tag--unverified {
  background: var(--surface);
  color: var(--ink-soft);
  border: 1px solid var(--line-strong);
}

.hyp-tag--insufficient {
  background: transparent;
  color: var(--ink-faint);
  border: 1px solid var(--line);
}

.hyp-tag--blind {
  background: var(--off-soft);
  color: var(--ink-soft);
}

/* ── 空态 ── */
.hyp-empty {
  padding: var(--space-4);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius);
  font-size: var(--text-sm);
  color: var(--ink-soft);
  text-align: center;
}

/* ── 被拒的 ── */
.hyp-rejected {
  border-top: 1px solid var(--line);
  padding-top: var(--space-2);
}

.hyp-rejected summary {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  cursor: pointer;
}

.hyp-rejected summary:hover {
  color: var(--ink-soft);
}

.hyp-rejected__hint {
  color: var(--ink-faint);
  opacity: 0.85;
}

.hyp-rejected__list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: var(--space-2) 0 0;
  padding: 0;
  list-style: none;
}

.hyp-rejected__item {
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
}

.hyp-rejected__text {
  font-size: var(--text-xs);
  line-height: 1.6;
  color: var(--ink-soft);
}

.hyp-rejected__reason {
  margin-top: 3px;
  font-size: 0.625rem;
  color: var(--danger-ink);
}

/* ── 摘要 ── */
.hyp-summary {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  padding-top: var(--space-2);
  border-top: 1px solid var(--line);
}

.hyp-summary b {
  color: var(--ink);
}
</style>
