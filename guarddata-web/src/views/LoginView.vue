<script setup lang="ts">
/**
 * 登录页。
 *
 * ## 全屏，不套顶栏
 *
 * 未登录的人看到"数据源 / 检查 / 事件"导航会以为自己已经进来了，
 * 点一下又被弹回登录页——那不是"顺便多给了点入口"，是误导。
 * 所以 AppShell 在登录路由下不渲染导航（见 AppShell 的 bare 判断）。
 *
 * ## 为什么没有密码输入框
 *
 * 凭据在身份服务（IAM）里输入。在这个页面放密码框意味着前端要接触
 * 明文密码，而那是完全没有必要的暴露面。这里只做"去登录"这一步。
 */
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import { login } from '../composables/useSession'

const route = useRoute()
const redirect = computed(() =>
  typeof route.query.redirect === 'string' ? route.query.redirect : '/incidents')

const submitting = ref(false)

function go() {
  submitting.value = true
  login(redirect.value)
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

    <!-- 右侧：登录卡片 -->
    <section class="form-side">
      <div class="card login-card">
        <h2 class="login-card__title">登录</h2>
        <p class="login-card__desc">
          账号由身份服务管理。本站不接触密码。
        </p>

        <button
          class="btn btn-primary login-card__btn"
          type="button"
          :disabled="submitting"
          @click="go"
        >
          {{ submitting ? '正在跳转…' : '继续登录' }}
        </button>

        <p class="login-card__foot">
          第一次使用？请联系管理员在身份服务里创建账号。
        </p>
      </div>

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
  width: min(360px, 100%);
  padding: var(--space-6);
}

.login-card__title {
  font-family: var(--font-display);
  font-size: var(--text-lg);
  font-weight: 700;
  margin-bottom: var(--space-2);
}

.login-card__desc {
  font-size: var(--text-sm);
  color: var(--ink-soft);
  line-height: 1.65;
  margin-bottom: var(--space-5);
}

.login-card__btn {
  width: 100%;
  padding: 0.7em 1em;
  font-size: var(--text-base);
}

.login-card__foot {
  margin-top: var(--space-4);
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
