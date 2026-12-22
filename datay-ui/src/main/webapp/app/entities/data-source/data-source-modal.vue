<template>
  <app-modal v-model="showModal" :title="modalTitle" size="lg" :close-on-backdrop="false" @hidden="handleHidden">
    <div class="modal-body">
      <div v-if="mode === 'create' && currentStep === 1" ref="browserRef" class="db-type-browser">
        <el-tabs v-model="selectedCategory" tab-position="left" class="db-type-tabs" @tab-change="onCategoryChange">
          <el-tab-pane v-for="category in dbTypeCategories" :key="category.value" :label="category.label" :name="category.value" lazy>
            <div class="db-type-pane-header">
              <span class="db-type-pane-title">{{ category.label }}</span>
              <span class="db-type-filter-count">共 {{ dbTypesForCategory(category.value).length }} 种</span>
            </div>
            <div v-if="dbTypesForCategory(category.value).length > 0" class="db-type-grid">
              <div
                v-for="dbType in dbTypesForCategory(category.value)"
                :key="dbType.name"
                class="db-type-card"
                :class="{ selected: selectedTypeName === dbType.name }"
                @click="selectDbType(dbType)"
                @dblclick="selectAndGo(dbType)"
              >
                <div class="db-type-icon">
                  <img v-if="dbType.image" :src="dbType.image" :alt="dbType.displayName" class="db-type-img" />
                  <font-awesome-icon v-else :icon="dbType.icon || 'database'"></font-awesome-icon>
                </div>
                <div class="db-type-name">{{ dbType.displayName }}</div>
              </div>
            </div>
            <el-empty v-else description="该分类下暂无数据源类型" :image-size="60" />
          </el-tab-pane>
        </el-tabs>
      </div>

      <div v-else>
        <el-form name="editForm" label-width="110px" @submit.prevent="save()">
          <div>
            <el-form-item label="名称">
              <el-input name="name" id="data-source-name" data-cy="name" v-model="dataSource.name" />
            </el-form-item>
            <el-form-item label="描述">
              <el-input
                name="description"
                id="data-source-description"
                data-cy="description"
                type="textarea"
                :rows="2"
                maxlength="255"
                show-word-limit
                placeholder="可选，用于备注该数据源的用途"
                v-model="dataSource.description"
              />
            </el-form-item>
            <el-form-item label="类型">
              <el-select
                name="type"
                id="data-source-type"
                data-cy="type"
                v-model="dataSource.type"
                @change="onTypeChange"
                disabled
                placeholder="请选择数据库类型"
              >
                <el-option v-for="dbType in dbTypes" :key="dbType.name" :value="dbType.name" :label="dbType.displayName" />
              </el-select>
            </el-form-item>
            <el-form-item v-if="selectedDbType?.showVersionSelector && selectedDbType.supportedVersions.length > 0" label="版本">
              <el-select
                name="version"
                id="data-source-version"
                data-cy="version"
                v-model="dataSource.version"
                clearable
                placeholder="自动识别（兼容旧数据源）"
                @change="onVersionChange"
              >
                <el-option v-for="ver in selectedDbType.supportedVersions" :key="ver" :value="ver" :label="ver" />
              </el-select>
            </el-form-item>
            <el-form-item v-if="showDriverUpload" label="JDBC 驱动">
              <div class="driver-upload-row">
                <el-tag v-if="driverInstalled" type="success" size="small">已安装</el-tag>
                <el-tag v-else type="warning" size="small">未安装</el-tag>
                <span class="driver-name text-muted">{{ driverDisplayName }}</span>
                <el-upload
                  ref="driverUploadRef"
                  :auto-upload="false"
                  :multiple="true"
                  :limit="10"
                  accept=".jar"
                  :show-file-list="false"
                  :on-change="onDriverFilesSelected"
                  :on-exceed="onDriverFilesExceed"
                >
                  <el-button type="primary" plain size="small" :loading="isUploadingDriver">选择并上传</el-button>
                </el-upload>
              </div>
            </el-form-item>
            <el-form-item v-if="showConnectionModeSelector" label="连接方式">
              <div class="d-flex gap-3">
                <div
                  v-for="mode in formConfig.connectionModes"
                  :key="mode.value"
                  class="connection-mode-option"
                  :class="{ selected: selectedConnectionMode === mode.value }"
                  @click="onConnectionModeChange(mode.value)"
                >
                  <span class="connection-mode-label">{{ mode.label }}</span>
                  <small v-if="mode.description" class="text-muted d-block">{{ mode.description }}</small>
                </div>
              </div>
            </el-form-item>
            <el-form-item v-if="formConfig.network" label="连接方式">
              <el-radio-group v-model="urlMode" @change="onUrlModeChange">
                <el-radio-button value="simple">简易模式</el-radio-button>
                <el-radio-button value="custom">自定义模式</el-radio-button>
              </el-radio-group>
              <small class="text-muted d-block">简易模式自动生成 JDBC URL，自定义模式手动填写 JDBC URL</small>
            </el-form-item>
            <el-form-item v-if="showFileField" label="文件路径">
              <el-input
                name="filePath"
                id="data-source-file-path"
                data-cy="filePath"
                placeholder="留空表示内存数据库，例如 /data/analytics.duckdb"
                v-model="filePath"
                @input="updateUrl"
              />
              <small class="text-muted">无需填写主机、端口、用户名和密码</small>
            </el-form-item>
            <el-form-item label="URL">
              <el-input
                name="url"
                id="data-source-url"
                data-cy="url"
                v-model="dataSource.url"
                :disabled="hasConnectionModes || urlMode === 'simple'"
              />
            </el-form-item>
            <div class="form-row" v-if="showNetworkFields">
              <el-form-item class="col-md-8" :label="hostLabel">
                <el-input name="hostname" id="data-source-hostname" data-cy="hostname" v-model="dataSource.hostname" @input="updateUrl" />
              </el-form-item>
              <el-form-item class="col-md-4" label="端口">
                <el-input name="port" id="data-source-port" data-cy="port" v-model="dataSource.port" @input="updateUrl" />
              </el-form-item>
            </div>
            <template v-if="formConfig.databaseEnabled && urlMode === 'simple'">
              <el-form-item v-if="hasIdentifierTypes" label="连接标识类型">
                <el-select
                  name="oracleIdentifierType"
                  id="data-source-oracle-identifier-type"
                  v-model="oracleIdentifierType"
                  @change="onOracleIdentifierTypeChange"
                >
                  <el-option v-for="idType in identifierTypes" :key="idType.value" :value="idType.value" :label="idType.label" />
                </el-select>
              </el-form-item>
              <el-form-item :label="databaseLabel">
                <el-input name="database" id="data-source-database" data-cy="database" v-model="dataSource.database" @input="updateUrl" />
              </el-form-item>
            </template>
            <el-form-item v-if="requiresCredentials" label="用户名">
              <el-input
                name="datay-ds-account"
                autocomplete="off"
                id="data-source-username"
                data-cy="username"
                v-model="dataSource.username"
              />
            </el-form-item>
            <el-form-item v-if="requiresCredentials" label="密码">
              <el-input
                type="password"
                name="datay-ds-secret"
                autocomplete="new-password"
                id="data-source-password"
                data-cy="password"
                v-model="dataSource.password"
              />
            </el-form-item>
            <el-form-item v-if="formConfig.schemaEnabled" label="默认Schema">
              <el-input name="schemaName" id="data-source-schemaName" data-cy="schemaName" v-model="dataSource.schemaName" />
            </el-form-item>
            <el-collapse v-if="effectiveExtraParamsTemplate.length > 0 || extraParamRows.length > 0" class="extra-params-collapse">
              <el-collapse-item title="扩展参数" name="extraParams">
                <div class="extra-params-toolbar">
                  <el-button type="primary" plain size="small" @click="addExtraParam">
                    <font-awesome-icon icon="plus"></font-awesome-icon>&nbsp;添加参数
                  </el-button>
                </div>
                <div v-if="extraParamRows.length === 0" class="extra-params-empty">暂无扩展参数</div>
                <div v-for="(row, index) in extraParamRows" :key="index" class="extra-param-row">
                  <div class="extra-param-main">
                    <el-input
                      class="extra-param-key"
                      v-model="row.key"
                      placeholder="参数名"
                      :readonly="!!effectiveExtraParamsTemplate.find(t => t.key === row.key)"
                    />
                    <el-input class="extra-param-value" v-model="row.value" :placeholder="row.label || '参数值'" />
                    <el-button
                      class="extra-param-remove"
                      type="danger"
                      plain
                      @click="removeExtraParam(index)"
                      :disabled="!!row.required"
                      title="删除参数"
                    >
                      <font-awesome-icon icon="trash"></font-awesome-icon>
                    </el-button>
                  </div>
                  <div v-if="row.description || row.required" class="extra-param-hint">
                    <span v-if="row.required" class="extra-param-required">* 必填</span>
                    <span v-if="row.description">{{ row.description }}</span>
                  </div>
                </div>
              </el-collapse-item>
            </el-collapse>
          </div>
        </el-form>
      </div>
    </div>
    <template #modal-footer>
      <div>
        <el-button v-if="mode === 'create' && currentStep === 2" @click="goToStep(1)">
          <font-awesome-icon icon="arrow-left"></font-awesome-icon>&nbsp;<span>上一步</span>
        </el-button>
        <el-button @click="closeModal()"> <font-awesome-icon icon="ban"></font-awesome-icon>&nbsp;<span>取消</span> </el-button>
        <el-button type="primary" v-if="mode === 'create' && currentStep === 1" :disabled="!selectedTypeName" @click="goToStep(2)">
          <span>下一步</span>&nbsp;<font-awesome-icon icon="arrow-right"></font-awesome-icon>
        </el-button>
        <el-button type="primary" v-else id="save-entity" data-cy="entityCreateSaveButton" :disabled="isSaving" @click="save()">
          <font-awesome-icon icon="save"></font-awesome-icon>&nbsp;<span>保存</span>
        </el-button>
        <el-button
          type="info"
          v-if="mode === 'edit' || (mode === 'create' && currentStep === 2)"
          id="test-connection"
          data-cy="testConnectionButton"
          @click="testConnection"
          :disabled="testConnectionDisabled"
        >
          <font-awesome-icon icon="plug"></font-awesome-icon>&nbsp;
          <span v-if="isTestingConnection">测试中...</span>
          <span v-else>测试连接</span>
        </el-button>
      </div>
    </template>
  </app-modal>
</template>

<script lang="ts" src="./data-source-modal.component.ts"></script>

<style scoped>
.db-type-browser {
  /* 与 AppModal 的 70vh 内容区上限对齐，预留上下内边距，让标签页铺满弹窗正文 */
  height: calc(70vh - 40px);
  min-height: 420px;
}

.db-type-tabs {
  height: 100%;
}

.db-type-tabs :deep(.el-tabs__header.is-left) {
  height: 100%;
  min-width: 144px;
  margin-right: 24px;
}

.db-type-tabs :deep(.el-tabs__nav-wrap.is-left) {
  height: 100%;
  overflow-y: auto;
}

.db-type-tabs :deep(.el-tabs__nav.is-left) {
  width: 100%;
  height: auto;
}

.db-type-tabs :deep(.el-tabs__item) {
  justify-content: flex-start;
  width: 100%;
  height: 46px;
  box-sizing: border-box;
  margin-bottom: 6px;
  padding: 0 20px;
  border-radius: 4px;
  font-size: 14px;
  color: #495057;
  transition:
    background-color 0.2s ease,
    color 0.2s ease;
}

.db-type-tabs :deep(.el-tabs__item:hover) {
  background-color: var(--el-fill-color-light);
}

.db-type-tabs :deep(.el-tabs__item.is-active) {
  background-color: #e7f1ff;
  color: var(--el-color-primary);
  font-weight: 600;
}

.db-type-tabs :deep(.el-tabs__active-bar.is-left) {
  display: none;
}

.db-type-tabs :deep(.el-tabs__content) {
  height: 100%;
  min-height: 0;
  overflow-y: auto;
  padding-right: 6px;
}

.db-type-tabs :deep(.el-tab-pane) {
  height: 100%;
}

.db-type-pane-header {
  position: sticky;
  top: 0;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  padding: 2px 0 8px;
  background-color: #fff;
}

.db-type-pane-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.db-type-filter-count {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.db-type-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(130px, 1fr));
  gap: 10px;
  margin-top: 12px;
}

.db-type-card {
  border: 2px solid var(--el-border-color-light);
  border-radius: 4px;
  padding: 10px 8px;
  text-align: center;
  cursor: pointer;
  transition: all 0.2s ease;
  background-color: #fff;
}

.db-type-card:hover {
  border-color: var(--el-color-primary);
  transform: translateY(-2px);
  box-shadow: 0 2px 8px rgba(0, 123, 255, 0.15);
}

.db-type-card.selected {
  border-color: var(--el-color-primary);
  background-color: #e7f1ff;
}

.db-type-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 36px;
  margin-bottom: 4px;
  color: var(--el-color-primary);
  font-size: 24px;
}

.db-type-img {
  width: 28px;
  height: 28px;
  object-fit: contain;
}

.db-type-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 2px;
}

.db-type-desc {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.selected-type-img {
  width: 32px;
  height: 32px;
  object-fit: contain;
}

.selected-type-icon {
  font-size: 28px;
  color: var(--el-color-primary);
}

.connection-mode-option {
  flex: 1;
  border: 2px solid var(--el-border-color-light);
  border-radius: 4px;
  padding: 8px 12px;
  cursor: pointer;
  transition: all 0.2s ease;
  background-color: #fff;
}

.connection-mode-option:hover {
  border-color: var(--el-color-primary);
}

.connection-mode-option.selected {
  border-color: var(--el-color-primary);
  background-color: #e7f1ff;
}

.connection-mode-label {
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.driver-upload-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.driver-upload-row .driver-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.extra-params-toolbar {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 8px;
}

.extra-params-empty {
  font-size: 12px;
  line-height: 32px;
  color: var(--el-text-color-secondary);
}

.extra-param-row {
  padding: 8px 10px;
  margin-bottom: 8px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  background-color: var(--el-fill-color-lighter);
}

.extra-param-main {
  display: grid;
  grid-template-columns: 200px minmax(0, 1fr) auto;
  column-gap: 8px;
  align-items: center;
}

.extra-param-key,
.extra-param-value {
  width: 100%;
}

.extra-param-hint {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--el-text-color-secondary);
}

.extra-param-required {
  margin-right: 6px;
  color: var(--el-color-danger);
}
</style>
