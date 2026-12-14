<template>
  <div class="data-sync-update-container">
    <div class="page-header">
      <div class="page-title">
        <h3 id="data-sync-heading" data-cy="DataSyncCreateUpdateHeading">
          {{ dataSync.id ? '编辑数据迁移任务' : '新增数据迁移任务' }}
        </h3>
        <p class="page-subtitle">配置源端与目标端数据源，选择需要迁移的表（不选表则同步整个 Schema）</p>
      </div>
      <div class="page-actions">
        <el-button id="cancel-save" data-cy="entityCreateCancelButton" @click="previousState()">
          <font-awesome-icon icon="ban"></font-awesome-icon>
          <span>取消</span>
        </el-button>
        <el-button
          type="primary"
          data-cy="entityCreateSaveButton"
          :loading="isSaving"
          :disabled="v$.jobName.$invalid || v$.jobDesc.$invalid || v$.type.$invalid || v$.cron.$invalid"
          @click="save()"
        >
          <font-awesome-icon icon="save"></font-awesome-icon>
          <span>保存</span>
        </el-button>
      </div>
    </div>

    <el-form :model="dataSync" label-width="100px" class="data-sync-form" @submit.prevent>
      <section class="form-section">
        <div class="section-header">
          <div>
            <h4 class="section-title">基本信息</h4>
            <p class="section-hint">任务名称与同步类型用于标识本次迁移任务</p>
          </div>
        </div>

        <el-row :gutter="20">
          <el-col :xs="24" :md="12">
            <el-form-item label="任务名称" required :error="fieldError(v$.jobName, '请输入任务名称')">
              <el-input name="jobName" id="data-sync-jobName" data-cy="jobName" v-model="v$.jobName.$model" placeholder="请输入任务名称" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="同步类型" required :error="fieldError(v$.type, '请选择同步类型')">
              <el-radio-group v-model="v$.type.$model" data-cy="type">
                <el-radio value="FULL_SYNC">结构和数据</el-radio>
                <el-radio value="DATA_ONLY">仅数据</el-radio>
                <el-radio value="SCHEMA_ONLY">仅结构</el-radio>
              </el-radio-group>
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="20">
          <el-col :xs="24" :md="12">
            <el-form-item label="源端数据源">
              <DataSourceSelector
                v-if="dataSyncLoaded"
                type="source"
                :datasource-id="sourceDataSourceId"
                :schema="sourceSchema"
                @selected="handleSourceSelected"
              />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="目标数据源">
              <DataSourceSelector
                v-if="dataSyncLoaded"
                type="target"
                :datasource-id="targetDataSourceId"
                :schema="targetSchema"
                @selected="handleTargetSelected"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="20">
          <el-col :xs="24" :md="12">
            <el-form-item label="读取并发数">
              <el-input-number
                v-model="dataSync.readParallelism"
                :min="1"
                :max="1000"
                :step="1"
                controls-position="right"
                style="width: 100%"
              />
              <div class="form-hint">源端读取线程数，默认 1；可展开下方表配置指定分区字段，未指定时按单列主键切分读取。</div>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="写入并发数">
              <el-input-number
                v-model="dataSync.writeParallelism"
                :min="1"
                :max="1000"
                :step="1"
                controls-position="right"
                style="width: 100%"
              />
              <div class="form-hint">目标端写入线程数，默认 1；请结合目标库写入能力和连接池容量设置。</div>
            </el-form-item>
          </el-col>
        </el-row>

        <el-row :gutter="20">
          <el-col :xs="24" :md="12">
            <el-form-item label="命名策略">
              <el-select
                v-model="dataSync.namingStrategy"
                placeholder="选择表名与字段名命名策略"
                style="width: 100%"
                @change="handleNamingStrategyChange"
              >
                <el-option label="保持源表一致（默认）" value="SOURCE" />
                <el-option label="全部大写" value="UPPER" />
                <el-option label="全部小写" value="LOWER" />
              </el-select>
              <div class="form-hint">
                仅在自动建表时作用于表名和字段名，已有目标表不受影响；切换策略会同步更新下方目标表名。保持源表一致时可按需填写混合大小写表名。
              </div>
            </el-form-item>
          </el-col>
        </el-row>
      </section>

      <section class="form-section">
        <div class="section-header">
          <div>
            <h4 class="section-title">同步范围</h4>
            <p class="section-hint">
              选择需要迁移的表，不选表时默认同步整个 Schema；可调整目标表名，展开每行可配置字段映射与建表高级选项
              <span v-if="selectedTables.length" class="selected-count">已选 {{ selectedTables.length }} 张表</span>
            </p>
          </div>
          <div class="range-selector">
            <DataSourceTableSelector
              :data-source-id="sourceDataSourceId"
              :schema="sourceSchema"
              :selected-tables="selectedTables"
              :multiple="true"
              :show-selected-tags="false"
              @selected="updateSelectedTables"
            />
          </div>
        </div>

        <el-table :data="selectedTables" class="table-list" border stripe row-key="srcTableName" @expand-change="handleExpandChange">
          <el-table-column type="expand" width="44">
            <template #default="scope">
              <div v-loading="scope.row.fieldLoading" class="expand-config">
                <div class="expand-section">
                  <div class="expand-section-head">
                    <span class="expand-section-title">读取分区</span>
                    <span class="expand-section-hint">留空时按单列主键切分</span>
                  </div>
                  <div class="partition-row">
                    <el-select
                      v-model="scope.row.partitionColumn"
                      filterable
                      allow-create
                      default-first-option
                      clearable
                      placeholder="默认：单列主键"
                      style="width: 320px; max-width: 100%"
                    >
                      <el-option
                        v-for="field in scope.row.sourceFields"
                        :key="fieldName(field)"
                        :value="fieldName(field)"
                        :label="fieldLabel(field)"
                      />
                    </el-select>
                    <span class="expand-section-hint"
                      >建议选择有索引的数值、字符串或日期字段；字段可空时会自动补充 NULL 分区，不会丢数据</span
                    >
                  </div>
                </div>

                <div class="expand-section">
                  <div class="expand-section-head">
                    <span class="expand-section-title">字段映射</span>
                    <div class="expand-section-actions">
                      <el-button size="small" :loading="scope.row.fieldLoading" @click="loadRowFields(scope.row, true)">刷新字段</el-button>
                      <el-button size="small" :disabled="!scope.row.sourceFields.length" @click="fillSameNameMapping(scope.row)"
                        >按同名字段填充</el-button
                      >
                      <el-button size="small" text :disabled="!scope.row.fieldMapping.length" @click="clearMapping(scope.row)"
                        >清空</el-button
                      >
                    </div>
                  </div>
                  <div v-if="!scope.row.fieldMapping.length" class="mapping-empty">
                    暂未配置映射，留空表示按同名字段（忽略大小写）自动映射
                  </div>
                  <div v-for="(mapping, index) in scope.row.fieldMapping" :key="index" class="mapping-row">
                    <el-select v-model="mapping.source" filterable allow-create default-first-option clearable placeholder="源字段（源表）">
                      <el-option
                        v-for="field in scope.row.sourceFields"
                        :key="fieldName(field)"
                        :value="fieldName(field)"
                        :label="fieldLabel(field)"
                      />
                    </el-select>
                    <span class="mapping-arrow">→</span>
                    <el-select
                      v-model="mapping.target"
                      filterable
                      allow-create
                      default-first-option
                      clearable
                      placeholder="目标字段（目标表）"
                    >
                      <el-option
                        v-for="field in targetFieldCandidates(scope.row)"
                        :key="fieldName(field)"
                        :value="fieldName(field)"
                        :label="fieldLabel(field)"
                      />
                    </el-select>
                    <el-button type="danger" link size="small" @click="removeMapping(scope.row, index)">删除</el-button>
                  </div>
                  <el-button type="primary" size="small" @click="addMapping(scope.row)">添加映射</el-button>
                  <div v-if="!sourceDataSourceId || !sourceSchema" class="expand-tip">请先选择源端数据源与 Schema。</div>
                  <div v-else-if="!scope.row.sourceFields.length && !scope.row.fieldLoading" class="expand-tip">
                    源表字段未加载，可点击「刷新字段」重试，也可直接手工输入字段名。
                  </div>
                </div>

                <div class="expand-section">
                  <div class="expand-section-head">
                    <span class="expand-section-title">高级配置</span>
                    <span class="expand-section-hint">
                      <template v-if="targetTypeLabel">目标数据库：{{ targetTypeLabel }}，</template>建表时生效
                    </span>
                  </div>
                  <div v-if="!targetDataSourceId" class="expand-tip">请先选择目标端数据源，再配置建表高级选项。</div>
                  <DbAdvancedOptions
                    v-else
                    v-model="scope.row.dbOptions"
                    :options="targetOptionDefs"
                    :fields="targetFieldCandidates(scope.row)"
                  />
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column prop="srcTableName" label="源表名" min-width="180" />
          <el-table-column label="目标表名" min-width="220">
            <template #default="scope">
              <el-input
                v-model="scope.row.desTableName"
                placeholder="默认与源表名相同"
                @input="handleTargetTableNameInput(scope.row)"
                @change="handleTargetTableNameChange(scope.row, $event)"
              />
            </template>
          </el-table-column>
          <el-table-column label="字段映射" width="110" align="center">
            <template #default="scope">
              <el-tag v-if="scope.row.fieldMapping.length" type="success" size="small">{{ scope.row.fieldMapping.length }} 个</el-tag>
              <span v-else class="muted-text">自动匹配</span>
            </template>
          </el-table-column>
          <el-table-column label="分区字段" width="140" align="center">
            <template #default="scope">
              <el-tag v-if="scope.row.partitionColumn" size="small">{{ scope.row.partitionColumn }}</el-tag>
              <span v-else class="muted-text">默认主键</span>
            </template>
          </el-table-column>
          <el-table-column label="高级配置" width="110" align="center">
            <template #default="scope">
              <el-tag v-if="hasCustomDbOptions(scope.row)" type="warning" size="small">已配置</el-tag>
              <span v-else class="muted-text">默认</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80" align="center" fixed="right">
            <template #default="scope">
              <el-button type="danger" link @click="removeTable(scope.$index)">删除</el-button>
            </template>
          </el-table-column>
          <template #empty>
            <div class="empty-hint">尚未选择表，点击右上角「选择表」添加；保存时将默认同步整个 Schema（全库同步）</div>
          </template>
        </el-table>
      </section>
    </el-form>
  </div>
</template>

<script lang="ts" src="./data-sync-update.component.ts"></script>

<style scoped>
.data-sync-update-container {
  padding: 20px;
  background: #fff;
  border-radius: 4px;
}

.page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 24px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--el-border-color-light);
}

.page-title h3 {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
}

.page-subtitle {
  margin: 6px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.page-actions {
  display: flex;
  flex: none;
  gap: 8px;
}

.form-section {
  margin-bottom: 28px;
}

.form-section + .form-section {
  padding-top: 24px;
  border-top: 1px solid var(--el-fill-color);
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}

.section-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.section-hint {
  margin: 4px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.selected-count {
  margin-left: 8px;
  color: var(--el-color-primary);
}

.range-selector {
  display: flex;
  flex: none;
  justify-content: flex-end;
  width: 380px;
  max-width: 100%;
}

.data-sync-form :deep(.el-form-item) {
  margin-bottom: 18px;
}

.data-sync-form :deep(.input-group) {
  margin-bottom: 0;
}

.data-sync-form :deep(.el-radio-group) {
  min-height: 32px;
  align-items: center;
}

.table-list {
  width: 100%;
}

.expand-config {
  padding: 8px 20px 12px;
  background: var(--el-fill-color-lighter);
}

.expand-section + .expand-section {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px dashed var(--el-border-color-light);
}

.expand-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}

.expand-section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.expand-section-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.expand-section-hint,
.expand-tip {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.expand-tip {
  margin-top: 6px;
}

.mapping-empty {
  padding: 8px 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.partition-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.mapping-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.mapping-row .el-select {
  flex: 1;
  max-width: 320px;
}

.mapping-arrow {
  color: var(--el-text-color-secondary);
}

.muted-text {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.empty-hint {
  padding: 28px 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

@media (max-width: 767px) {
  .page-header {
    flex-direction: column;
  }

  .page-actions {
    width: 100%;
    justify-content: flex-end;
  }

  .section-header {
    flex-direction: column;
    align-items: flex-start;
  }

  .range-selector {
    width: 100%;
  }
}

.form-hint {
  margin-top: 4px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.4;
}
</style>
