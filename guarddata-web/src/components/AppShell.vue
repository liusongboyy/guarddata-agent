<script setup lang="ts">
/**
 * 应用骨架：顶栏 + 侧边导航 + 内容区。
 *
 * 导航项与路由共用一份清单（见 router.ts），免得"菜单里看得见、点进去 403"。
 */
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { currentUser, logout } from '../composables/useSession'
import { NAV_ITEMS } from '../router'

const route = useRoute()
const activeName = computed(() => route.name as string | undefined)
</script>

<template>
  <div class="shell">
    <header class="shell__top">
      <div class="brand">
        <span class="brand__mark" aria-hidden="true" />
        <span class="brand__name">数据质量</span>
        <span class="brand__sub">guarddata</span>
      </div>
      <div class="shell__spacer" />
      <slot name="top-right" />
      <div v-if="currentUser" class="user">
        <span class="user__name">{{ currentUser.name || currentUser.subject }}</span>
        <button class="user__out" type="button" @click="logout">退出</button>
      </div>
    </header>

    <div class="shell__body">
      <nav class="nav" aria-label="主导航">
        <RouterLink
          v-for="item in NAV_ITEMS"
          :key="item.name"
          :to="{ name: item.name }"
          class="nav__item"
          :class="{ 'nav__item--active': activeName === item.name }"
        >
          <span class="nav__label">{{ item.label }}</span>
          <span v-if="item.hint" class="nav__hint">{{ item.hint }}</span>
        </RouterLink>
      </nav>

      <main class="main">
        <slot />
      </main>
    </div>
  </div>
</template>

<style scoped>
.shell {
  display: flex;
  flex-direction: column;
  height: 100%;
}

.shell__top {
  display: flex;
  align-items: center;
  gap: var(--sp-4);
  height: 52px;
  padding: 0 var(--sp-5);
  border-bottom: 1px solid var(--line);
  background: var(--surface);
  flex-shrink: 0;
}

.brand {
  display: flex;
  align-items: baseline;
  gap: var(--sp-2);
}

/* 标记：一个实心方块 + 一条竖线，暗示"监控刻度"而不是 logo 图形 */
.brand__mark {
  width: 7px;
  height: 7px;
  background: var(--ink);
  align-self: center;
  box-shadow: 0 0 0 3px var(--surface), 0 0 0 4px var(--line);
}

.brand__name {
  font-size: var(--text-md);
  font-weight: 600;
  letter-spacing: -0.01em;
}

.brand__sub {
  font-family: var(--font-mono);
  font-size: var(--text-xs);
  color: var(--ink-faint);
  letter-spacing: 0.02em;
}

.shell__spacer {
  flex: 1;
}

.user {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  font-size: var(--text-sm);
}

.user__name {
  color: var(--ink-soft);
  font-family: var(--font-mono);
  font-size: var(--text-xs);
}

.user__out {
  border: 1px solid var(--line);
  background: transparent;
  color: var(--ink-faint);
  padding: 1px 8px;
  border-radius: 2px;
  font-size: var(--text-xs);
}

.user__out:hover {
  border-color: var(--line-strong);
  color: var(--ink);
}

.shell__body {
  display: flex;
  flex: 1;
  min-height: 0;
}

.nav {
  width: 188px;
  flex-shrink: 0;
  border-right: 1px solid var(--line);
  background: var(--surface);
  padding: var(--sp-3) var(--sp-2);
  overflow-y: auto;
}

.nav__item {
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding: 7px var(--sp-3);
  border-radius: var(--radius);
  color: var(--ink-soft);
  text-decoration: none;
  border-left: 2px solid transparent;
  transition: background var(--dur-fast) var(--ease),
              color var(--dur-fast) var(--ease);
}

.nav__item:hover {
  background: var(--surface-sunk);
  color: var(--ink);
  text-decoration: none;
}

.nav__item--active {
  background: var(--surface-sunk);
  color: var(--ink);
  border-left-color: var(--ink);
  font-weight: 550;
}

.nav__label {
  font-size: var(--text-base);
}

.nav__hint {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  font-weight: 400;
}

.main {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  padding: var(--sp-5) var(--sp-6) var(--sp-8);
}
</style>
