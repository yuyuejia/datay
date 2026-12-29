<template>
  <auth-layout wide>
    <header class="auth-header">
      <h1 id="register-title" class="auth-title" data-cy="registerTitle">创建账号</h1>
      <p class="auth-subtitle">填写以下信息，创建您的 DataY 平台账号</p>
    </header>

    <el-alert v-if="success" type="success" :closable="false" show-icon class="auth-alert" title="注册成功！请检查您的邮箱。" />
    <el-alert v-if="error" type="error" :closable="false" show-icon class="auth-alert" title="注册失败！请稍后再试。" />
    <el-alert v-if="errorUserExists" type="error" :closable="false" show-icon class="auth-alert" title="账号已被注册！请选择其它账号。" />
    <el-alert
      v-if="errorEmailExists"
      type="error"
      :closable="false"
      show-icon
      class="auth-alert"
      title="邮件已经被注册！请选择其它邮件。"
    />

    <form id="register-form" name="registerForm" class="auth-form" @submit.prevent="register()" v-if="!success" no-validate>
      <div class="auth-field">
        <label class="auth-label" for="username">账号</label>
        <input
          type="text"
          class="auth-input"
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
        <div class="auth-errors" v-if="v$.registerAccount.login.$anyDirty && v$.registerAccount.login.$invalid">
          <small class="auth-error" v-if="!v$.registerAccount.login.required">您的账号是必填项。</small>
          <small class="auth-error" v-if="!v$.registerAccount.login.minLength">您的账号长度至少要有 1 个字符。</small>
          <small class="auth-error" v-if="!v$.registerAccount.login.maxLength">您的账号长度不能超过 50 个字符。</small>
          <small class="auth-error" v-if="!v$.registerAccount.login.pattern">账号格式不正确。</small>
        </div>
      </div>

      <div class="auth-field">
        <label class="auth-label" for="email">电子邮件</label>
        <input
          type="email"
          class="auth-input"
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
        <div class="auth-errors" v-if="v$.registerAccount.email.$anyDirty && v$.registerAccount.email.$invalid">
          <small class="auth-error" v-if="!v$.registerAccount.email.required">您的电子邮件是必填项。</small>
          <small class="auth-error" v-if="!v$.registerAccount.email.email">您的电子邮件格式不正确。</small>
          <small class="auth-error" v-if="!v$.registerAccount.email.minLength">您的电子邮件长度至少要有 5 个字符。</small>
          <small class="auth-error" v-if="!v$.registerAccount.email.maxLength">您的电子邮件长度不能超过 254 个字符。</small>
        </div>
      </div>

      <div class="auth-field">
        <label class="auth-label" for="firstPassword">新密码</label>
        <input
          type="password"
          class="auth-input"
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
        <div class="auth-errors" v-if="v$.registerAccount.password.$anyDirty && v$.registerAccount.password.$invalid">
          <small class="auth-error" v-if="!v$.registerAccount.password.required">您的密码是必填项。</small>
          <small class="auth-error" v-if="!v$.registerAccount.password.minLength">您的密码长度至少要有 4 个字符。</small>
          <small class="auth-error" v-if="!v$.registerAccount.password.maxLength">您的密码长度不能超过 50 个字符。</small>
        </div>
      </div>

      <div class="auth-field">
        <label class="auth-label" for="secondPassword">确认密码</label>
        <input
          type="password"
          class="auth-input"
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
        <div class="auth-errors" v-if="v$.confirmPassword.$dirty && v$.confirmPassword.$invalid">
          <small class="auth-error" v-if="!v$.confirmPassword.required">您的确认密码是必填项。</small>
          <small class="auth-error" v-if="!v$.confirmPassword.minLength">您的确认密码长度至少要有 4 个字符。</small>
          <small class="auth-error" v-if="!v$.confirmPassword.maxLength">您的确认密码长度不能超过 50 个字符。</small>
          <small class="auth-error" v-if="!v$.confirmPassword.sameAsPassword">您输入的密码和确认密码不匹配。</small>
        </div>
      </div>

      <el-button type="primary" native-type="submit" :disabled="v$.$invalid" data-cy="submit" class="auth-submit">注册</el-button>
    </form>

    <p class="auth-footer">
      <span>已有账号？</span>
      <a href="javascript:void(0)" @click="showLogin()">返回登录</a>
    </p>
  </auth-layout>
</template>

<script lang="ts" src="./register.component.ts"></script>

<style scoped src="../auth/auth-form.css"></style>
