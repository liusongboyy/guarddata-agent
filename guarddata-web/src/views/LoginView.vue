<script setup lang="ts">
/**
 * 登录页。
 *
 * ## 全屏，不套顶栏
 *
 * 未登录的人看到"数据源 / 检查 / 事件"导航会以为自己已经进来了，
 * 点一下又被弹回登录页——那不是"顺便多给点入口"，是误导。
 * 所以 AppShell 在登录路由下不渲染导航（见 AppShell 的 bare 判断）。
 *
 * ## 密码只在这一个请求里出现
 *
 * 表单把账号密码 POST 到网关的 `/bff/login`，网关转给 IAM 校验。
 * 成功后拿到的是 HttpOnly Cookie 里的不透明令牌——**前端读不到它**。
 * 密码不落地：不进 localStorage、不进 URL、不进日志。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { login } from '../composables/useSession'

const route = useRoute()
const router = useRouter()

const redirect = computed(() =>
  typeof route.query.redirect === 'string' ? route.query.redirect : '/incidents')

const form = reactive({ username: '', password: '' })
const busy = ref(false)
const error = ref('')
const showPassword = ref(false)

const canSubmit = computed(() =>
  form.username.trim() !== '' && form.password !== '' && !busy.value)

onMounted(() => {
  // 焦点直接落在账号框：登录页只有一件事可做，不该让人先找
  document.querySelector<HTMLInputElement>('#login-username')?.focus()
})

async function submit() {
  if (!canSubmit.value) return
  busy.value = true
  error.value = ''
  try {
    await login(form.username.trim(), form.password)
    // 登录成功后回到原页面。用 replace 而不是 push：
    // 登录页不该留在浏览历史里，否则"后退"会回到一个已经登录的登录页
    await router.replace(redirect.value)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '登录失败'
    form.password = ''
    document.querySelector<HTMLInputElement>('#login-password')?.focus()
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="login">
    <!-- 左侧：品牌与说明 -->
    <section class="brand-side">
      <div class="brand">
        <span class="logo" aria-hidden="true">质</span>
        <span class="wordmark">数据质量</span>
      </div>

      <h1 class="headline">
        出问题了吗<br />
        哪里出了问题<br />
        为什么
      </h1>

      <p class="lede">
        用数据自身的历史判断今天是否异常。判定 100% 确定性，
        归因先收敛候选再让模型措辞。
      </p>

      <ul class="points">
        <li>
          <span class="point__num mono">01</span>
          <span>接入即开始积累基线，不需要先写一堆规则</span>
        </li>
        <li>
          <span class="point__num mono">02</span>
          <span>异常给到「哪一列、哪个切片、从哪天起」</span>
        </li>
        <li>
          <span class="point__num mono">03</span>
          <span>证据不足时明说，不编一个听起来对的理由</span>
        </li>
      </ul>
    </section>

    <!-- 右侧：登录表单 -->
    <section class="form-side">
      <form class="card login-card" @submit.prevent="submit">
        <h2 class="login-card__title">登录</h2>
        <p class="login-card__desc">使用你的数据质量平台账号。</p>

        <p v-if="error" class="login-card__error" role="alert">{{ error }}</p>

        <label class="field">
          <span class="label" for="login-username">账号</span>
          <input
            id="login-username"
            v-model="form.username"
            class="input"
            autocomplete="username"
            autocapitalize="none"
            spellcheck="false"
            :disabled="busy"
            placeholder="用户名"
          />
        </label>

        <label class="field">
          <span class="label" for="login-password">密码</span>
          <span class="password">
            <input
              id="login-password"
              v-model="form.password"
              class="input"
              :type="showPassword ? 'text' : 'password'"
              autocomplete="current-password"
              :disabled="busy"
              placeholder="密码"
            />
            <button
              type="button"
              class="password__toggle"
              :aria-label="showPassword ? '隐藏密码' : '显示密码'"
              :aria-pressed="showPassword"
              @click="showPassword = !showPassword"
            >
              {{ showPassword ? '隐藏' : '显示' }}
            </button>
          </span>
        </label>

        <button
          class="btn btn-primary login-card__btn"
          type="submit"
          :disabled="!canSubmit"
        >
          {{ busy ? '登录中…' : '登录' }}
        </button>

        <p class="login-card__foot">
          账号由管理员在身份服务里创建。忘记密码请联系管理员重置。
        </p>
      </form>

      <p class="version mono">guarddata · M4</p>
    </section>
  </div>
</template>

<style scoped>
.login {
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(340px, 0.85fr);
  min-height: 100dvh;
  background: var(--paper);
}

@media (max-width: 900px) {
  .login {
    grid-template-columns: 1fr;
  }
  .brand-side {
    display: none;
  }
}

/* ── 左侧 ── */
.brand-side {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: var(--space-5);
  padding: var(--space-7) clamp(2rem, 6vw, 5rem);
  border-right: 1px solid var(--line);
  background:
    radial-gradient(circle at 12% 18%, var(--accent-soft), transparent 42%),
    var(--paper);
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
}

.logo {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: var(--gradient-accent);
  color: #fff;
  font-size: 14px;
  font-weight: 800;
}

.wordmark {
  font-family: var(--font-display);
  font-size: var(--text-base);
  font-weight: 750;
  letter-spacing: 0.04em;
}

.headline {
  font-family: var(--font-display);
  font-size: clamp(1.9rem, 1rem + 3.4vw, 3.1rem);
  font-weight: 750;
  letter-spacing: -0.03em;
  line-height: 1.16;
}

.lede {
  max-width: 42ch;
  font-size: var(--text-base);
  line-height: 1.7;
  color: var(--ink-soft);
}

.points {
  list-style: none;
  margin: var(--space-3) 0 0;
  padding: 0;
  display: grid;
  gap: var(--space-3);
  max-width: 46ch;
}

.points li {
  display: flex;
  gap: var(--space-3);
  align-items: baseline;
  font-size: var(--text-sm);
  line-height: 1.65;
  color: var(--ink-soft);
}

.point__num {
  flex: none;
  font-size: var(--text-xs);
  font-weight: 700;
  color: var(--ink-faint);
  letter-spacing: 0.08em;
}

/* ── 右侧 ── */
.form-side {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--space-4);
  padding: var(--space-6) var(--space-5);
}

.login-card {
  width: min(364px, 100%);
  padding: var(--space-6);
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.login-card__title {
  font-family: var(--font-display);
  font-size: var(--text-lg);
  font-weight: 700;
}

.login-card__desc {
  font-size: var(--text-sm);
  color: var(--ink-soft);
  margin-top: calc(-1 * var(--space-2));
  margin-bottom: var(--space-1);
}

.login-card__error {
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--danger-soft);
  color: var(--danger-ink);
  font-size: var(--text-sm);
}

.field {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.label {
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-soft);
}

/* 密码框与"显示"按钮叠在一起：按钮定位在右侧内边距上 */
.password {
  position: relative;
  display: block;
}

.password .input {
  padding-right: 58px;
}

.password__toggle {
  position: absolute;
  top: 50%;
  right: 6px;
  transform: translateY(-50%);
  padding: 2px 8px;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-faint);
  font-size: var(--text-xs);
}

.password__toggle:hover {
  background: var(--surface-sunk);
  color: var(--ink-soft);
}

.login-card__btn {
  width: 100%;
  padding: 0.7em 1em;
  font-size: var(--text-base);
  margin-top: var(--space-1);
}

.login-card__foot {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  line-height: 1.6;
}

.version {
  font-size: 10px;
  letter-spacing: 0.12em;
  color: var(--ink-faint);
}
</style>
