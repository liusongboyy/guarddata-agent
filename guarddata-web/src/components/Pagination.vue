<script setup lang="ts">
/**
 * 分页器。
 *
 * ## 为什么不显示所有页码
 *
 * 事件可能有几百页。全部列出来会把工具栏撑爆，而用户真正会用到的只有
 * 「上一页 / 下一页」和偶尔的「跳到某页」。所以：首页、末页、当前页 ±1，
 * 中间用省略号。
 *
 * ## 为什么「共 N 条」放在左边
 *
 * 它是筛选结果的规模提示——用户改完筛选条件第一眼要看的是"还剩多少"，
 * 而不是页码。
 */
import { computed } from 'vue'

const props = defineProps<{
  page: number
  size: number
  total: number
  /** 加载中时禁用所有按钮，避免连点触发多次请求 */
  disabled?: boolean
  /**
   * 紧凑模式：去掉「共 N 条」。
   *
   * 用在窄容器里（如检查页左侧的表清单侧栏）。那里的总数已经由
   * 列表头部的计数表达，再显示一次只会把页码挤到换行。
   */
  compact?: boolean
}>()

const emit = defineEmits<{
  'update:page': [page: number]
}>()

const pages = computed(() => {
  const last = Math.max(1, Math.ceil(props.total / props.size))
  const current = props.page
  const out: (number | '…')[] = []

  // 页数少时全列出（不超过 7 个按钮）
  if (last <= 7) {
    for (let i = 1; i <= last; i++) out.push(i)
    return out
  }

  out.push(1)
  const from = Math.max(2, current - 1)
  const to = Math.min(last - 1, current + 1)
  if (from > 2) out.push('…')
  for (let i = from; i <= to; i++) out.push(i)
  if (to < last - 1) out.push('…')
  out.push(last)
  return out
})

const lastPage = computed(() => Math.max(1, Math.ceil(props.total / props.size)))

function go(p: number) {
  if (props.disabled) return
  const target = Math.min(Math.max(1, p), lastPage.value)
  if (target !== props.page) emit('update:page', target)
}
</script>

<template>
  <nav v-if="total > 0" class="pager" :class="{ 'pager--compact': compact }" aria-label="分页">
    <span v-if="!compact" class="pager__summary">
      共 <span class="num">{{ total }}</span> 条
    </span>

    <span class="pager__spacer" />

    <div class="pager__controls">
      <button
        class="pager__btn"
        type="button"
        :disabled="disabled || page <= 1"
        aria-label="上一页"
        @click="go(page - 1)"
      >
        ‹
      </button>

      <template v-for="(p, i) in pages" :key="`${p}-${i}`">
        <span v-if="p === '…'" class="pager__gap">…</span>
        <button
          v-else
          class="pager__btn"
          :class="{ 'pager__btn--on': p === page }"
          type="button"
          :disabled="disabled"
          :aria-current="p === page ? 'page' : undefined"
          @click="go(p)"
        >
          {{ p }}
        </button>
      </template>

      <button
        class="pager__btn"
        type="button"
        :disabled="disabled || page >= lastPage"
        aria-label="下一页"
        @click="go(page + 1)"
      >
        ›
      </button>
    </div>
  </nav>
</template>

<style scoped>
.pager {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-top: var(--space-3);
  font-size: var(--text-sm);
}

.pager__summary {
  color: var(--ink-faint);
}

/* 紧凑模式：页码靠左，不需要中间的弹性间隙 */
.pager--compact .pager__spacer {
  display: none;
}

.pager__spacer {
  flex: 1;
}

.pager__controls {
  display: flex;
  align-items: center;
  gap: 2px;
}

.pager__btn {
  min-width: 26px;
  height: 26px;
  padding: 0 6px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink-soft);
  font-size: var(--text-sm);
  font-family: var(--font-mono);
  transition: all var(--duration-fast) var(--ease-out);
}

.pager__btn:hover:not(:disabled):not(.pager__btn--on) {
  border-color: var(--line-strong);
  color: var(--ink);
}

.pager__btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.pager__btn--on {
  background: var(--ink);
  border-color: var(--ink);
  color: var(--paper);
  font-weight: 600;
}

.pager__gap {
  padding: 0 2px;
  color: var(--ink-faint);
  user-select: none;
}
</style>
