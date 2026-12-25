<template>
  <div class="settings-page">
    <div class="page-heading">
      <div class="heading-text">
        <h2 id="settings-title">{{ pageTitle }}</h2>
        <p class="page-subtitle">管理账号资料、登录密码与访问令牌</p>
      </div>
    </div>

    <el-tabs v-model="activeTab" class="settings-tabs">
      <el-tab-pane label="基本信息" name="account">
        <el-alert v-if="success" class="settings-alert" type="success" show-icon :closable="false" title="设置保存成功!" />
        <el-alert v-if="error" class="settings-alert" type="error" show-icon :closable="false" title="保存失败，请稍后重试。" />
        <el-alert
          v-if="errorEmailExists"
          class="settings-alert"
          type="error"
          show-icon
          :closable="false"
          title="邮件已经被注册!"
          description="请选择其它邮件."
        />

        <el-card shadow="never" class="settings-card">
          <el-form v-if="settingsAccount" class="settings-form" label-position="top" @submit.prevent="save()">
            <div class="form-row">
              <el-form-item label="名字" :error="fieldError(v$.settingsAccount.firstName, '名字长度为 1 - 50 个字符')">
                <el-input
                  name="firstName"
                  placeholder="您的名字"
                  maxlength="50"
                  clearable
                  v-model="v$.settingsAccount.firstName.$model"
                  data-cy="firstname"
                />
              </el-form-item>
              <el-form-item label="姓氏" :error="fieldError(v$.settingsAccount.lastName, '姓氏长度为 1 - 50 个字符')">
                <el-input
                  name="lastName"
                  placeholder="您的姓氏"
                  maxlength="50"
                  clearable
                  v-model="v$.settingsAccount.lastName.$model"
                  data-cy="lastname"
                />
              </el-form-item>
            </div>
            <el-form-item label="电子邮件" :error="fieldError(v$.settingsAccount.email, '请输入 5 - 254 个字符的有效邮箱')">
              <el-input
                name="email"
                type="email"
                placeholder="您的电子邮件"
                maxlength="254"
                clearable
                v-model="v$.settingsAccount.email.$model"
                data-cy="email"
              />
            </el-form-item>
            <div class="form-actions">
              <el-button type="primary" native-type="submit" :loading="isSaving" :disabled="v$.settingsAccount.$invalid" data-cy="submit"
                >保存</el-button
              >
            </div>
          </el-form>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="访问令牌" name="access-token">
        <el-card shadow="never" class="settings-card token-card">
          <template #header>
            <div class="section-header section-header--actions">
              <div class="section-title-wrap">
                <span class="section-icon"><font-awesome-icon icon="lock" /></span>
                <div>
                  <div class="section-title">访问令牌</div>
                  <div class="section-desc">用于连接本系统的 MCP 服务，也可供程序调用系统服务接口</div>
                </div>
              </div>
              <el-button
                type="primary"
                :disabled="accessTokens.length >= maxAccessTokens"
                @click="openCreateToken()"
                data-cy="access-token-create"
              >
                <font-awesome-icon icon="plus" class="mr-1"></font-awesome-icon>
                <span>新增访问令牌</span>
              </el-button>
            </div>
          </template>

          <el-alert
            class="token-info-alert"
            type="info"
            :closable="false"
            show-icon
            title="可为不同客户端或场景创建独立令牌，并单独停用或删除。令牌明文仅在创建时展示一次，请妥善保存。"
          />

          <div class="token-toolbar">
            <span class="token-count">
              已创建 <strong>{{ accessTokens.length }}</strong> / {{ maxAccessTokens }} 个令牌
            </span>
          </div>

          <el-table :data="accessTokens" v-loading="tokensLoading" class="token-table" style="width: 100%">
            <el-table-column label="名称" min-width="170">
              <template #default="{ row }">
                <div class="token-name">{{ row.name }}</div>
                <div v-if="row.description" class="token-description">{{ row.description }}</div>
              </template>
            </el-table-column>
            <el-table-column label="令牌" width="150">
              <template #default="{ row }">
                <code class="token-hint">{{ formatTokenHint(row) }}</code>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90" align="center">
              <template #default="{ row }">
                <el-switch
                  :model-value="row.status === 'ENABLED'"
                  @change="value => onTokenStatusChange(row, value)"
                  data-cy="access-token-status"
                />
              </template>
            </el-table-column>
            <el-table-column label="最近使用" width="170">
              <template #default="{ row }">{{ formatTokenTime(row.lastUsedTime, '从未使用') }}</template>
            </el-table-column>
            <el-table-column label="创建时间" width="170">
              <template #default="{ row }">{{ formatTokenTime(row.createTime, '-') }}</template>
            </el-table-column>
            <el-table-column label="操作" width="190" fixed="right">
              <template #default="{ row }">
                <div class="token-actions">
                  <el-button link type="primary" @click="openEditToken(row)">编辑</el-button>
                  <el-button link type="primary" @click="rotateToken(row)">重新生成</el-button>
                  <el-button link type="danger" @click="deleteToken(row)">删除</el-button>
                </div>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="暂无访问令牌，点击右上角新增" :image-size="72" />
            </template>
          </el-table>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="修改密码" name="password" lazy>
        <el-card shadow="never" class="settings-card">
          <template #header>
            <div class="section-header">
              <div class="section-title-wrap">
                <span class="section-icon"><font-awesome-icon icon="lock" /></span>
                <div>
                  <div class="section-title">修改密码</div>
                  <div class="section-desc">定期更换密码有助于保护账号安全</div>
                </div>
              </div>
            </div>
          </template>
          <change-password />
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="tokenDialogVisible" :title="editingToken ? '编辑访问令牌' : '新增访问令牌'" width="480px">
      <el-form label-position="top" @submit.prevent="saveToken()">
        <el-form-item label="名称" required>
          <el-input
            v-model="tokenForm.name"
            maxlength="50"
            show-word-limit
            clearable
            placeholder="例如：Claude Desktop、BI 报表"
            data-cy="access-token-name"
          />
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="tokenForm.description"
            type="textarea"
            :rows="3"
            maxlength="255"
            show-word-limit
            placeholder="用途说明（选填）"
            data-cy="access-token-description"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="tokenDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="tokenSaving" @click="saveToken()">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="tokenDisplayVisible" title="访问令牌已生成" width="560px">
      <el-alert type="warning" :closable="false" show-icon title="请立即复制并妥善保存，关闭后将无法再次查看完整令牌。" />
      <p v-if="createdTokenName" class="token-created-name">名称：{{ createdTokenName }}</p>
      <div class="token-copy-row">
        <el-input class="token-secret-input" :model-value="createdToken || ''" readonly data-cy="access-token-value" />
        <el-button type="primary" plain @click="copyCreatedToken()" data-cy="access-token-copy">
          <font-awesome-icon :icon="tokenCopied ? 'check' : 'copy'" class="mr-1" />
          <span>{{ tokenCopied ? '已复制' : '复制' }}</span>
        </el-button>
      </div>
      <template #footer>
        <el-button type="primary" @click="tokenDisplayVisible = false">我已保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script lang="ts" src="./settings.component.ts"></script>

<style scoped>
.settings-page {
  width: 100%;
  padding: 20px;
  background: #fff;
  border-radius: 4px;
}

.page-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 24px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--el-border-color-light);
}

.heading-text h2 {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 18px;
  font-weight: 600;
  line-height: 1.35;
}

.page-subtitle {
  margin: 6px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.5;
}

.settings-tabs :deep(.el-tabs__header) {
  margin-bottom: 16px;
}

.settings-tabs :deep(.el-tabs__nav-wrap::after) {
  height: 1px;
  background-color: var(--el-border-color-lighter);
}

.settings-tabs :deep(.el-tabs__item) {
  height: 40px;
  margin-right: 24px;
  padding: 0 4px;
  color: var(--el-text-color-secondary);
  font-size: 14px;
  font-weight: 500;
}

.settings-tabs :deep(.el-tabs__item.is-active) {
  color: var(--el-color-primary);
  font-weight: 600;
}

.settings-tabs :deep(.el-tabs__item:hover) {
  color: var(--el-color-primary);
}

.settings-tabs :deep(.el-tabs__active-bar) {
  height: 2px;
  border-radius: 2px;
}

.settings-alert {
  margin-bottom: 16px;
  border-radius: 6px;
}

.settings-card {
  margin-bottom: 16px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}

.settings-card :deep(.el-card__header) {
  padding: 16px 20px;
  border-bottom-color: var(--el-border-color-lighter);
}

.settings-card :deep(.el-card__body) {
  padding: 20px;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.section-title-wrap {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.section-icon {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 6px;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-size: 14px;
}

.section-icon :deep(.svg-inline--fa) {
  padding: 0;
}

.section-title {
  color: var(--el-text-color-primary);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.4;
}

.section-desc {
  margin-top: 2px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.settings-form {
  max-width: 680px;
}

.form-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.form-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 4px;
}

.token-info-alert {
  margin-bottom: 16px;
  border-radius: 6px;
}

.token-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.token-count {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.token-count strong {
  color: var(--el-text-color-primary);
  font-weight: 600;
}

.token-table {
  width: 100%;
  --el-table-header-bg-color: var(--el-fill-color-light);
  --el-table-row-hover-bg-color: var(--el-fill-color-lighter);
  font-size: 13px;
}

.token-table :deep(th.el-table__cell) {
  height: 40px;
  padding: 0;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-secondary);
  font-size: 12.5px;
  font-weight: 600;
}

.token-table :deep(th .cell) {
  white-space: nowrap;
}

.token-table :deep(td.el-table__cell) {
  padding: 9px 0;
  border-bottom-color: var(--el-border-color-lighter);
}

.token-table :deep(.el-table__fixed-right) {
  box-shadow: -8px 0 16px rgba(15, 23, 42, 0.06);
}

.token-actions {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
}

.token-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.token-name {
  font-weight: 600;
  color: var(--el-text-color-primary);
  line-height: 1.4;
}

.token-description {
  margin-top: 2px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.token-hint {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 3px;
  background: var(--el-fill-color);
  color: var(--el-text-color-regular);
  font-family: ui-monospace, SFMono-Regular, Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
  line-height: 1.6;
}

.token-created-name {
  margin: 14px 0 8px;
  color: var(--el-text-color-regular);
  font-size: 13px;
}

.token-copy-row {
  display: flex;
  gap: 8px;
  align-items: center;
}

.token-secret-input {
  flex: 1;
  min-width: 0;
}

.token-secret-input :deep(.el-input__inner) {
  font-family: ui-monospace, SFMono-Regular, Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 13px;
}

@media (max-width: 768px) {
  .form-row {
    grid-template-columns: 1fr;
    gap: 0;
  }

  .settings-card :deep(.el-card__header),
  .settings-card :deep(.el-card__body) {
    padding: 14px 16px;
  }

  .token-copy-row {
    flex-wrap: wrap;
  }

  .token-secret-input {
    flex-basis: 100%;
  }
}
</style>
