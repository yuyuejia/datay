<template>
  <div class="data-model-container">
    <div class="data-model-layout">
      <div class="tree-panel">
        <div class="tree-header">
          <h5>模型目录</h5>
          <div class="tree-actions">
            <el-button type="primary" plain size="small" @click="showAddDirectoryDialog(null)">
              <font-awesome-icon icon="plus" /> 新增目录
            </el-button>
          </div>
        </div>
        <div class="tree-body">
          <el-tree
            ref="treeRef"
            :data="treeData"
            :props="treeProps"
            node-key="id"
            default-expand-all
            highlight-current
            :expand-on-click-node="true"
            @node-click="handleNodeClick"
          >
            <template #default="{ node, data }">
              <span class="custom-tree-node">
                <span v-if="data.type === 'directory'" class="node-main">
                  <font-awesome-icon icon="folder" class="tree-icon folder-icon" />
                  <span class="node-label" :title="node.label">{{ node.label }}</span>
                </span>
                <span v-else class="node-main">
                  <font-awesome-icon icon="table" class="tree-icon model-icon" />
                  <span class="node-label" :title="node.label">{{ node.label }}</span>
                </span>
                <span class="tree-node-actions">
                  <el-button
                    v-if="data.type === 'directory'"
                    link
                    type="primary"
                    size="small"
                    title="新增子目录"
                    @click.stop="showAddDirectoryDialog(data.id)"
                  >
                    <font-awesome-icon icon="plus" />
                  </el-button>
                  <el-button
                    v-if="data.type === 'directory'"
                    link
                    type="primary"
                    size="small"
                    title="新增模型"
                    @click.stop="showAddModelDialog(data.id)"
                  >
                    <font-awesome-icon icon="table" />
                  </el-button>
                  <el-button
                    v-if="data.type === 'directory'"
                    link
                    type="primary"
                    size="small"
                    title="编辑目录"
                    @click.stop="showEditDirectoryDialog(data.data)"
                  >
                    <font-awesome-icon icon="pencil-alt" />
                  </el-button>
                  <span v-if="data.type === 'directory'" class="tree-more-action" @click.stop>
                    <el-dropdown trigger="click" @command="command => handleDirectoryCommand(command, data)">
                      <el-button link type="primary" size="small" title="更多操作">
                        <font-awesome-icon icon="ellipsis-vertical" />
                      </el-button>
                      <template #dropdown>
                        <el-dropdown-menu>
                          <el-dropdown-item command="move-up" :disabled="!canMoveDirectory(data.data, -1)">上移</el-dropdown-item>
                          <el-dropdown-item command="move-down" :disabled="!canMoveDirectory(data.data, 1)">下移</el-dropdown-item>
                          <el-dropdown-item command="delete" divided>删除目录</el-dropdown-item>
                        </el-dropdown-menu>
                      </template>
                    </el-dropdown>
                  </span>
                  <el-button v-else link type="danger" size="small" title="删除" @click.stop="handleDeleteNode(data)">
                    <font-awesome-icon icon="trash" />
                  </el-button>
                </span>
              </span>
            </template>
          </el-tree>
        </div>
      </div>
      <div class="detail-panel">
        <div class="detail-toolbar">
          <el-button type="primary" @click="showAddModelDialog('')"> <font-awesome-icon icon="plus" /> 新增模型 </el-button>
        </div>
        <div v-if="!selectedModel" class="empty-state">
          <p>请从左侧目录树选择一个数据模型查看详情</p>
        </div>
        <div v-else class="model-detail">
          <div class="detail-header">
            <h4>{{ selectedModel.name }}</h4>
            <div class="detail-actions">
              <el-button v-if="!isDegenerateDimensionModel" type="warning" size="small" @click="openMaterializeDialog">
                <font-awesome-icon icon="database" /> 物化
              </el-button>
              <el-button v-if="isTimeDimensionModel" type="success" size="small" :loading="materializeLoading" @click="regenerateTimeData">
                <font-awesome-icon icon="calendar-days" /> 生成预置数据
              </el-button>
              <router-link
                :to="{
                  name: 'DataModelEdit',
                  params: { dataModelId: selectedModel.id },
                }"
                custom
                v-slot="{ navigate }"
              >
                <el-button type="primary" size="small" @click="navigate"> <font-awesome-icon icon="pencil-alt" /> 编辑 </el-button>
              </router-link>
              <el-button type="danger" size="small" @click="prepareRemove(selectedModel)">
                <font-awesome-icon icon="trash" /> 删除
              </el-button>
            </div>
          </div>
          <div class="detail-info">
            <el-form :model="selectedModel" label-width="100px" class="model-detail-form">
              <el-row :gutter="20">
                <el-col :span="8">
                  <el-form-item label="模型名称">
                    <span class="detail-value">{{ selectedModel.name }}</span>
                  </el-form-item>
                </el-col>
                <el-col :span="8">
                  <el-form-item label="模型编码">
                    <span class="detail-value">{{ selectedModel.code || '-' }}</span>
                  </el-form-item>
                </el-col>
                <el-col :span="8">
                  <el-form-item label="模型类型">
                    <span class="detail-value">
                      <el-tag :type="modelTypeTagType" size="small">
                        {{ modelTypeLabel }}
                      </el-tag>
                    </span>
                  </el-form-item>
                </el-col>
              </el-row>
              <el-row v-if="selectedModel.modelType === 'DIMENSION'" :gutter="20">
                <el-col :span="8">
                  <el-form-item label="维度类型">
                    <span class="detail-value">
                      <el-tag type="info" size="small">{{ dimensionKindLabel }}</el-tag>
                    </span>
                  </el-form-item>
                </el-col>
                <el-col v-if="isDegenerateDimensionModel" :span="16">
                  <el-form-item label="计算方式">
                    <span class="detail-value">直接使用事实表字段，无物理维表</span>
                  </el-form-item>
                </el-col>
              </el-row>
              <el-row :gutter="20">
                <el-col :span="8">
                  <el-form-item label="创建模式">
                    <span class="detail-value">
                      <el-tag :type="selectedModel.isRegistered ? 'success' : 'info'" size="small">
                        {{ selectedModel.isRegistered ? '注册模式' : '普通模式' }}
                      </el-tag>
                    </span>
                  </el-form-item>
                </el-col>
                <el-col :span="8">
                  <el-form-item label="创建时间">
                    <span class="detail-value">{{ formatDateLong(selectedModel.createTime) || '-' }}</span>
                  </el-form-item>
                </el-col>
                <el-col :span="8">
                  <el-form-item label="更新时间">
                    <span class="detail-value">{{ formatDateLong(selectedModel.updateTime) || '-' }}</span>
                  </el-form-item>
                </el-col>
              </el-row>
              <el-row v-if="selectedModel.dataSourceId" :gutter="20">
                <el-col :span="8">
                  <el-form-item label="数据源">
                    <span class="detail-value">{{ getDataSourceName(selectedModel.dataSourceId) }}</span>
                  </el-form-item>
                </el-col>
                <el-col :span="16">
                  <el-form-item label="物理表">
                    <span class="detail-value">
                      <code v-if="selectedModel.schemaName" class="table-schema">{{ selectedModel.schemaName }}</code>
                      <span v-if="selectedModel.schemaName" class="table-dot">.</span>
                      <code class="table-name">{{ selectedModel.tableName || '-' }}</code>
                    </span>
                  </el-form-item>
                </el-col>
              </el-row>
              <el-row :gutter="20">
                <el-col :span="24">
                  <el-form-item label="描述">
                    <span class="detail-value detail-description">{{ selectedModel.description || '-' }}</span>
                  </el-form-item>
                </el-col>
              </el-row>
            </el-form>
          </div>
          <el-tabs v-model="activeDetailTab" class="detail-tabs">
            <el-tab-pane label="字段信息" name="fields">
              <div v-if="isDegenerateDimensionModel" class="dimension-role-hint degenerate-fields-hint">
                退化维度没有物理维表，字段值直接来自事实表；查询时按事实表字段分组和过滤。
              </div>
              <el-table :data="modelFields" border style="width: 100%" v-loading="fieldsLoading">
                <el-table-column prop="fieldName" label="字段名称" width="180" />
                <el-table-column prop="fieldType" label="字段类型" width="120">
                  <template #default="{ row }">
                    <el-tag size="small">{{ getFieldTypeLabel(row.fieldType) }}</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="长度" width="80">
                  <template #default="{ row }">
                    <span v-if="needsLength(row.fieldType)">{{ row.fieldLength ?? '-' }}</span>
                    <span v-else class="muted">-</span>
                  </template>
                </el-table-column>
                <el-table-column label="精度" width="80">
                  <template #default="{ row }">
                    <span v-if="needsPrecision(row.fieldType)">{{ row.fieldPrecision ?? '-' }}</span>
                    <span v-else class="muted">-</span>
                  </template>
                </el-table-column>
                <el-table-column label="小数位" width="80">
                  <template #default="{ row }">
                    <span v-if="needsScale(row.fieldType)">{{ row.fieldScale ?? '-' }}</span>
                    <span v-else class="muted">-</span>
                  </template>
                </el-table-column>
                <el-table-column prop="description" label="描述" min-width="200" />
                <el-table-column label="主键" width="80">
                  <template #default="{ row }">
                    <el-tag v-if="row.isPrimaryKey" type="success" size="small">是</el-tag>
                    <span v-else>-</span>
                  </template>
                </el-table-column>
                <el-table-column label="关联维度" width="180">
                  <template #default="{ row }">
                    <span v-if="row.dimensionModelId">{{ row._dimensionModelName || row.dimensionModelId }}</span>
                    <span v-else>-</span>
                  </template>
                </el-table-column>
                <el-table-column label="维度角色" width="140">
                  <template #default="{ row }">
                    <span v-if="row.dimensionRole">{{ row.dimensionRole }}</span>
                    <span v-else class="muted">默认</span>
                  </template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
            <el-tab-pane v-if="selectedModel.modelType === 'DIMENSION'" label="维度角色" name="roles">
              <div class="dimension-role-header">
                <div class="dimension-role-hint">
                  维护该维度在事实表中可以扮演的角色，例如日期维度的下单日期、支付日期、发货日期。已被事实字段使用的角色不能删除。
                </div>
                <div class="dimension-role-actions">
                  <el-button size="small" type="primary" plain @click="addDimensionRole">
                    <font-awesome-icon icon="plus" /> 添加角色
                  </el-button>
                  <el-button size="small" type="primary" :loading="dimensionRolesSaving" @click="saveDimensionRoles"> 保存角色 </el-button>
                </div>
              </div>
              <el-table :data="dimensionRoleList" border style="width: 100%" v-loading="dimensionRolesLoading">
                <el-table-column label="序号" width="60" align="center">
                  <template #default="{ $index }">{{ $index + 1 }}</template>
                </el-table-column>
                <el-table-column label="角色编码" width="220">
                  <template #default="{ row }">
                    <el-input v-model="row.code" placeholder="如 ORDER_DATE" :disabled="!!row.id" />
                  </template>
                </el-table-column>
                <el-table-column label="角色名称" width="200">
                  <template #default="{ row }">
                    <el-input v-model="row.name" placeholder="如 下单日期" />
                  </template>
                </el-table-column>
                <el-table-column label="描述" min-width="220">
                  <template #default="{ row }">
                    <el-input v-model="row.description" placeholder="角色说明" />
                  </template>
                </el-table-column>
                <el-table-column label="操作" width="140" align="center">
                  <template #default="{ $index }">
                    <el-button link type="primary" size="small" :disabled="$index === 0" @click="moveDimensionRole($index, -1)">
                      <font-awesome-icon icon="arrow-up" />
                    </el-button>
                    <el-button
                      link
                      type="primary"
                      size="small"
                      :disabled="$index === dimensionRoleList.length - 1"
                      @click="moveDimensionRole($index, 1)"
                    >
                      <font-awesome-icon icon="arrow-down" />
                    </el-button>
                    <el-button link type="danger" size="small" @click="removeDimensionRole($index)">
                      <font-awesome-icon icon="trash" />
                    </el-button>
                  </template>
                </el-table-column>
              </el-table>
              <div v-if="!dimensionRolesLoading && !dimensionRoleList.length" class="dimension-role-empty">该维度还没有配置角色</div>
            </el-tab-pane>
            <el-tab-pane label="数据预览" name="preview" lazy>
              <ModelDataPreview v-if="selectedModel" :model="selectedModel" />
            </el-tab-pane>
            <el-tab-pane label="数据血缘" name="lineage" lazy>
              <ModelLineage
                v-if="selectedModel && activeDetailTab === 'lineage'"
                :model-id="selectedModel.id"
                @select-model="handleLineageModelSelect"
              />
            </el-tab-pane>
          </el-tabs>
        </div>
      </div>
    </div>

    <app-modal v-model="directoryDialogVisible" :title="directoryDialogTitle" size="md">
      <div class="modal-body">
        <form name="directoryForm" novalidate @submit.prevent="saveDirectory">
          <div class="form-group">
            <label class="form-control-label">目录名称</label>
            <input type="text" class="form-control" v-model="directoryForm.name" placeholder="请输入目录名称" />
          </div>
          <div v-if="!editingDirectoryId" class="form-group">
            <label class="form-control-label">排序</label>
            <input type="number" class="form-control" v-model.number="directoryForm.sortOrder" min="0" max="9999" />
          </div>
        </form>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="directoryDialogVisible = false"> 取消 </el-button>
          <el-button type="primary" @click="saveDirectory"> 确定 </el-button>
        </div>
      </template>
    </app-modal>

    <app-modal v-model="deleteDialogVisible" title="确认删除" size="md">
      <div class="modal-body">
        <p>{{ deleteMessage }}</p>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="deleteDialogVisible = false"> 取消 </el-button>
          <el-button type="danger" @click="confirmDelete"> 确认删除 </el-button>
        </div>
      </template>
    </app-modal>

    <app-modal v-model="materializeDialogVisible" title="模型物化" size="xl" class="materialize-modal">
      <div class="modal-body">
        <el-form label-width="100px" size="default">
          <el-row :gutter="16">
            <el-col :span="12">
              <el-form-item label="目标数据源" required>
                <el-select
                  v-model="materializeForm.dataSourceId"
                  placeholder="请选择数据源"
                  style="width: 100%"
                  @change="onDataSourceChange"
                >
                  <el-option v-for="ds in dataSources" :key="ds.id" :label="`${ds.name} (${ds.type})`" :value="ds.id" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="Schema">
                <el-select
                  v-if="materializeSchemas.length > 0"
                  v-model="materializeForm.schemaName"
                  style="width: 100%"
                  @change="checkMaterializeTableExists"
                >
                  <el-option v-for="schema in materializeSchemas" :key="schema" :label="schema" :value="schema" />
                </el-select>
                <el-input v-else v-model="materializeForm.schemaName" placeholder="默认Schema" style="width: 100%" />
              </el-form-item>
            </el-col>
          </el-row>
          <el-form-item label="表名" required>
            <el-input v-model="materializeForm.tableName" placeholder="请输入表名" style="width: 300px" />
            <div v-if="materializeTableExists" class="materialize-warning">
              <font-awesome-icon icon="exclamation-triangle" />
              目标数据源中已存在同名表，物化将覆盖该表！
            </div>
          </el-form-item>
        </el-form>

        <div v-if="isTimeDimensionModel" class="materialize-section">
          <div class="materialize-section-header">
            <span>时间维度预置数据</span>
          </div>
          <el-row :gutter="16" style="align-items: center">
            <el-col :span="8">
              <el-checkbox v-model="materializeGenerateData"> 物化后生成预置数据 </el-checkbox>
            </el-col>
            <el-col :span="8">
              <el-form-item label="起始日期" label-width="80px">
                <el-input type="date" v-model="materializeDataStart" :disabled="!materializeGenerateData" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="结束日期" label-width="80px">
                <el-input type="date" v-model="materializeDataEnd" :disabled="!materializeGenerateData" />
              </el-form-item>
            </el-col>
          </el-row>
        </div>

        <el-tabs v-model="activeMaterializeTab" class="materialize-tabs">
          <el-tab-pane label="字段类型映射" name="fields">
            <div class="materialize-section materialize-tab-body">
              <el-table :data="materializeFields" border size="small" v-loading="materializeLoading" max-height="340">
                <el-table-column prop="fieldName" label="字段名" width="140" />
                <el-table-column prop="logicalType" label="逻辑类型" width="100">
                  <template #default="{ row }">
                    <el-tag size="small">{{ row.logicalType }}</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="物理类型" width="180">
                  <template #default="{ row }">
                    <el-select v-model="row.physicalType" placeholder="选择类型" style="width: 100%">
                      <el-option v-for="pt in materializePhysicalTypes" :key="pt" :label="pt" :value="pt" />
                    </el-select>
                  </template>
                </el-table-column>
                <el-table-column label="长度" width="100">
                  <template #default="{ row }">
                    <el-input
                      v-if="needsMaterializeLength(row.logicalType)"
                      v-model="row.fieldLength"
                      type="number"
                      size="sm"
                      min="0"
                      max="65535"
                      style="width: 90px"
                    />
                    <span v-else class="muted">-</span>
                  </template>
                </el-table-column>
                <el-table-column label="精度" width="100">
                  <template #default="{ row }">
                    <el-input
                      v-if="needsMaterializePrecision(row.logicalType)"
                      v-model="row.fieldPrecision"
                      type="number"
                      size="sm"
                      min="0"
                      max="38"
                      style="width: 90px"
                    />
                    <span v-else class="muted">-</span>
                  </template>
                </el-table-column>
                <el-table-column label="小数位" width="100">
                  <template #default="{ row }">
                    <el-input
                      v-if="needsMaterializeScale(row.logicalType)"
                      v-model="row.fieldScale"
                      type="number"
                      size="sm"
                      min="0"
                      max="38"
                      style="width: 90px"
                    />
                    <span v-else class="muted">-</span>
                  </template>
                </el-table-column>
                <el-table-column label="主键" width="70">
                  <template #default="{ row }">
                    <input
                      type="checkbox"
                      :checked="!!row.isPrimaryKey"
                      @change="row.isPrimaryKey = !!$event.target.checked"
                      style="width: 16px; height: 16px; cursor: pointer; margin: 0"
                    />
                  </template>
                </el-table-column>
                <el-table-column label="非空" width="70">
                  <template #default="{ row }">
                    <input
                      type="checkbox"
                      :checked="row.isNullable === false"
                      @change="row.isNullable = !$event.target.checked"
                      style="width: 16px; height: 16px; cursor: pointer; margin: 0"
                    />
                  </template>
                </el-table-column>
                <el-table-column prop="description" label="描述" min-width="150" />
              </el-table>
            </div>
          </el-tab-pane>
          <el-tab-pane name="advanced">
            <template #label>
              <span class="materialize-advanced-tab-label">
                高级设置
                <span v-if="hasCustomizedAdvancedOptions" class="materialize-advanced-dot" title="已启用数据库特定配置" />
              </span>
            </template>
            <div class="materialize-section materialize-tab-body">
              <div v-if="!hasAdvancedOptions" class="materialize-option-empty">当前数据源暂无数据库特定设置。</div>
              <div v-for="group in materializeOptionGroups" :key="group.name" class="materialize-option-group">
                <div class="materialize-option-group-title">{{ group.name }}</div>
                <el-row :gutter="16">
                  <el-col
                    v-for="option in group.options"
                    :key="option.key"
                    v-show="isMaterializeOptionVisible(option)"
                    :span="option.type === 'textarea' ? 24 : 12"
                  >
                    <el-form-item :label="option.label" label-width="120px" class="materialize-option-item">
                      <el-select v-if="option.type === 'select'" v-model="materializeDbOptions[option.key]" style="width: 100%">
                        <el-option v-for="choice in option.choices || []" :key="choice.value" :label="choice.label" :value="choice.value" />
                      </el-select>
                      <el-select
                        v-else-if="option.type === 'fields'"
                        :model-value="getMaterializeFieldOptionValue(option)"
                        multiple
                        filterable
                        placeholder="默认"
                        style="width: 100%"
                        @update:model-value="value => setMaterializeFieldOptionValue(option, value)"
                      >
                        <el-option
                          v-for="field in materializeFields"
                          :key="field.fieldName"
                          :label="field.fieldName"
                          :value="field.fieldName"
                        />
                      </el-select>
                      <el-input
                        v-else-if="option.type === 'textarea'"
                        v-model="materializeDbOptions[option.key]"
                        type="textarea"
                        :rows="3"
                        :placeholder="option.placeholder"
                      />
                      <el-input
                        v-else-if="option.type === 'number'"
                        v-model="materializeDbOptions[option.key]"
                        type="number"
                        :min="option.min"
                        :max="option.max"
                        :placeholder="option.placeholder"
                        style="width: 160px"
                      />
                      <el-input v-else v-model="materializeDbOptions[option.key]" :placeholder="option.placeholder" />
                      <div v-if="option.description" class="materialize-option-desc">
                        {{ option.description }}
                      </div>
                    </el-form-item>
                  </el-col>
                </el-row>
              </div>
            </div>
          </el-tab-pane>
          <el-tab-pane label="SQL 预览" name="sql">
            <div class="materialize-section materialize-tab-body">
              <div v-if="materializeDDLPreviewLoading" class="materialize-ddl-loading">
                <font-awesome-icon icon="sync" spin />
                正在生成 SQL...
              </div>
              <div v-else-if="materializeDDLPreviewError" class="materialize-ddl-error">
                {{ materializeDDLPreviewError }}
              </div>
              <div v-else-if="!canMaterialize" class="materialize-option-empty">请先完善物化信息后查看 SQL 预览。</div>
              <div v-else-if="materializeDDLPreview" class="materialize-ddl-preview">
                <div class="materialize-ddl-header">
                  <span>DDL 预览</span>
                  <el-button link size="small" class="materialize-ddl-refresh" @click="previewMaterializeDDL()">
                    <font-awesome-icon icon="sync" /> 刷新
                  </el-button>
                </div>
                <pre class="ddl-code">{{ materializeDDLPreview }}</pre>
              </div>
              <div v-else class="materialize-option-empty">暂无 SQL 预览。</div>
            </div>
          </el-tab-pane>
        </el-tabs>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="materializeDialogVisible = false"> 取消 </el-button>
          <el-button type="primary" :disabled="materializeLoading || !canMaterialize" @click="confirmMaterialize">
            <font-awesome-icon icon="database" />
            执行物化
          </el-button>
        </div>
      </template>
    </app-modal>
  </div>
</template>

<script lang="ts" src="./data-model.component.ts"></script>

<style scoped>
.data-model-container {
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 0 0 12px;
}

.page-title {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 20px;
  font-weight: 600;
  line-height: 1.35;
}

.page-header-actions {
  display: flex;
  gap: 8px;
}

.data-model-layout {
  display: flex;
  flex: 1;
  min-height: 0;
  gap: 0;
}

.tree-panel {
  position: relative;
  width: 280px;
  min-width: 260px;
  border-right: 1px solid var(--el-border-color-lighter);
  display: flex;
  flex-direction: column;
  background: var(--el-fill-color-lighter);
}

.tree-header {
  padding: 12px 14px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.tree-header h5 {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
}

.tree-body {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
}

.custom-tree-node {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 14px;
  padding-right: 8px;
  min-width: 0;
}

.node-main {
  display: flex;
  align-items: center;
  flex: 1;
  min-width: 0;
  overflow: hidden;
}

.node-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-icon {
  flex-shrink: 0;
  margin-right: 6px;
}

.folder-icon {
  color: var(--el-text-color-secondary);
}

.model-icon {
  color: var(--el-color-primary);
}

.tree-node-actions {
  display: none;
  gap: 0;
  align-items: center;
  flex-shrink: 0;
}

.tree-node-actions :deep(.el-button) {
  height: 20px;
  margin-left: 0;
  padding: 0 1px;
}

.tree-node-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.tree-more-action {
  display: inline-flex;
  align-items: center;
  margin: 0;
}

.custom-tree-node:hover .tree-node-actions {
  display: inline-flex;
}

.detail-panel {
  flex: 1;
  overflow-y: auto;
  background: var(--el-fill-color-light);
}

.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: var(--el-text-color-secondary);
}

.model-detail {
  background: #fff;
  border-radius: 4px;
  padding: 24px;
}

.detail-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-bottom: 16px;
}

.detail-header h4 {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
}

.detail-info {
  margin-bottom: 24px;
}

.detail-tabs {
  margin-top: 4px;
}

.detail-tabs :deep(.el-tabs__content) {
  padding-top: 8px;
}

.muted {
  color: var(--el-text-color-placeholder);
}

.model-detail-form :deep(.el-form-item__content) {
  line-height: 28px;
}

.detail-value {
  font-size: 14px;
  color: var(--el-text-color-primary);
}

.detail-description {
  display: block;
  white-space: pre-wrap;
  word-break: break-all;
  line-height: 1.6;
}

.table-schema,
.table-name {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, Courier, monospace;
  font-size: 13px;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-light);
  border-radius: 3px;
  padding: 1px 6px;
  color: var(--el-text-color-primary);
}

.table-schema {
  color: var(--el-text-color-regular);
}

.table-dot {
  color: var(--el-text-color-placeholder);
  margin: 0 2px;
  font-weight: bold;
}

.materialize-warning {
  margin-top: 8px;
  color: var(--el-color-warning);
  font-size: 13px;
}

.materialize-section {
  margin-top: 20px;
}

.materialize-section-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
  font-weight: 600;
}

.materialize-tabs {
  margin-top: 16px;
}

.materialize-tabs :deep(.el-tabs__header) {
  margin-bottom: 12px;
}

.materialize-tab-body {
  margin-top: 0;
}

.materialize-advanced-tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.materialize-advanced-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--el-color-primary);
}

.materialize-option-group + .materialize-option-group {
  margin-top: 12px;
}

.materialize-option-group-title {
  margin-bottom: 8px;
  color: var(--el-text-color-regular);
  font-size: 13px;
  font-weight: 600;
}

.materialize-option-item {
  margin-bottom: 14px;
}

.materialize-option-item :deep(.el-form-item__label) {
  font-size: 13px;
}

.materialize-option-desc {
  margin-top: 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.materialize-option-empty {
  padding: 24px;
  color: var(--el-text-color-secondary);
  text-align: center;
  font-size: 13px;
}

.materialize-ddl-preview {
  margin-top: 0;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  background: #1e1e1e;
  overflow: hidden;
}

.materialize-ddl-refresh {
  color: #d4d4d4;
}

.materialize-ddl-loading,
.materialize-ddl-error {
  padding: 24px;
  text-align: center;
  font-size: 13px;
  border-radius: 4px;
}

.materialize-ddl-loading {
  color: var(--el-text-color-regular);
  background: var(--el-fill-color-light);
}

.materialize-ddl-error {
  color: var(--el-color-danger);
  background: var(--el-color-danger-light-9);
}

.materialize-ddl-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 12px;
  background: #323232;
  color: #fff;
  font-size: 13px;
}

.ddl-code {
  margin: 0;
  padding: 12px;
  color: #d4d4d4;
  font-family: 'Consolas', 'Monaco', 'Courier New', monospace;
  font-size: 13px;
  line-height: 1.6;
  overflow-x: auto;
  max-height: 300px;
}

.dimension-role-header {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.dimension-role-hint {
  flex: 1 1 320px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

.dimension-role-actions {
  display: flex;
  gap: 8px;
}

.dimension-role-empty {
  padding: 24px;
  color: var(--el-text-color-secondary);
  text-align: center;
  font-size: 13px;
}

.degenerate-fields-hint {
  margin-bottom: 8px;
}
</style>
