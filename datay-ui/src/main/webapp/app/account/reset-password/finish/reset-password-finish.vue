<template>
  <auth-layout wide>
    <header class="auth-header">
      <h1 class="auth-title" data-cy="resetPasswordTitle">设置新密码</h1>
      <p class="auth-subtitle">请输入并确认您的新密码，重置链接 24 小时内有效</p>
    </header>

    <el-alert
      v-if="keyMissing"
      type="error"
      show-icon
      :closable="false"
      class="auth-alert"
      title="无效的重置密码请求"
      description="重置链接不完整或已失效，请重新申请重置密码。"
      data-cy="resetPasswordKeyMissing"
    />

    <el-alert
      v-if="error"
      type="error"
      show-icon
      :closable="false"
      class="auth-alert"
      title="密码重置失败"
      description="重置链接无效或已过期，请重新申请重置密码。"
      data-cy="resetPasswordError"
    />

    <el-alert
      v-if="success"
      type="success"
      show-icon
      :closable="false"
      class="auth-alert"
      title="密码重置成功"
      description="请使用新密码登录您的账号。"
      data-cy="resetPasswordSuccess"
    />

    <form v-if="!keyMissing && !success" name="resetPasswordFinishForm" class="auth-form" @submit.prevent="finishReset()">
      <div class="auth-field">
        <label class="auth-label" for="newPassword">新密码</label>
        <input
          type="password"
          class="auth-input"
          :class="{ 'is-invalid': v$.resetAccount.newPassword.$invalid && v$.resetAccount.newPassword.$anyDirty }"
          id="newPassword"
          name="newPassword"
          autocomplete="new-password"
          v-model="v$.resetAccount.newPassword.$model"
          minlength="4"
          maxlength="50"
          required
          placeholder="请输入新密码"
          data-cy="resetPassword"
        />
        <div class="auth-errors" v-if="v$.resetAccount.newPassword.$anyDirty && v$.resetAccount.newPassword.$invalid">
          <small class="auth-error" v-if="!v$.resetAccount.newPassword.required">您的新密码是必填项。</small>
          <small class="auth-error" v-if="!v$.resetAccount.newPassword.minLength">您的新密码长度至少要有 4 个字符。</small>
          <small class="auth-error" v-if="!v$.resetAccount.newPassword.maxLength">您的新密码长度不能超过 50 个字符。</small>
        </div>
      </div>

      <div class="auth-field">
        <label class="auth-label" for="confirmPassword">确认新密码</label>
        <input
          type="password"
          class="auth-input"
          :class="{ 'is-invalid': v$.resetAccount.confirmPassword.$invalid && v$.resetAccount.confirmPassword.$anyDirty }"
          id="confirmPassword"
          name="confirmPassword"
          autocomplete="new-password"
          v-model="v$.resetAccount.confirmPassword.$model"
          minlength="4"
          maxlength="50"
          required
          placeholder="请再次输入新密码"
          data-cy="confirmResetPassword"
        />
        <div class="auth-errors" v-if="v$.resetAccount.confirmPassword.$anyDirty && v$.resetAccount.confirmPassword.$invalid">
          <small class="auth-error" v-if="!v$.resetAccount.confirmPassword.required">您的确认密码是必填项。</small>
          <small class="auth-error" v-if="!v$.resetAccount.confirmPassword.minLength">您的确认密码长度至少要有 4 个字符。</small>
          <small class="auth-error" v-if="!v$.resetAccount.confirmPassword.maxLength">您的确认密码长度不能超过 50 个字符。</small>
          <small class="auth-error" v-if="!v$.resetAccount.confirmPassword.sameAsPassword">您输入的密码和确认密码不匹配。</small>
        </div>
      </div>

      <el-button
        type="primary"
        native-type="submit"
        :disabled="v$.resetAccount.$invalid || isSubmitting"
        :loading="isSubmitting"
        data-cy="submit"
        class="auth-submit"
        >保存新密码</el-button
      >
    </form>

    <div v-if="success" class="auth-actions">
      <router-link :to="{ name: 'Login' }" class="auth-link-button" data-cy="loginAfterReset">立即登录</router-link>
    </div>

    <div v-if="keyMissing || error" class="auth-actions">
      <router-link :to="{ name: 'ResetPasswordInit' }" class="auth-link-button" data-cy="requestNewReset">重新申请重置密码</router-link>
    </div>

    <p v-if="!success" class="auth-footer">
      <span>想起密码了？</span>
      <router-link :to="{ name: 'Login' }">返回登录</router-link>
    </p>
  </auth-layout>
</template>

<script lang="ts" src="./reset-password-finish.component.ts"></script>

<style scoped src="../../auth/auth-form.css"></style>
