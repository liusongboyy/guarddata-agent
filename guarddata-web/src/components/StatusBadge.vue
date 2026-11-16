<script setup lang="ts">
/**
 * 状态徽标。
 *
 * ## 视觉对齐 chatdata 的 `.state` 胶囊
 *
 * chatdata 的状态标签是**无圆点的胶囊**，用底色而非描边表达状态。
 * 这里沿用同一套观感——两个产品的管理台并排看时不该像两个系统。
 *
 * ## 唯一的例外是 dot
 *
 * 带圆点的版本用于「列表里一眼扫过」的场景（事件列表的严重度）。
 * 胶囊版用于「需要停下来读」的场景（详情页的读数条）。
 * **不是两种设计语言**，是同一套色板下的两个密度。
 */
import { computed } from 'vue'
import type { StatusStyle } from '../api/verdict'

const props = withDefaults(defineProps<{
  style: StatusStyle
  hint?: boolean
  size?: 'sm' | 'md'
  /** 显示前置圆点。列表里用它增强扫读性 */
  dot?: boolean
}>(), {
  hint: true,
  size: 'md',
  dot: false,
})

const toneVars = computed(() => ({
  '--badge-fg': `var(--${props.style.tone}-ink)`,
  '--badge-bg': `var(--${props.style.tone}-soft)`,
}))
</script>

<template>
  <span
    class="badge"
    :class="[`badge--${size}`]"
    :style="toneVars"
    :title="hint ? style.hint : undefined"
  >
    <span v-if="dot" class="badge__dot" aria-hidden="true" />
    {{ style.label }}
  </span>
</template>

<style scoped>
.badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0.22em 0.62em;
  border-radius: var(--radius-pill);
  background: var(--badge-bg);
  color: var(--badge-fg);
  font-size: 0.6875rem;
  font-weight: 550;
  line-height: 1.6;
  white-space: nowrap;
}

.badge--md {
  font-size: var(--text-sm);
  padding: 0.26em 0.7em;
}

.badge__dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
  flex-shrink: 0;
}
</style>
