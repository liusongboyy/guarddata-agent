<script setup lang="ts">
/**
 * 登录入口页：**本应用没有登录表单**。
 *
 * ## 为什么删掉表单
 *
 * 身份归 IAM。留一个本应用的登录框会让人以为有两套账号，而密码只在 IAM 一处——
 * 那种"看起来能登、实际登不进去"的输入框是最糟的一种界面。
 *
 * ## 这一页只做一次跳转
 *
 * 进入即跳网关的 `/bff/login`，网关再 302 到 IAM 的授权端点，
 * IAM 自己渲染登录页。回来时带着授权码，网关换到令牌放进会话。
 *
 * ## 用 replace 而不是 assign
 *
 * 这一页是个**空转页**：它没有内容，唯一的作用是触发跳转。
 * 用 assign 会在历史里留一条记录，用户登录后按"后退"就会回到这里，
 * 而它又会立刻再跳一次——表现是"后退键失灵，一直弹回登录"。
 *
 * ## 为什么保留手动按钮
 *
 * 自动跳转被浏览器拦下时（极少见，例如某种隐私扩展），用户还有出路。
 * 没有它就只能手改地址栏。
 */
import { onMounted, ref } from 'vue'
import { loginUrl } from '../composables/useSession'

const failed = ref(false)

onMounted(() => {
  try {
    window.location.replace(loginUrl())
  } catch {
    failed.value = true
  }
})
</script>

<template>
  <div class="login">
    <!-- 左侧：品牌与说明。跳转只有一瞬，但被拦时用户看到的是这一屏 -->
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

    <!-- 右侧：跳转态 -->
    <section class="form-side">
      <div class="card login-card">
        <span class="spinner" aria-hidden="true" />
        <h2 class="login-card__title">正在跳转登录…</h2>
        <p class="login-card__desc">账号由「账号中心」统一管理，稍候会自动进入。</p>

        <p v-if="failed" class="login-card__error" role="alert">
          自动跳转失败，请点击下面的按钮。
        </p>

        <a class="btn btn-primary login-card__btn" :href="loginUrl()">前往登录</a>

        <p class="login-card__foot">密码只保存在账号中心一处。</p>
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
  max-width: 34ch;
  color: var(--ink-soft);
  line-height: 1.7;
}

.points {
  display: grid;
  gap: var(--space-3);
  margin: 0;
  padding: 0;
  list-style: none;
  color: var(--ink-soft);
  font-size: var(--text-sm);
}

.points li {
  display: flex;
  gap: var(--space-3);
  align-items: baseline;
}

.point__num {
  color: var(--ink-faint);
  font-size: var(--text-xs);
}

/* ── 右侧 ── */
.form-side {
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  gap: var(--space-4);
  padding: var(--space-7) clamp(1.5rem, 4vw, 3rem);
}

.login-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-3);
  width: min(400px, 100%);
  padding: var(--space-6) var(--space-5);
  text-align: center;
}

.spinner {
  width: 30px;
  height: 30px;
  border: 3px solid var(--accent-soft);
  border-top-color: var(--ink);
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

.login-card__title {
  font-family: var(--font-display);
  font-size: var(--text-lg);
  font-weight: 750;
}

.login-card__desc {
  color: var(--ink-soft);
  font-size: var(--text-sm);
}

.login-card__error {
  width: 100%;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--off-soft);
  color: var(--ink);
  font-size: var(--text-sm);
  text-align: left;
}

.login-card__btn {
  width: 100%;
  margin-top: var(--space-2);
  text-align: center;
  text-decoration: none;
}

.login-card__foot {
  color: var(--ink-faint);
  font-size: var(--text-xs);
}

.version {
  color: var(--ink-faint);
  font-size: var(--text-xs);
}

/* 尊重减少动态偏好 */
@media (prefers-reduced-motion: reduce) {
  .spinner {
    animation: none;
  }
}
</style>
