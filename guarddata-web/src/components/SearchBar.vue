<script setup lang="ts">
/**
 * 搜索栏：输入框 + 可选筛选槽 + 右侧统计。
 *
 * ## 为什么搜索是"输入即筛"而不是"回车才查"
 *
 * 事件与检查的条数在百级，前端过滤足够快，而且人改一个字就想看到结果。
 * 等服务端往返会让人觉得卡。真正的服务端搜索留给条数上千的场景（后续）。
 *
 * ## 为什么带上"共 N 条 / 筛出 M 条"
 *
 * 筛选后如果只显示"共 5 条"，人会以为数据没了。两个数字并排
 * 才能表达"这是筛出来的"。
 */
defineProps<{
  modelValue: string
  placeholder?: string
  /** 筛选后的条数 */
  filtered: number
  /** 总条数 */
  total: number
}>()

const emit = defineEmits<{
  'update:modelValue': [value: string]
}>()

function onInput(e: Event) {
  emit('update:modelValue', (e.target as HTMLInputElement).value)
}
</script>

<template>
  <div class="searchbar">
    <label class="search">
      <svg class="search__icon" viewBox="0 0 16 16" aria-hidden="true">
        <circle cx="7" cy="7" r="4.5" fill="none" stroke="currentColor" stroke-width="1.5" />
        <path d="m10.5 10.5 3 3" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
      </svg>
      <input
        class="search__input"
        type="search"
        :value="modelValue"
        :placeholder="placeholder ?? '搜索…'"
        @input="onInput"
      />
      <button
        v-if="modelValue"
        type="button"
        class="search__clear"
        aria-label="清空搜索"
        @click="emit('update:modelValue', '')"
      >
        ×
      </button>
    </label>

    <slot name="filters" />

    <span class="searchbar__spacer" />

    <span class="searchbar__count mono">
      <template v-if="modelValue && filtered !== total">
        {{ filtered }} / {{ total }}
      </template>
      <template v-else>共 {{ total }}</template>
    </span>
  </div>
</template>

<style scoped>
.searchbar {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius);
  background: var(--surface);
  box-shadow: var(--shadow-sm);
}

.search {
  position: relative;
  display: flex;
  align-items: center;
  flex: 0 1 300px;
  min-width: 160px;
}

.search__icon {
  position: absolute;
  left: 9px;
  width: 14px;
  height: 14px;
  color: var(--ink-faint);
  pointer-events: none;
}

.search__input {
  width: 100%;
  padding: 6px 28px 6px 28px;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
  font-size: var(--text-sm);
  transition:
    border-color var(--duration-fast) var(--ease-out),
    background-color var(--duration-fast) var(--ease-out);
}

.search__input:focus {
  outline: none;
  border-color: var(--ink);
  background: var(--surface);
}

/* 去掉 Chrome 默认的清除按钮，用我们自己的（位置可控） */
.search__input::-webkit-search-cancel-button {
  display: none;
}

.search__clear {
  position: absolute;
  right: 6px;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 17px;
  height: 17px;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: var(--off-soft);
  color: var(--ink-soft);
  font-size: 13px;
  line-height: 1;
}

.search__clear:hover {
  background: var(--line-strong);
  color: var(--ink);
}

.searchbar__spacer {
  flex: 1;
}

.searchbar__count {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  white-space: nowrap;
}
</style>
