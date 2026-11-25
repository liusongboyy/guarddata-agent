<script setup lang="ts">
/** 页面标题区。标题 + 说明 + 右侧动作。 */
defineProps<{
  title: string
  description?: string
}>()
</script>

<template>
  <header class="page-head">
    <div class="page-head__text">
      <h1>{{ title }}</h1>
      <p v-if="description" class="page-head__desc">{{ description }}</p>
    </div>
    <div class="page-head__actions">
      <slot name="actions" />
    </div>
  </header>
</template>

<style scoped>
.page-head {
  display: flex;
  align-items: flex-start;
  gap: var(--space-4);
  margin-bottom: var(--space-5);
  padding-bottom: var(--space-4);
  border-bottom: 1px solid var(--line);
}

.page-head__text {
  flex: 1;
  min-width: 0;
}

.page-head__desc {
  margin-top: var(--space-1);
  color: var(--ink-soft);
  font-size: var(--text-sm);
  max-width: 68ch; /* 长说明不铺满整行—— readability 上限 */
}

.page-head__actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-shrink: 0;
}
</style>
