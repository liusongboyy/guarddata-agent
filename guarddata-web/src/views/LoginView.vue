<script setup lang="ts">
/**
 * 登录页。
 *
 * 生产：跳网关的 OAuth2 授权码流程（由网关跳到 IAM 登录页）。
 * 开发：网关提供 /login 端点，直接建立会话（仅 dev profile）。
 *
 * 前端不做密码表单——**凭据只在 IAM 里输入**。在这里放一个密码框
 * 意味着前端要接触明文密码，而那是完全没有必要的暴露面。
 */
import { useRoute } from 'vue-router'
import { login } from '../composables/useSession'

const route = useRoute()
const redirect = typeof route.query.redirect === 'string'
  ? route.query.redirect
  : '/incidents'
</script>

<template>
  <div class="login">
    <div class="card">
      <h1 class="card__title">数据质量 Agent</h1>
      <p class="card__desc">
        登录后可以查看数据质量事件、配置检查与数据源。
      </p>

      <button class="btn" @click="login(redirect)">登录</button>

      <p class="card__note">
        凭据在身份服务里输入，本站不接触密码。
      </p>
    </div>
  </div>
</template>

<style scoped>
.login {
  min-height: 100%;
  display: grid;
  place-items: center;
  padding: var(--sp-6);
}

.card {
  width: min(380px, 100%);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
  padding: var(--sp-6);
  text-align: center;
}

.card__title {
  font-size: var(--text-lg);
  margin-bottom: var(--sp-2);
}

.card__desc {
  font-size: var(--text-sm);
  color: var(--ink-soft);
  margin-bottom: var(--sp-5);
  line-height: 1.6;
}

.btn {
  width: 100%;
  border: 1px solid var(--ink);
  background: var(--ink);
  color: var(--paper);
  padding: 7px 12px;
  border-radius: 2px;
  font-size: var(--text-base);
  font-weight: 550;
}

.btn:hover {
  background: var(--ink-soft);
  border-color: var(--ink-soft);
}

.card__note {
  margin-top: var(--sp-4);
  font-size: var(--text-xs);
  color: var(--ink-faint);
}
</style>
