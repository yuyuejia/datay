<template>
  <auth-layout>
    <header class="login-card-header">
      <h1 class="login-title" data-cy="loginTitle">登录 DataY</h1>
      <p class="login-subtitle">使用您的平台账号，继续探索数据价值</p>
    </header>

    <login-form />

    <p class="login-card-footer">© {{ year }} DataY · 轻量数据平台</p>
  </auth-layout>
</template>

<script lang="ts" src="./login.component.ts"></script>

<style scoped>
.login-card-header {
  margin-bottom: 26px;
}

.login-title {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 26px;
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: -0.2px;
}

.login-subtitle {
  margin: 8px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13.5px;
  line-height: 1.6;
}

.login-card-footer {
  margin: 24px 0 0;
  padding-top: 18px;
  border-top: 1px solid var(--el-border-color-lighter);
  color: var(--el-text-color-placeholder);
  font-size: 11px;
  text-align: center;
  letter-spacing: 0.02em;
}

@media (max-width: 480px) {
  .login-title {
    font-size: 23px;
  }

  .login-card-header {
    margin-bottom: 22px;
  }

  .login-card-footer {
    margin-top: 20px;
    padding-top: 16px;
  }
}
</style>
