<script setup lang="ts">
/**
 * 弹窗。
 *
 * ## 为什么检查表单改成弹窗
 *
 * 内联在页面里时，它会插在工具栏与卡片列表之间把列表顶下去——
 * 保存完页面跳一下，而人在填表时看不到自己要对照的那几条检查。
 *
 * 弹窗把"正在编辑"与"已有列表"分成两层，列表保留在背景里，
 * 需要对照时能看一眼。
 *
 * ## 关掉的四种方式
 *
 * 点遮罩、按 Esc、点取消、点右上 ×。
 * 只支持前两种的话，人会去找一个看得见的关闭按钮；只有按钮的话，
 * 已经形成肌肉记忆的 Esc 会失效。
 *
 * ## 焦点
 *
 * 打开时把焦点移进弹窗——否则键盘用户在背景页面上继续 Tab，
 * 而遮罩挡住了那些控件。
 */
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

const props = withDefaults(defineProps<{
  open: boolean
  title?: string
  /** 最大宽度。表单类默认 760px，确认类可以窄一些 */
  maxWidth?: string
  /** 点遮罩是否关闭。表单有未保存内容时可置 false，防误关 */
  closable?: boolean
}>(), {
  maxWidth: '760px',
  closable: true,
})

const emit = defineEmits<{ close: [] }>()

const root = ref<HTMLElement | null>(null)

function close() {
  if (props.closable) emit('close')
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape' && props.open) {
    close()
  }
}

// **锁定背景滚动**：弹窗在滚动时背景跟着滚，会让人失去"这是一层浮层"的感觉
watch(() => props.open, (v) => {
  document.body.style.overflow = v ? 'hidden' : ''
  if (v) {
    // 等 DOM 渲染后再移焦点
    requestAnimationFrame(() => {
      const first = root.value?.querySelector<HTMLElement>(
        'input:not([disabled]), select:not([disabled]), textarea:not([disabled]), button')
      first?.focus()
    })
  }
}, { immediate: true })

onMounted(() => document.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => {
  document.removeEventListener('keydown', onKeydown)
  document.body.style.overflow = ''
})
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      class="modal-mask"
      @click.self="close"
    >
      <div
        ref="root"
        class="modal"
        role="dialog"
        aria-modal="true"
        :aria-label="title"
        :style="{ maxWidth }"
      >
        <header v-if="title || $slots.header" class="modal__head">
          <slot name="header">
            <h2 class="modal__title">{{ title }}</h2>
          </slot>
          <button
            type="button"
            class="modal__close"
            aria-label="关闭"
            @click="close"
          >×</button>
        </header>

        <div class="modal__body">
          <slot />
        </div>

        <footer v-if="$slots.footer" class="modal__foot">
          <slot name="footer" />
        </footer>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.modal-mask {
  position: fixed;
  inset: 0;
  z-index: 50;
  display: grid;
  place-items: center;
  padding: var(--space-5);
  background: rgba(0, 0, 0, 0.32);
  backdrop-filter: blur(4px);
}

.modal {
  position: relative;
  width: 100%;
  max-height: 88dvh;
  display: flex;
  flex-direction: column;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-lg);
  overflow: hidden;
}

.modal__head {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-4) var(--space-5);
  border-bottom: 1px solid var(--line);
  flex: none;
}

.modal__title {
  font-family: var(--font-display);
  font-size: var(--text-lg);
  font-weight: 700;
  letter-spacing: -0.01em;
}

.modal__close {
  margin-left: auto;
  width: 28px;
  height: 28px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-faint);
  font-size: 20px;
  line-height: 1;
  cursor: pointer;
}

.modal__close:hover {
  background: var(--surface-sunk);
  color: var(--ink);
}

/* 主体滚动，头尾固定——表单长的时候标题与按钮都该一直可见 */
.modal__body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: var(--space-5);
}

.modal__foot {
  flex: none;
  padding: var(--space-3) var(--space-5);
  border-top: 1px solid var(--line);
  background: var(--surface-sunk);
}

@media (max-width: 640px) {
  .modal-mask {
    padding: var(--space-3);
  }

  .modal {
    max-height: 92dvh;
  }

  .modal__body {
    padding: var(--space-4);
  }
}
</style>
