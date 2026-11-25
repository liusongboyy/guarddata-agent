<script setup lang="ts">
/**
 * 一条归因 finding。
 *
 * ## evidence 默认折叠
 *
 * 结论先给，数字按需展开。但**必须有展开**——用户要能核对
 * "82%" 是不是算出来的。一个只给结论不给数字的页面，
 * 用户只能选择信或不信，而那正是这类产品失去信任的方式。
 */
import { computed, ref } from 'vue'
import type { Finding } from '../api/types'

const props = defineProps<{ finding: Finding }>()

const expanded = ref(false)

const LAYER_LABEL: Record<string, string> = {
  L1: '数据层排查',
  L2: '维度下钻',
  L3: '交叉与时间',
  L4: '关联变更',
}

const layerLabel = computed(() => LAYER_LABEL[props.finding.layer] ?? props.finding.layer)
const hasEvidence = computed(() =>
  Object.keys(props.finding.evidence ?? {}).length > 0)
</script>

<template>
  <article class="finding">
    <header class="finding__head">
      <span class="finding__layer">{{ finding.layer }}</span>
      <span class="finding__layer-name">{{ layerLabel }}</span>
    </header>

    <p class="finding__statement">{{ finding.statement }}</p>

    <div v-if="hasEvidence" class="finding__evidence">
      <button
        type="button"
        class="finding__toggle"
        :aria-expanded="expanded"
        @click="expanded = !expanded"
      >
        <span class="finding__caret" :class="{ 'finding__caret--open': expanded }">▸</span>
        证据（{{ Object.keys(finding.evidence).length }} 项）
      </button>

      <dl v-if="expanded" class="evidence">
        <template v-for="(value, key) in finding.evidence" :key="key">
          <dt>{{ key }}</dt>
          <dd class="num">{{ value }}</dd>
        </template>
      </dl>
    </div>

    <footer v-if="finding.sourceRef" class="finding__source">
      <span class="finding__source-label">来源</span>
      <code>{{ finding.sourceRef }}</code>
    </footer>
  </article>
</template>

<style scoped>
.finding {
  border: 1px solid var(--line);
  border-left: 2px solid var(--line-strong);
  border-radius: var(--radius);
  padding: var(--space-3);
  background: var(--surface);
}

.finding__head {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
  margin-bottom: var(--space-1);
}

.finding__layer {
  font-family: var(--font-mono);
  font-size: var(--text-xs);
  font-weight: 700;
  color: var(--ink);
  background: var(--surface-sunk);
  border: 1px solid var(--line);
  padding: 0 4px;
  border-radius: var(--radius-sm);
}

.finding__layer-name {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  letter-spacing: 0.02em;
}

.finding__statement {
  font-size: var(--text-base);
  line-height: 1.6;
}

.finding__toggle {
  margin-top: var(--space-2);
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: none;
  padding: 0;
  color: var(--accent);
  font-size: var(--text-sm);
}

.finding__toggle:hover {
  text-decoration: underline;
}

.finding__caret {
  display: inline-block;
  transition: transform var(--duration-fast) var(--ease-out);
  font-size: 10px;
}

.finding__caret--open {
  transform: rotate(90deg);
}

.evidence {
  display: grid;
  grid-template-columns: max-content 1fr;
  gap: 2px var(--space-3);
  margin: var(--space-2) 0 0;
  padding: var(--space-2) var(--space-3);
  background: var(--surface-sunk);
  border-radius: var(--radius-sm);
  font-size: var(--text-sm);
}

.evidence dt {
  color: var(--ink-faint);
}

.evidence dd {
  margin: 0;
  color: var(--ink);
}

.finding__source {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
  margin-top: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.finding__source-label {
  flex-shrink: 0;
}

.finding__source code {
  background: none;
  padding: 0;
  word-break: break-all;
}
</style>
