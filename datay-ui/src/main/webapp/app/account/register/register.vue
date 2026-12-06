<template>
  <auth-layout wide>
    <header class="register-header">
      <h1 id="register-title" class="register-title" data-cy="registerTitle">创建账号</h1>
      <p class="register-subtitle">填写以下信息，创建您的 DataY 平台账号</p>
    </header>

    <el-alert v-if="success" type="success" :closable="false" show-icon class="register-alert" title="注册成功！请检查您的邮箱。" />
    <el-alert v-if="error" type="error" :closable="false" show-icon class="register-alert" title="注册失败！请稍后再试。" />
    <el-alert
      v-if="errorUserExists"
      type="error"
      :closable="false"
      show-icon
      class="register-alert"
      title="账号已被注册！请选择其它账号。"
    />
    <el-alert
      v-if="errorEmailExists"
      type="error"
      :closable="false"
      show-icon
      class="register-alert"
      title="邮件已经被注册！请选择其它邮件。"
    />

    <form id="register-form" name="registerForm" class="register-form" @submit.prevent="register()" v-if="!success" no-validate>
      <div class="register-field">
        <label class="register-label" for="username">账号</label>
        <input
          type="text"
          class="register-input"
          :class="{ 'is-invalid': v$.registerAccount.login.$invalid && v$.registerAccount.login.$anyDirty }"
          v-model="v$.registerAccount.login.$model"
          id="username"
          name="login"
          autocomplete="username"
          required
          minlength="1"
          maxlength="50"
          pattern="^[a-zA-Z0-9!#$&'*+=?^_`{|}~.-]+@?[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*$"
          placeholder="请输入账号"
          data-cy="username"
        />
        <div class="register-errors" v-if="v$.registerAccount.login.$anyDirty && v$.registerAccount.login.$invalid">
          <small class="register-error" v-if="!v$.registerAccount.login.required">您的账号是必填项。</small>
          <small class="register-error" v-if="!v$.registerAccount.login.minLength">您的账号长度至少要有 1 个字符。</small>
          <small class="register-error" v-if="!v$.registerAccount.login.maxLength">您的账号长度不能超过 50 个字符。</small>
          <small class="register-error" v-if="!v$.registerAccount.login.pattern">账号格式不正确。</small>
        </div>
      </div>

      <div class="register-field">
        <label class="register-label" for="email">电子邮件</label>
        <input
          type="email"
          class="register-input"
          :class="{ 'is-invalid': v$.registerAccount.email.$invalid && v$.registerAccount.email.$anyDirty }"
          id="email"
          name="email"
          autocomplete="email"
          v-model="v$.registerAccount.email.$model"
          minlength="5"
          maxlength="254"
          email
          required
          placeholder="请输入电子邮件"
          data-cy="email"
        />
        <div class="register-errors" v-if="v$.registerAccount.email.$anyDirty && v$.registerAccount.email.$invalid">
          <small class="register-error" v-if="!v$.registerAccount.email.required">您的电子邮件是必填项。</small>
          <small class="register-error" v-if="!v$.registerAccount.email.email">您的电子邮件格式不正确。</small>
          <small class="register-error" v-if="!v$.registerAccount.email.minLength">您的电子邮件长度至少要有 5 个字符。</small>
          <small class="register-error" v-if="!v$.registerAccount.email.maxLength">您的电子邮件长度不能超过 254 个字符。</small>
        </div>
      </div>

      <div class="register-field">
        <label class="register-label" for="firstPassword">新密码</label>
        <input
          type="password"
          class="register-input"
          :class="{ 'is-invalid': v$.registerAccount.password.$invalid && v$.registerAccount.password.$anyDirty }"
          id="firstPassword"
          name="password"
          autocomplete="new-password"
          v-model="v$.registerAccount.password.$model"
          minlength="4"
          maxlength="50"
          required
          placeholder="请输入新密码"
          data-cy="firstPassword"
        />
        <div class="register-errors" v-if="v$.registerAccount.password.$anyDirty && v$.registerAccount.password.$invalid">
          <small class="register-error" v-if="!v$.registerAccount.password.required">您的密码是必填项。</small>
          <small class="register-error" v-if="!v$.registerAccount.password.minLength">您的密码长度至少要有 4 个字符。</small>
          <small class="register-error" v-if="!v$.registerAccount.password.maxLength">您的密码长度不能超过 50 个字符。</small>
        </div>
      </div>

      <div class="register-field">
        <label class="register-label" for="secondPassword">确认密码</label>
        <input
          type="password"
          class="register-input"
          :class="{ 'is-invalid': v$.confirmPassword.$invalid && v$.confirmPassword.$dirty }"
          id="secondPassword"
          name="confirmPasswordInput"
          autocomplete="new-password"
          v-model="v$.confirmPassword.$model"
          minlength="4"
          maxlength="50"
          required
          placeholder="请再次输入新密码"
          data-cy="secondPassword"
        />
        <div class="register-errors" v-if="v$.confirmPassword.$dirty && v$.confirmPassword.$invalid">
          <small class="register-error" v-if="!v$.confirmPassword.required">您的确认密码是必填项。</small>
          <small class="register-error" v-if="!v$.confirmPassword.minLength">您的确认密码长度至少要有 4 个字符。</small>
          <small class="register-error" v-if="!v$.confirmPassword.maxLength">您的确认密码长度不能超过 50 个字符。</small>
          <small class="register-error" v-if="!v$.confirmPassword.sameAsPassword">您输入的密码和确认密码不匹配。</small>
        </div>
      </div>

      <el-button type="primary" native-type="submit" :disabled="v$.$invalid" data-cy="submit" class="register-submit">注册</el-button>
    </form>

    <p class="register-footer">
      <span>已有账号？</span>
      <a href="javascript:void(0)" @click="showLogin()">返回登录</a>
    </p>
  </auth-layout>
</template>

<script lang="ts" src="./register.component.ts"></script>

<style scoped>
.register-header {
  margin-bottom: 22px;
}

.register-title {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 26px;
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: -0.2px;
}

.register-subtitle {
  margin: 8px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13.5px;
  line-height: 1.6;
}

.register-alert {
  margin-bottom: 14px;
  border-radius: 4px;
}

.register-field {
  margin-bottom: 15px;
}

.register-label {
  display: block;
  margin-bottom: 6px;
  color: var(--el-text-color-regular);
  font-size: 13px;
  font-weight: 500;
  line-height: 1.4;
}

.register-input {
  width: 100%;
  height: 44px;
  padding: 0 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  outline: none;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-primary);
  font-size: 14px;
  transition:
    border-color 0.18s ease,
    background 0.18s ease,
    box-shadow 0.18s ease;
  box-sizing: border-box;
}

.register-input::placeholder {
  color: var(--el-text-color-placeholder);
}

.register-input:hover {
  border-color: var(--el-border-color-hover);
}

.register-input:focus {
  border-color: var(--el-color-primary);
  background: var(--el-bg-color);
  box-shadow: 0 0 0 3px rgba(59, 130, 246, 0.14);
}

.register-input.is-invalid {
  border-color: var(--el-color-danger);
  box-shadow: 0 0 0 3px rgba(220, 38, 38, 0.1);
}

.register-errors {
  display: grid;
  gap: 2px;
  margin-top: 5px;
}

.register-error {
  color: var(--el-color-danger);
  font-size: 12px;
  line-height: 1.5;
}

.register-submit {
  width: 100%;
  height: 44px;
  margin-top: 4px;
  border: none;
  border-radius: 4px;
  background: linear-gradient(135deg, #2563eb 0%, #3b82f6 100%);
  box-shadow: 0 10px 24px rgba(37, 99, 235, 0.24);
  color: #fff;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 0.3px;
}

.register-submit:not(.is-disabled):hover {
  filter: brightness(1.03);
  box-shadow: 0 14px 28px rgba(37, 99, 235, 0.3);
}

.register-submit.is-disabled {
  background: var(--el-color-primary-light-5);
  box-shadow: none;
}

.register-submit.is-disabled:hover {
  filter: none;
  box-shadow: none;
}

.register-footer {
  margin: 20px 0 0;
  padding-top: 16px;
  border-top: 1px solid var(--el-border-color-lighter);
  color: var(--el-text-color-placeholder);
  font-size: 13px;
  text-align: center;
}

.register-footer a {
  margin-left: 4px;
  color: var(--el-color-primary);
  font-weight: 600;
  text-decoration: none;
}

.register-footer a:hover {
  color: var(--el-color-primary-dark-2);
}

@media (max-width: 480px) {
  .register-title {
    font-size: 23px;
  }

  .register-header {
    margin-bottom: 18px;
  }
}
</style>
