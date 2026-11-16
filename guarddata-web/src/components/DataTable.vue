<script setup lang="ts">
/**
 * 表格外壳。
 *
 * ## 用 chatdata 的 `.table-wrap` + `.data`，不再自己定义一套
 *
 * 三个管理页共用同一套表格样式。各页复制一份的后果是改一处要改四遍，
 * 而且总有一天会有个页面漏掉。
 *
 * 这里只补两件事：`table-layout: fixed`（列宽按声明的宽度分配，
 * 不按内容漂移）与空态。
 */
defineProps<{
  emptyText?: string
  loading?: boolean
  interactive?: boolean
}>()
</script>

<template>
  <div class="table-wrap">
    <table class="data" :class="{ 'data--fixed': true, 'data--interactive': interactive }">
      <thead>
        <slot name="head" />
      </thead>
      <tbody>
        <slot name="body" />
      </tbody>
    </table>

    <div v-if="loading" class="table-state">载入中…</div>
    <div v-else-if="!$slots.body" class="table-state">{{ emptyText ?? '没有数据' }}</div>
  </div>
</template>

<style scoped>
/* fixed：按 <th> 上声明的宽度分配列宽。
   不加的话窄列被内容撑开、宽列被压缩，表头与内容的对齐随数据漂移。 */
.data--fixed {
  table-layout: fixed;
}

.data :deep(td) {
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 数字列：表头与单元格都要右对齐，只对单元格会让表头偏左像两列错位 */
.data :deep(.right) {
  text-align: right;
}

.data--interactive :deep(tbody tr) {
  cursor: pointer;
}

.table-state {
  padding: var(--space-6);
  text-align: center;
  color: var(--ink-faint);
  font-size: var(--text-sm);
  border-top: 1px solid var(--line);
}
</style>
