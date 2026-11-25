<script setup lang="ts">
/**
 * 异步状态的三态展示：加载 / 错误 / 内容。
 *
 * ## 为什么错误态要给重试按钮
 *
 * "加载失败"而没有重试，用户只能刷新整页——而刷新会丢掉当前的筛选与滚动位置。
 * 数据质量平台的页面往往有很长的筛选条件，刷新一次代价很高。
 */
import { errorMessage } from '../api/http'

defineProps<{
  loading: boolean
  error: unknown
}>()

defineEmits<{ retry: [] }>()
</script>

<template>
  <div v-if="loading" class="state state--loading">
    <span class="spinner" aria-hidden="true" />
    载入中…
  </div>

  <div v-else-if="error" class="state state--error" role="alert">
    <p class="state__msg">{{ errorMessage(error) }}</p>
    <button class="state__retry" type="button" @click="$emit('retry')">重试</button>
  </div>

  <slot v-else />
</template>

<style scoped>
.state {
  padding: var(--space-6);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
  display: flex;
  align-items: center;
  gap: var(--space-3);
  font-size: var(--text-sm);
}

.state--loading {
  color: var(--ink-faint);
}

.state--error {
  border-color: var(--line-strong);
  background: var(--fail-soft);
  color: var(--fail);
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
}

.state__msg {
  font-weight: 500;
}

.state__retry {
  border: 1px solid currentColor;
  background: transparent;
  color: inherit;
  padding: 2px 10px;
  border-radius: var(--radius-sm);
  font-size: var(--text-sm);
}

.spinner {
  width: 12px;
  height: 12px;
  border: 1.5px solid var(--line-strong);
  border-top-color: var(--ink-soft);
  border-radius: 50%;
  animation: spin 700ms linear infinite;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}
</style>
