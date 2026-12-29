<template>
  <auth-layout wide>
    <header class="auth-header">
      <h1 class="auth-title" data-cy="resetPasswordTitle">找回密码</h1>
      <p class="auth-subtitle">输入注册时使用的邮箱，我们将发送重置密码链接到您的邮箱</p>
    </header>

    <el-alert
      v-if="error"
      type="error"
      show-icon
      :closable="false"
      class="auth-alert"
      title="发送失败！"
      description="暂时无法发送重置密码邮件，请稍后重试。"
      data-cy="resetPasswordError"
    />

    <el-alert
      v-if="success"
      type="success"
      show-icon
      :closable="false"
      class="auth-alert"
      title="重置密码邮件已发送"
      description="请检查您的邮箱，重置链接 24 小时内有效。"
      data-cy="resetPasswordSuccess"
    />

    <form v-if="!success" name="resetPasswordInitForm" class="auth-form" @submit.prevent="requestReset()">
      <div class="auth-field">
        <label class="auth-label" for="email">电子邮件</label>
        <input
          type="email"
          class="auth-input"
          :class="{ 'is-invalid': v$.resetAccount.email.$invalid && v$.resetAccount.email.$anyDirty }"
          id="email"
          name="email"
          autocomplete="email"
          autofocus
          v-model="v$.resetAccount.email.$model"
          minlength="5"
          maxlength="254"
          email
          required
          placeholder="请输入电子邮件"
          data-cy="emailResetPassword"
        />
        <div class="auth-errors" v-if="v$.resetAccount.email.$anyDirty && v$.resetAccount.email.$invalid">
          <small class="auth-error" v-if="!v$.resetAccount.email.required">您的电子邮件是必填项。</small>
          <small class="auth-error" v-if="!v$.resetAccount.email.email">您的电子邮件格式不正确。</small>
          <small class="auth-error" v-if="!v$.resetAccount.email.minLength">您的电子邮件长度至少要有 5 个字符。</small>
          <small class="auth-error" v-if="!v$.resetAccount.email.maxLength">您的电子邮件长度不能超过 254 个字符。</small>
        </div>
      </div>

      <el-button
        type="primary"
        native-type="submit"
        :disabled="v$.resetAccount.$invalid || isSubmitting"
        :loading="isSubmitting"
        data-cy="submit"
        class="auth-submit"
        >发送重置链接</el-button
      >
    </form>

    <div v-if="success" class="auth-actions">
      <el-button
        type="primary"
        :loading="isSubmitting"
        :disabled="isSubmitting"
        data-cy="resendResetEmail"
        class="auth-submit"
        @click="requestReset()"
        >重新发送邮件</el-button
      >
    </div>

    <p class="auth-footer">
      <span>想起密码了？</span>
      <router-link :to="{ name: 'Login' }">返回登录</router-link>
    </p>
  </auth-layout>
</template>

<script lang="ts" src="./reset-password-init.component.ts"></script>

<style scoped src="../../auth/auth-form.css"></style>
