<script setup lang="ts">
/**
 * 应用骨架：顶栏（品牌 + 横向导航 + 用户菜单）+ 内容区。
 *
 * ## 与 chatdata-agent 的管理台一致
 *
 * 导航是**顶栏里的一组分段控件**，不是左侧栏：底是 `--surface-sunk`，
 * 当前项是浮起的白色药丸。同一个产品族的两个管理台并排看时不该像两个系统。
 *
 * 左栏那种布局适合 8+ 个入口的深层管理台（chatdata 有 8 个页）。
 * 我们只有 3 个，横排更省空间，也让"事件"这类高频页离视线更近。
 */
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { currentIdentity, currentUser, logout } from '../composables/useSession'
import { visibleNav } from '../router'
import UserMenu from './UserMenu.vue'

const route = useRoute()

/** 登录页不套顶栏——它是全屏的。 */
const bare = computed(() => route.name === 'login')

const activeName = computed(() => {
  // 详情页 (/incidents/1) 应让"事件"高亮，而不是什么都不亮
  const name = route.name as string | undefined
  if (name === 'incident-detail') return 'incidents'
  return name
})

const displayName = computed(() =>
  currentIdentity.value?.displayName || currentUser.value?.name
  || currentUser.value?.subject || '')
const account = computed(() =>
  currentIdentity.value?.username || currentUser.value?.subject || '')

/**
 * 导航按权限过滤。
 *
 * **没有权限的入口不显示**，而不是显示后点了 403。身份还没拿到时
 * 用空权限集——那会隐藏所有需要权限的入口，正是一登录该看到的样子
 * （一闪而过，紧接着 refreshIdentity 会把它填上）。
 */
const navItems = computed(() => visibleNav(currentIdentity.value?.permissions ?? []))
</script>

<template>
  <!-- 登录页是全屏的：不套顶栏。未登录的人看到导航会以为自己已经进来了 -->
  <slot v-if="bare" />
  <div v-else class="shell">
    <header class="topbar">
      <div class="brand">
        <span class="logo" aria-hidden="true">质</span>
        <span class="wordmark">数据质量</span>
        <span class="brand-meta mono">GUARD</span>
      </div>

      <nav class="nav" aria-label="主导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.name"
          :to="{ name: item.name }"
          class="nav-item"
          :class="{ 'nav-item-active': activeName === item.name }"
        >
          {{ item.label }}
        </RouterLink>
      </nav>

      <div class="topbar-spacer" />

      <UserMenu
        v-if="currentUser"
        :name="displayName"
        :username="account"
        @logout="logout"
      />
    </header>

    <main class="main">
      <slot />
    </main>
  </div>
</template>

<style scoped>
.shell {
  min-height: 100dvh;
  display: grid;
  grid-template-rows: auto 1fr;
}

.topbar {
  display: flex;
  align-items: center;
  gap: var(--space-5);
  padding: 0 32px;
  height: 68px;
  background: color-mix(in srgb, var(--surface) 82%, transparent);
  backdrop-filter: blur(14px);
  border-bottom: 1px solid var(--line);
  position: sticky;
  top: 0;
  z-index: 10;
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
}

.logo {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 31px;
  height: 31px;
  border-radius: 9px;
  background: var(--gradient-accent);
  color: #fff;
  font-size: 13px;
  font-weight: 800;
}

.wordmark {
  font-family: var(--font-display);
  font-size: var(--text-base);
  font-weight: 750;
  letter-spacing: 0.04em;
  color: var(--ink);
}

.brand-meta {
  margin-left: var(--space-1);
  font-size: 9px;
  letter-spacing: 0.16em;
  color: var(--ink-faint);
}

/* 导航是一组分段控件，不是页眉下划线——当前项靠"浮起的白药丸"表达 */
.nav {
  display: flex;
  gap: 4px;
  padding: 4px;
  border-radius: 11px;
  background: var(--surface-sunk);
  overflow-x: auto;
}

.nav-item {
  display: inline-flex;
  align-items: center;
  padding: 7px 15px;
  border-radius: 8px;
  font-size: 12.5px;
  font-weight: 550;
  color: var(--ink-soft);
  text-decoration: none;
  white-space: nowrap;
  transition:
    color var(--duration-fast) var(--ease-out),
    background-color var(--duration-fast) var(--ease-out),
    box-shadow var(--duration-fast) var(--ease-out);
}

.nav-item:hover {
  color: var(--ink);
  text-decoration: none;
}

.nav-item-active {
  background: var(--surface);
  color: var(--accent-deep);
  font-weight: 650;
  box-shadow: var(--shadow-sm);
}

.topbar-spacer {
  flex: 1;
}

.main {
  padding: var(--space-5) 32px var(--space-7);
  min-width: 0;
}
</style>
