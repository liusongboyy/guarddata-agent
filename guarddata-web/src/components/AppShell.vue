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
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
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

/**
 * 窄屏抽屉。
 *
 * 顶栏在手机上放不下「品牌 + 4 个导航项 + 去账号中心 + 用户菜单」，
 * 硬挤的结果是每项缩成一两个字。与 iam-platform 的管理台同一做法。
 */
const menuOpen = ref(false)

// 切路由时把抽屉与用户下拉都关掉：不关的话页面换了浮层还盖着
watch(() => route.fullPath, () => {
  menuOpen.value = false
})

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') menuOpen.value = false
}

onMounted(() => document.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown))

/**
 * 角色标注。显示在用户菜单里，与 iam-platform 一致。
 *
 * 只翻常见的那几个：翻不出来的原样显示，总比显示一个猜的强。
 */
const ROLE_LABELS: Record<string, string> = {
  super_admin: '超级管理员',
}

const roleLabel = computed(() => {
  const roles = currentIdentity.value?.roles ?? []
  if (roles.length === 0) return ''
  const first = roles[0]!
  return ROLE_LABELS[first] ?? first
})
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

      <!-- 窄屏才出现：导航收进抽屉 -->
      <button
        class="menu-toggle"
        type="button"
        :aria-expanded="menuOpen"
        aria-controls="main-nav"
        aria-label="导航菜单"
        @click="menuOpen = !menuOpen"
      >
        <span class="menu-bar" :class="{ 'menu-bar-open': menuOpen }" />
      </button>

      <nav
        id="main-nav"
        class="nav"
        :class="{ 'nav-open': menuOpen }"
        aria-label="主导航"
        @click="menuOpen = false"
      >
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

      <!--
        「去账号中心」放在导航右侧、用户菜单之前。
        与 iam-platform 的「去问数」同一位置、同一语义：
        告诉人「这里不是唯一的入口，账号与权限在那边管」。
      -->
      <a class="iam-link" href="/iam/app/">账号中心</a>

      <UserMenu
        v-if="currentUser"
        :name="displayName"
        :username="account"
        :meta="roleLabel"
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
  gap: var(--space-4);
  padding: 0 var(--space-5);
  /*
   * min-height 而不是 height：合并后的导航项在窄屏放不下一行，
   * 固定高度会让第二行溢出到内容区。
   */
  min-height: 68px;
  flex-wrap: wrap;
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


.main {
  padding: var(--space-5) 32px var(--space-7);
  min-width: 0;
}


/* ── 去账号中心 ── */
.iam-link {
  margin-left: auto;
  font-size: var(--text-sm);
  color: var(--ink-soft);
  text-decoration: none;
  white-space: nowrap;
}

.iam-link:hover {
  color: var(--accent-deep);
}

/* ── 菜单按钮：桌面隐藏，窄屏才出现 ── */
.menu-toggle {
  display: none;
  margin-left: auto;
  width: 38px;
  height: 38px;
  padding: 0;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  background: var(--surface);
  cursor: pointer;
  position: relative;
}

.menu-bar,
.menu-bar::before,
.menu-bar::after {
  position: absolute;
  left: 50%;
  width: 16px;
  height: 1.5px;
  background: var(--ink);
  border-radius: 1px;
  transform: translateX(-50%);
  transition:
    transform var(--duration-fast) var(--ease-out),
    opacity var(--duration-fast) var(--ease-out);
}

.menu-bar {
  top: 50%;
  margin-top: -0.75px;
}

.menu-bar::before,
.menu-bar::after {
  content: '';
  left: 0;
  transform: none;
}

.menu-bar::before {
  top: -5px;
}

.menu-bar::after {
  top: 5px;
}

/* 展开时变成 X */
.menu-bar-open {
  background: transparent;
}

.menu-bar-open::before {
  transform: translateY(5px) rotate(45deg);
}

.menu-bar-open::after {
  transform: translateY(-5px) rotate(-45deg);
}

/*
 * 窄屏：导航收进抽屉。
 *
 * 与 iam-platform 同一断点（860px）与同一实现：max-height 过渡而不是
 * display:none，否则没有动画；抽屉里必须关掉 flex-wrap，
 * 不关的话纵向列表会并排成两栏（实测踩到）。
 */
@media (max-width: 860px) {
  .topbar {
    padding: 0 var(--space-4);
    gap: var(--space-3);
  }

  .menu-toggle {
    display: block;
  }

  .nav {
    position: absolute;
    top: 100%;
    left: 0;
    right: 0;
    flex-direction: column;
    flex-wrap: nowrap;
    align-items: stretch;
    gap: 2px;
    padding: var(--space-2);
    border-radius: 0;
    border-bottom: 1px solid var(--line);
    background: var(--surface);
    box-shadow: 0 12px 24px -12px rgba(0, 0, 0, 0.18);
    max-height: 0;
    overflow: hidden;
    opacity: 0;
    pointer-events: none;
    transition:
      max-height var(--duration) var(--ease-out),
      opacity var(--duration-fast) var(--ease-out);
  }

  .nav-open {
    max-height: min(80dvh, 900px);
    overflow-y: auto;
    opacity: 1;
    pointer-events: auto;
  }

  .nav-item {
    padding: 11px 14px;
    border-radius: var(--radius);
  }

  .nav-item-active {
    box-shadow: none;
    background: var(--accent-soft);
  }

  /* 「账号中心」在抽屉里进不去——它是外链，窄屏时挪到导航最前 */
  .iam-link {
    display: none;
  }

  .main {
    padding: var(--space-5) var(--space-4) var(--space-6);
  }
}

/* 手机：再收紧一点 */
@media (max-width: 520px) {
  .wordmark {
    font-size: 14px;
  }

  .main {
    padding: var(--space-4) var(--space-3) var(--space-5);
  }
}
</style>
