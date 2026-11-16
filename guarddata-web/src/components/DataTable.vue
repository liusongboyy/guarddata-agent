<script setup lang="ts">
/**
 * 表格骨架。
 *
 * 不做一个"通用表格组件"（列定义、排序、分页全靠 props）——
 * 那种抽象在第二个使用点就会开始长特例。这里只提供**视觉与语义外壳**，
 * 列与单元格由使用方用插槽写。
 */
defineProps<{
  /** 空态时的说明 */
  emptyText?: string
  /** 是否处于加载中 */
  loading?: boolean
  /** 行是否可点击（决定 hover 光标） */
  interactive?: boolean
}>()
</script>

<template>
  <div class="table-wrap">
    <table class="table" :class="{ 'table--interactive': interactive }">
      <thead>
        <slot name="head" />
      </thead>
      <tbody>
        <slot name="body" />
      </tbody>
    </table>

    <div v-if="loading" class="table__state">载入中…</div>
    <div v-else-if="!$slots.body" class="table__state">{{ emptyText ?? '没有数据' }}</div>
  </div>
</template>

<style scoped>
.table-wrap {
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
  overflow: hidden;
}

.table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--text-sm);
  /* fixed：按 <th> 上声明的宽度分配列宽，不按内容重新计算。
     不加的话，窄列（徽标）会被内容撑开、宽列（事件）被压缩，
     而表头与内容的对齐会随数据变化而漂移——看起来像渲染 bug。
     用 fixed 后列宽是稳定的，超长内容走省略号。 */
  table-layout: fixed;
}

.table :deep(th) {
  text-align: left;
  font-weight: 550;
  font-size: var(--text-xs);
  letter-spacing: 0.03em;
  text-transform: uppercase;
  color: var(--ink-faint);
  padding: var(--sp-2) var(--sp-3);
  background: var(--surface-sunk);
  border-bottom: 1px solid var(--line);
  white-space: nowrap;
}

.table :deep(td) {
  padding: var(--sp-2) var(--sp-3);
  border-bottom: 1px solid var(--line);
  vertical-align: top;
  /* fixed 布局下超长内容会溢出单元格。裁掉并省略，
     而不是让它压到下一列 */
  overflow: hidden;
  text-overflow: ellipsis;
}

.table :deep(tbody tr:last-child td) {
  border-bottom: none;
}

.table :deep(tbody tr) {
  transition: background var(--dur-fast) var(--ease);
}

.table--interactive :deep(tbody tr:hover) {
  background: var(--surface-sunk);
  cursor: pointer;
}

.table__state {
  padding: var(--sp-6);
  text-align: center;
  color: var(--ink-faint);
  font-size: var(--text-sm);
  border-top: 1px solid var(--line);
}
</style>
