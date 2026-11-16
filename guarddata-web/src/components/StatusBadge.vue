<script setup lang="ts">
/**
 * 状态徽标。**所有状态展示都必须走它**——这是"ERROR 永远灰色"的唯一实现点。
 */
import { computed } from 'vue'
import type { StatusStyle } from '../api/verdict'

const props = withDefaults(defineProps<{
  style: StatusStyle
  /** 是否显示悬停提示 */
  hint?: boolean
  size?: 'sm' | 'md'
}>(), {
  hint: true,
  size: 'md',
})

const toneVars = computed(() => ({
  '--badge-fg': `var(--${props.style.tone})`,
  '--badge-bg': `var(--${props.style.tone}-soft)`,
  '--badge-line': `var(--${props.style.tone}-line)`,
}))
</script>

<template>
  <span
    class="badge"
    :class="[`badge--${size}`]"
    :style="toneVars"
    :title="hint ? style.hint : undefined"
  >
    <span class="badge__dot" aria-hidden="true" />
    {{ style.label }}
  </span>
</template>

<style scoped>
.badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 1px 7px 1px 6px;
  border: 1px solid var(--badge-line);
  border-radius: 2px;
  background: var(--badge-bg);
  color: var(--badge-fg);
  font-size: var(--text-sm);
  font-weight: 550;
  line-height: 1.6;
  white-space: nowrap;
}

.badge--sm {
  font-size: var(--text-xs);
  padding: 0 5px 0 4px;
}

.badge__dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
  flex-shrink: 0;
}
</style>
