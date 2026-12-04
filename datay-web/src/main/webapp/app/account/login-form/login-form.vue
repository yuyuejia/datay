<template>
  <div class="login-form">
    <el-alert show-icon :closable="false" data-cy="loginError" type="error" v-if="authenticationError"
      ><strong>登录失败!</strong> 请检查您的登录信息, 并重试一次.</el-alert
    >
    <el-form label-position="top" @submit.prevent="doLogin()">
      <el-form-item label="账号">
        <el-input
          id="username"
          type="text"
          name="username"
          autofocus
          autocomplete="username"
          placeholder="请输入账号"
          v-model="login"
          data-cy="username"
        >
          <template #prefix>
            <svg
              class="field-icon"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.7"
              stroke-linecap="round"
              aria-hidden="true"
            >
              <circle cx="12" cy="8" r="3.5" />
              <path d="M5 20c0-3.6 3.1-6 7-6s7 2.4 7 6" />
            </svg>
          </template>
        </el-input>
      </el-form-item>
      <el-form-item label="密码">
        <el-input
          id="password"
          type="password"
          name="password"
          autocomplete="current-password"
          placeholder="请输入密码"
          show-password
          v-model="password"
          data-cy="password"
        >
          <template #prefix>
            <svg
              class="field-icon"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="1.7"
              stroke-linecap="round"
              aria-hidden="true"
            >
              <rect x="5" y="10.5" width="14" height="9.5" rx="2.2" />
              <path d="M8.5 10.5V8a3.5 3.5 0 0 1 7 0v2.5" />
            </svg>
          </template>
        </el-input>
      </el-form-item>
      <div class="login-options">
        <el-checkbox id="rememberMe" name="rememberMe" v-model="rememberMe">
          <span>自动登录</span>
        </el-checkbox>
        <router-link class="login-forgot" :to="'/account/reset/request'" data-cy="forgetYourPasswordSelector">忘记密码？</router-link>
      </div>
      <el-button data-cy="submit" native-type="submit" type="primary" class="login-submit">登录</el-button>
    </el-form>
    <p class="login-register">还没有账号？<router-link to="/register">注册新账号</router-link></p>
  </div>
</template>

<script lang="ts" src="./login-form.component.ts"></script>

<style scoped>
.login-form {
  width: 100%;
}

.login-form :deep(.el-alert) {
  margin-bottom: 18px;
  padding: 10px 12px;
  border-radius: 4px;
}

.login-form :deep(.el-alert__title) {
  font-size: 13px;
  line-height: 1.5;
}

.login-form :deep(.el-form-item) {
  margin-bottom: 18px;
}

.login-form :deep(.el-form-item__label) {
  margin-bottom: 7px;
  padding: 0;
  color: #334155;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.4;
}

.login-form :deep(.el-input__wrapper) {
  min-height: 46px;
  padding: 0 13px;
  border-radius: 4px;
  background: #f8fafc;
  box-shadow: 0 0 0 1px #e2e8f0 inset;
  transition:
    background 0.18s ease,
    box-shadow 0.18s ease;
}

.login-form :deep(.el-input__wrapper:hover) {
  box-shadow: 0 0 0 1px #cbd5e1 inset;
}

.login-form :deep(.el-input__wrapper.is-focus) {
  background: #fff;
  box-shadow:
    0 0 0 1px #3b82f6 inset,
    0 0 0 3px rgba(59, 130, 246, 0.14);
}

.login-form :deep(.el-input__inner) {
  height: 44px;
  color: #0f172a;
  font-size: 14px;
}

.login-form :deep(.el-input__inner::placeholder) {
  color: #94a3b8;
}

.login-form :deep(.el-input__inner:-webkit-autofill) {
  -webkit-text-fill-color: #0f172a;
  box-shadow: 0 0 0 1000px #f8fafc inset;
  transition: background-color 9999s ease-out;
}

.login-form :deep(.el-input__prefix) {
  margin-right: 8px;
  color: #94a3b8;
}

.login-form :deep(.el-input__wrapper.is-focus .el-input__prefix) {
  color: #3b82f6;
}

.login-form :deep(.el-input__suffix) {
  color: #94a3b8;
}

.field-icon {
  display: block;
  width: 16px;
  height: 16px;
}

.login-options {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 2px 0 20px;
}

.login-form :deep(.el-checkbox__label) {
  color: #64748b;
  font-size: 13px;
}

.login-form :deep(.el-checkbox__inner) {
  border-color: #cbd5e1;
  border-radius: 4px;
}

.login-forgot {
  color: #3b82f6;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.2;
  text-decoration: none;
}

.login-forgot:hover {
  color: #2563eb;
}

.login-submit {
  width: 100%;
  height: 46px;
  border: none;
  border-radius: 4px;
  background: linear-gradient(135deg, #2563eb 0%, #3b82f6 100%);
  box-shadow: 0 10px 24px rgba(37, 99, 235, 0.24);
  color: #fff;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.3px;
  transition:
    transform 0.18s ease,
    box-shadow 0.18s ease,
    filter 0.18s ease;
}

.login-submit:hover {
  filter: brightness(1.03);
  transform: translateY(-1px);
  box-shadow: 0 14px 28px rgba(37, 99, 235, 0.3);
}

.login-submit:active {
  transform: translateY(0);
  box-shadow: 0 6px 16px rgba(37, 99, 235, 0.22);
}

.login-register {
  margin: 20px 0 0;
  color: #94a3b8;
  font-size: 13px;
  text-align: center;
}

.login-register a {
  margin-left: 4px;
  color: #3b82f6;
  font-weight: 600;
  text-decoration: none;
}

.login-register a:hover {
  color: #2563eb;
}

.login-forgot:focus-visible,
.login-register a:focus-visible {
  border-radius: 4px;
  outline: 2px solid rgba(59, 130, 246, 0.35);
  outline-offset: 2px;
}
</style>
