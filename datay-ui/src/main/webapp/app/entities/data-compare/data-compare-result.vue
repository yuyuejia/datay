<template>
  <div class="data-compare-result-page">
    <div class="result-page-header">
      <div class="result-page-heading">
        <el-button link type="primary" class="back-button" @click="goBack">
          <font-awesome-icon icon="arrow-left" />
          <span>返回列表</span>
        </el-button>
        <div class="heading-main">
          <h2 id="page-heading" class="result-title">
            <span>比对结果</span>
            <span v-if="taskName" class="result-task-name">{{ taskName }}</span>
          </h2>
          <div v-if="activeResult" class="heading-tags">
            <el-tag v-if="isLatestResult" type="success" effect="light" round>最近一次</el-tag>
            <el-tag v-else type="info" effect="light" round>历史执行</el-tag>
            <el-tag v-if="isTaskRunning(activeResult)" type="warning" effect="light" round>
              <span class="running-dot"></span>
              自动刷新中
            </el-tag>
          </div>
        </div>
      </div>
      <div class="result-actions">
        <el-select
          v-if="results.length"
          class="history-select"
          :model-value="activeResult?.jobInstanceId || activeResult?.id || ''"
          placeholder="切换历史执行实例"
          @change="selectHistoryResult"
        >
          <el-option
            v-for="item in results"
            :key="item.jobInstanceId || item.id"
            :value="item.jobInstanceId || item.id"
            :label="historyOptionLabel(item)"
          />
        </el-select>
        <el-button :loading="isLoading" @click="refresh">
          <font-awesome-icon v-if="!isLoading" icon="sync" />
          <span>刷新</span>
        </el-button>
        <el-button
          type="primary"
          :disabled="!activeResult || !hasDownloadableResult || downloadingResult"
          :loading="downloadingResult"
          @click="downloadResult(activeResult)"
        >
          下载差异文件
        </el-button>
        <el-button
          :disabled="!activeResult?.jobInstanceId || !hasDownloadableSummary || downloadingSummary"
          :loading="downloadingSummary"
          @click="downloadSummary(activeResult)"
        >
          下载汇总文件
        </el-button>
        <el-button :disabled="!activeResult?.jobId || !activeResult?.instanceCode" @click="openLog(activeResult)"> 查看日志 </el-button>
      </div>
    </div>

    <div v-if="isLoading && !activeResult" class="detail-loading">
      <span class="loading-dot"></span>
      正在加载比对结果...
    </div>
    <div v-else-if="!activeResult" class="detail-empty">{{ loadError || '暂无比对结果' }}</div>
    <template v-else>
      <div class="compare-summary-grid">
        <div class="summary-card">
          <div class="summary-label-row">
            <span class="summary-label">左侧行数</span>
          </div>
          <div class="summary-value">{{ activeResult.leftRowCount ?? '-' }}</div>
        </div>
        <div class="summary-card">
          <div class="summary-label-row">
            <span class="summary-label">右侧行数</span>
          </div>
          <div class="summary-value">{{ activeResult.rightRowCount ?? '-' }}</div>
        </div>
        <template v-if="activeResult.compareDetail !== false">
          <div class="summary-card summary-card-success">
            <div class="summary-label-row">
              <span class="summary-label">一致行数</span>
            </div>
            <div class="summary-value">{{ activeResult.sameRowCount ?? '-' }}</div>
          </div>
          <div class="summary-card" :class="(activeResult.diffRowCount || 0) > 0 ? 'summary-card-danger' : 'summary-card-success'">
            <div class="summary-label-row">
              <span class="summary-label">差异行数</span>
            </div>
            <div class="summary-value">{{ activeResult.diffRowCount ?? '-' }}</div>
          </div>
          <div
            class="summary-card summary-card-left summary-card-clickable"
            :class="{ active: activeCategory === 'ONLY_LEFT' }"
            title="点击查看左侧多出的数据"
            @click="selectCategory('ONLY_LEFT')"
          >
            <div class="summary-label-row">
              <span class="summary-label">左侧多出</span>
              <span class="summary-link">查看 ›</span>
            </div>
            <div class="summary-value">{{ activeResult.onlyLeftCount ?? '-' }}</div>
          </div>
          <div
            class="summary-card summary-card-right summary-card-clickable"
            :class="{ active: activeCategory === 'ONLY_RIGHT' }"
            title="点击查看右侧多出的数据"
            @click="selectCategory('ONLY_RIGHT')"
          >
            <div class="summary-label-row">
              <span class="summary-label">右侧多出</span>
              <span class="summary-link">查看 ›</span>
            </div>
            <div class="summary-value">{{ activeResult.onlyRightCount ?? '-' }}</div>
          </div>
          <div
            class="summary-card summary-card-value summary-card-clickable"
            :class="{ active: activeCategory === 'VALUE_DIFF' }"
            title="点击查看字段值不同的数据"
            @click="selectCategory('VALUE_DIFF')"
          >
            <div class="summary-label-row">
              <span class="summary-label">内容差异</span>
              <span class="summary-link">查看 ›</span>
            </div>
            <div class="summary-value">{{ activeResult.valueDiffCount ?? '-' }}</div>
          </div>
        </template>
        <template v-else>
          <div class="summary-card" :class="(activeResult.diffRowCount || 0) > 0 ? 'summary-card-danger' : 'summary-card-success'">
            <div class="summary-label-row">
              <span class="summary-label">记录数差异</span>
            </div>
            <div class="summary-value">{{ activeResult.diffRowCount ?? '-' }}</div>
          </div>
        </template>
      </div>

      <el-alert
        v-if="activeResult.jobMessage"
        type="error"
        :closable="false"
        :title="activeResult.jobMessage"
        class="mt-3 job-message-alert"
      />

      <div v-if="(activeResult.tables || []).length > 1" class="table-result-section section-card">
        <div class="detail-section-title">
          <span class="section-title-text">表比对结果</span>
          <span class="section-hint-text">共 {{ activeResult.tables?.length }} 张表，点击行查看该表明细</span>
        </div>
        <el-table
          :data="activeResult.tables"
          class="table-result-list"
          style="width: 100%"
          highlight-current-row
          :current-row-key="selectedTable?.index"
          row-key="index"
          @row-click="row => selectTable(row.index)"
        >
          <el-table-column label="左侧表" min-width="150" show-overflow-tooltip>
            <template #default="scope">{{ scope.row.leftTable || '-' }}</template>
          </el-table-column>
          <el-table-column label="右侧表" min-width="150" show-overflow-tooltip>
            <template #default="scope">{{ scope.row.rightTable || '-' }}</template>
          </el-table-column>
          <el-table-column label="左/右行数" width="120">
            <template #default="scope">{{ scope.row.leftRowCount ?? '-' }} / {{ scope.row.rightRowCount ?? '-' }}</template>
          </el-table-column>
          <el-table-column v-if="activeResult.compareDetail !== false" label="一致" width="80">
            <template #default="scope">{{ scope.row.sameRowCount ?? '-' }}</template>
          </el-table-column>
          <el-table-column :label="activeResult.compareDetail === false ? '记录数差异' : '差异'" width="100">
            <template #default="scope">
              <el-tag :type="(scope.row.diffRowCount || 0) > 0 ? 'danger' : 'success'" effect="light">
                {{ scope.row.diffRowCount ?? '-' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column v-if="activeResult.compareDetail !== false" label="左多/右多" width="110">
            <template #default="scope">{{ scope.row.onlyLeftCount ?? '-' }} / {{ scope.row.onlyRightCount ?? '-' }}</template>
          </el-table-column>
          <el-table-column v-if="activeResult.compareDetail !== false" label="内容差异" width="90">
            <template #default="scope">{{ scope.row.valueDiffCount ?? '-' }}</template>
          </el-table-column>
          <el-table-column label="操作" :width="activeResult.compareDetail === false ? 100 : 250" fixed="right">
            <template #default="scope">
              <template v-if="activeResult.compareDetail !== false">
                <el-button type="primary" size="small" @click.stop="selectTable(scope.row.index)">查看明细</el-button>
                <el-button type="primary" size="small" @click.stop="downloadResult(activeResult, scope.row)">下载差异</el-button>
              </template>
              <el-button type="info" size="small" @click.stop="downloadSummary(activeResult, scope.row)">下载汇总</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-if="activeResult.compareDetail !== false" class="detail-section section-card">
        <div class="detail-section-title">
          <span class="section-title-text">
            差异明细
            <span v-if="selectedTable" class="detail-table-name">
              {{ selectedTable.leftTable || '-' }} → {{ selectedTable.rightTable || '-' }}
            </span>
          </span>
          <span v-if="detailTruncated" class="section-hint-text">仅展示前 100 行，完整结果请下载文件</span>
        </div>

        <div class="category-tabs">
          <button
            v-for="cat in CATEGORIES"
            :key="cat.key"
            type="button"
            class="category-tab"
            :class="['category-tab-' + cat.key.toLowerCase(), { active: activeCategory === cat.key }]"
            @click="selectCategory(cat.key)"
          >
            <span class="category-tab-main">
              <span class="category-tab-title-row">
                <span class="category-tab-dot"></span>
                <span class="category-tab-label">{{ cat.label }}</span>
              </span>
              <span class="category-tab-desc">{{ cat.shortLabel }}</span>
            </span>
            <span class="category-tab-count">{{ categoryCount(cat.key) ?? '-' }}</span>
          </button>
        </div>
        <div class="category-description">{{ currentCategory.description }}</div>

        <div class="detail-toolbar">
          <el-checkbox v-model="selectAllCategory" :disabled="!allowCompensation || currentCategoryTotal <= 0">
            全选当前分类（共 {{ currentCategoryTotal }} 条）
          </el-checkbox>
          <span v-if="selectAllCategory" class="detail-toolbar-hint">已选择当前分类全部差异数据，不受页面 100 行预览限制</span>
          <span class="detail-toolbar-spacer"></span>
          <span class="detail-selection-count">
            已选 <strong>{{ selectedCompensationCount }}</strong> 条
          </span>
          <el-button
            type="primary"
            :disabled="!allowCompensation || selectedCompensationCount <= 0"
            :title="allowCompensation ? '' : '仅成功执行的 CSV 明细结果支持数据补偿'"
            @click="openCompensationDialog"
          >
            <font-awesome-icon icon="bolt" />
            <span>数据补偿</span>
          </el-button>
        </div>
        <div v-if="!allowCompensation" class="detail-compensation-disabled">
          当前结果不支持数据补偿：仅成功执行、明细比对模式且格式为 CSV 的结果可执行补偿。
        </div>

        <div v-if="detailLoading" class="detail-loading">正在加载{{ currentCategory.label }}数据...</div>
        <el-table
          v-else-if="visibleColumns.length && detailRows.length"
          ref="detailTableRef"
          :data="detailRows"
          class="detail-table"
          style="width: 100%"
          max-height="520"
          @selection-change="onDetailSelectionChange"
        >
          <el-table-column v-if="allowCompensation" type="selection" width="48" fixed="left" />
          <el-table-column
            v-for="column in visibleColumns"
            :key="column"
            :prop="isMergedField(column) ? undefined : column"
            :label="detailColumnLabel(column)"
            :min-width="isMergedField(column) ? 220 : 160"
            :show-overflow-tooltip="!isMergedField(column)"
          >
            <template #default="scope">
              <el-tag v-if="column === 'diff_type'" :type="diffTypeTagType(scope.row[column])" size="small" effect="light">
                {{ detailCellValue(column, scope.row[column]) }}
              </el-tag>
              <div v-else-if="isMergedField(column)" class="field-compare" :class="{ 'is-diff': isMergedFieldDiff(scope.row, column) }">
                <div class="field-compare-item field-compare-left">
                  <span class="field-side">左</span>
                  <span class="field-value">{{ displayCellValue(scope.row['left__' + mergedFieldName(column)]) }}</span>
                </div>
                <div class="field-compare-item field-compare-right">
                  <span class="field-side">右</span>
                  <span class="field-value">{{ displayCellValue(scope.row['right__' + mergedFieldName(column)]) }}</span>
                </div>
              </div>
              <span v-else>{{ scope.row[column] }}</span>
            </template>
          </el-table-column>
        </el-table>
        <div v-else class="detail-empty">{{ detailHint || currentCategory.emptyText }}</div>
      </div>
      <div v-else class="detail-section section-card">
        <div class="detail-empty">本次仅比对记录数，未生成差异明细</div>
      </div>
    </template>

    <el-dialog v-model="logDialogVisible" title="任务日志" width="80%" destroy-on-close>
      <pre class="log-content">{{ logContent || '暂无日志' }}</pre>
      <template #footer>
        <el-button @click="refreshLog">刷新</el-button>
        <el-button type="primary" @click="logDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="compensationDialogVisible"
      title="数据补偿"
      width="760px"
      :close-on-click-modal="false"
      :before-close="handleCompensationClose"
      destroy-on-close
      @closed="onCompensationDialogClosed"
    >
      <div class="compensation-dialog">
        <div class="compensation-form-row">
          <span class="compensation-label">补偿方向</span>
          <el-radio-group v-model="compensationDirection" :disabled="compensationExecuting || Boolean(compensationRecord)">
            <el-radio-button label="LEFT_TO_RIGHT">左侧为准 → 补偿右侧</el-radio-button>
            <el-radio-button label="RIGHT_TO_LEFT">右侧为准 → 补偿左侧</el-radio-button>
          </el-radio-group>
        </div>

        <div v-if="compensationLoading" class="detail-loading">正在生成 SQL 预览...</div>
        <el-alert v-else-if="compensationError" type="error" :closable="false" :title="compensationError" class="compensation-error" />
        <template v-else-if="compensationPreview">
          <div class="compensation-summary">
            <div class="compensation-summary-item">
              <span class="compensation-summary-label">补偿操作</span>
              <el-tag
                :type="compensationPreview.action === 'DELETE' ? 'danger' : compensationPreview.action === 'UPDATE' ? 'warning' : 'success'"
                effect="light"
              >
                {{ actionLabel(compensationPreview.action) }}
              </el-tag>
            </div>
            <div class="compensation-summary-item">
              <span class="compensation-summary-label">源数据（{{ compensationPreview.sourceSide }}）</span>
              <span class="compensation-summary-value">
                {{ compensationPreview.sourceDataSourceName }} / {{ compensationPreview.sourceSchema }}.{{
                  compensationPreview.sourceTable
                }}
              </span>
            </div>
            <div class="compensation-summary-item">
              <span class="compensation-summary-label">目标表（{{ compensationPreview.targetSide }}）</span>
              <span class="compensation-summary-value">
                {{ compensationPreview.targetDataSourceName }} / {{ compensationPreview.targetSchema }}.{{
                  compensationPreview.targetTable
                }}
              </span>
            </div>
            <div class="compensation-summary-item">
              <span class="compensation-summary-label">数据范围</span>
              <span class="compensation-summary-value">
                {{
                  compensationPreview.selectionMode === 'ALL'
                    ? `全选当前分类，共 ${compensationPreview.totalCount ?? 0} 条`
                    : `选中 ${compensationPreview.totalCount ?? 0} 条`
                }}
              </span>
            </div>
          </div>

          <el-alert
            v-for="(warning, idx) in compensationPreview.warnings || []"
            :key="idx"
            type="warning"
            :closable="false"
            :title="warning"
            class="compensation-warning"
          />

          <div v-if="(compensationPreview.statements || []).length" class="compensation-sql-list">
            <div class="compensation-subtitle">
              SQL 预览
              <span v-if="compensationPreview.truncatedStatements" class="compensation-subtitle-hint">
                仅展示前 {{ (compensationPreview.statements || []).length }} 条示例，执行时将处理全部
                {{ compensationPreview.totalCount }} 条
              </span>
            </div>
            <div v-for="(stmt, idx) in compensationPreview.statements" :key="idx" class="compensation-sql-item">
              <div class="compensation-sql-head">
                <span class="compensation-sql-index">#{{ idx + 1 }}</span>
                <span v-if="stmt.rowId" class="compensation-sql-row">结果行 {{ stmt.rowId }}</span>
              </div>
              <pre class="compensation-sql">{{ stmt.sql }}</pre>
              <div class="compensation-sql-params">参数：{{ statementParamsText(stmt) }}</div>
            </div>
          </div>
          <div v-else class="compensation-no-sql">暂无可展示的 SQL 示例，请查看上方提示。</div>

          <el-checkbox
            v-if="compensationPreview.action === 'DELETE' && !compensationRecord"
            v-model="deleteConfirmChecked"
            class="compensation-delete-confirm"
          >
            我已确认将从目标表删除上述数据，且了解该操作不可恢复
          </el-checkbox>
        </template>

        <div v-if="compensationRecord" class="compensation-result">
          <div class="compensation-result-head">
            <span class="compensation-subtitle">执行结果</span>
            <el-tag :type="compensationStatusTagType(compensationRecord.status)" effect="light">
              {{ compensationStatusLabel(compensationRecord.status) }}
            </el-tag>
          </div>
          <el-progress
            :percentage="compensationProgressPercent"
            :status="compensationRecord.status === 'SUCCESS' ? 'success' : compensationRecord.status === 'FAILED' ? 'exception' : undefined"
            :stroke-width="10"
          />
          <div class="compensation-result-stats">
            <span>总数 {{ compensationRecord.totalCount ?? 0 }}</span>
            <span class="stat-success">成功 {{ compensationRecord.successCount ?? 0 }}</span>
            <span class="stat-skipped">跳过 {{ compensationRecord.skippedCount ?? 0 }}</span>
            <span class="stat-failed">失败 {{ compensationRecord.failedCount ?? 0 }}</span>
          </div>
          <div v-if="compensationRecord.message" class="compensation-result-message">{{ compensationRecord.message }}</div>
          <el-table
            v-if="(compensationRecord.failureDetails || []).length"
            :data="compensationRecord.failureDetails"
            size="small"
            class="compensation-failure-table"
            max-height="180"
          >
            <el-table-column label="结果行" width="90">
              <template #default="scope">{{ scope.row.rowId ?? '-' }}</template>
            </el-table-column>
            <el-table-column label="主键" min-width="150">
              <template #default="scope">
                <span v-if="scope.row.keys">{{
                  Object.entries(scope.row.keys)
                    .map(([k, v]) => `${k}=${v}`)
                    .join(', ')
                }}</span>
                <span v-else>-</span>
              </template>
            </el-table-column>
            <el-table-column label="失败原因" min-width="220" show-overflow-tooltip>
              <template #default="scope">{{ scope.row.message || '-' }}</template>
            </el-table-column>
          </el-table>
          <div v-if="compensationTerminal && compensationRecord.status !== 'FAILED'" class="compensation-result-tip">
            补偿已写入目标数据源，如需确认效果请重新执行一次数据比对。
          </div>
        </div>
      </div>
      <template #footer>
        <el-button v-if="!compensationTerminal" :disabled="compensationExecuting" @click="compensationDialogVisible = false">
          取消
        </el-button>
        <el-button
          v-if="!compensationTerminal"
          type="danger"
          :loading="compensationExecuting"
          :disabled="!canSubmitCompensation"
          @click="submitCompensation"
        >
          {{ compensationExecuting ? '执行中...' : '确认执行补偿' }}
        </el-button>
        <el-button v-else type="primary" @click="compensationDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script lang="ts" src="./data-compare-result.component.ts"></script>

<style scoped>
.data-compare-result-page {
  padding: 20px 24px;
  background: #fff;
  border-radius: 6px;
}

/* 页头 */
.result-page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 18px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--el-border-color-light);
}
.result-page-heading {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  min-width: 0;
}
.back-button {
  flex: none;
  white-space: nowrap;
}
.back-button :deep(.svg-inline--fa) {
  margin-right: 4px;
}
.heading-main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
  min-width: 0;
  line-height: 1;
}
.result-title,
#page-heading.result-title {
  display: inline-flex;
  align-items: center;
  justify-content: flex-start;
  flex-wrap: wrap;
  gap: 8px;
  min-height: 32px;
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  line-height: 1;
  color: var(--el-text-color-primary);
}
.result-task-name {
  max-width: 520px;
  overflow: hidden;
  padding-left: 10px;
  border-left: 1px solid var(--el-border-color);
  color: var(--el-text-color-regular);
  font-size: 15px;
  font-weight: 500;
  line-height: 1.4;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.heading-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-height: 32px;
}
.heading-tags :deep(.el-tag) {
  margin: 0;
  line-height: 1;
}
.running-dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 5px;
  border-radius: 50%;
  background: currentColor;
  animation: pulse 1.2s ease-in-out infinite;
}
@keyframes pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.35;
  }
}
.result-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
  flex: 1;
  min-width: 320px;
}
.history-select {
  width: 420px;
  max-width: 100%;
}

/* 汇总卡片 */
.compare-summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(136px, 1fr));
  gap: 12px;
  margin-bottom: 4px;
}
.summary-card {
  --card-accent: #64748b;
  --card-tint: #f8fafc;
  position: relative;
  padding: 16px 16px 14px;
  overflow: hidden;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  transition:
    transform 0.15s ease,
    box-shadow 0.15s ease,
    border-color 0.15s ease,
    background-color 0.15s ease;
}
.summary-card::before {
  content: '';
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 3px;
  background: var(--card-accent);
}
.summary-card:hover {
  transform: translateY(-1px);
  box-shadow: 0 6px 16px rgb(15 23 42 / 8%);
}
.summary-card-clickable {
  cursor: pointer;
}
.summary-card-clickable:hover {
  border-color: var(--card-accent);
}
.summary-card-clickable.active {
  background: var(--card-tint);
  border-color: var(--card-accent);
  box-shadow: 0 0 0 1px var(--card-accent) inset;
}
.summary-card-success {
  --card-accent: #16a34a;
  --card-tint: #f0fdf4;
}
.summary-card-danger {
  --card-accent: #dc2626;
  --card-tint: #fef2f2;
}
.summary-card-left {
  --card-accent: #ef4444;
  --card-tint: #fef2f2;
}
.summary-card-right {
  --card-accent: #f59e0b;
  --card-tint: #fffbeb;
}
.summary-card-value {
  --card-accent: #2563eb;
  --card-tint: #eff6ff;
}
.summary-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 18px;
  margin-bottom: 8px;
}
.summary-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  white-space: nowrap;
}
.summary-link {
  color: var(--card-accent);
  font-size: 12px;
  opacity: 0;
  transition: opacity 0.15s ease;
}
.summary-card-clickable:hover .summary-link,
.summary-card-clickable.active .summary-link {
  opacity: 1;
}
.summary-value {
  color: var(--card-accent);
  font-size: 24px;
  font-weight: 600;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
}
.summary-card-success .summary-value,
.summary-card-danger .summary-value {
  color: var(--card-accent);
}

.job-message-alert {
  margin-top: 14px;
}
.job-message-alert :deep(.el-alert__title) {
  white-space: pre-wrap;
  word-break: break-word;
}

/* 区块卡片 */
.section-card {
  margin-top: 16px;
  padding: 16px 18px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.detail-section-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.section-title-text {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--el-text-color-primary);
  font-size: 15px;
  font-weight: 600;
}
.section-title-text::before {
  content: '';
  display: inline-block;
  width: 3px;
  height: 14px;
  border-radius: 2px;
  background: var(--el-color-primary);
}
.section-hint-text {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  font-weight: 400;
}
.detail-table-name {
  padding: 2px 9px;
  background: var(--el-color-primary-light-9);
  border-radius: 10px;
  color: var(--el-color-primary);
  font-size: 12px;
  font-weight: 500;
}
.table-result-list {
  --el-table-header-bg-color: var(--el-fill-color-light);
  --el-table-row-hover-bg-color: var(--el-fill-color-lighter);
  font-size: 13px;
}
.table-result-list :deep(th.el-table__cell) {
  height: 40px;
  padding: 0;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-secondary);
  font-size: 12.5px;
  font-weight: 600;
}
.table-result-list :deep(th .cell) {
  white-space: nowrap;
}
.table-result-list :deep(td.el-table__cell) {
  padding: 9px 0;
  border-bottom-color: var(--el-border-color-lighter);
}
.table-result-list :deep(.el-table__fixed-right) {
  box-shadow: -8px 0 16px rgba(15, 23, 42, 0.06);
}
.table-result-list :deep(.el-table__row) {
  cursor: pointer;
}

/* 分类标签 */
.category-tabs {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 10px;
}
.category-tab {
  --tab-accent: #64748b;
  --tab-tint: #f8fafc;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  text-align: left;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  cursor: pointer;
  color: var(--el-text-color-regular);
  transition:
    transform 0.15s ease,
    box-shadow 0.15s ease,
    border-color 0.15s ease,
    background-color 0.15s ease;
}
.category-tab:hover {
  transform: translateY(-1px);
  border-color: var(--tab-accent);
  box-shadow: 0 4px 12px rgb(15 23 42 / 6%);
}
.category-tab.active {
  background: var(--tab-tint);
  border-color: var(--tab-accent);
  box-shadow: 0 0 0 1px var(--tab-accent) inset;
}
.category-tab-only_left {
  --tab-accent: #ef4444;
  --tab-tint: #fef2f2;
}
.category-tab-only_right {
  --tab-accent: #f59e0b;
  --tab-tint: #fffbeb;
}
.category-tab-value_diff {
  --tab-accent: #2563eb;
  --tab-tint: #eff6ff;
}
.category-tab-main {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.category-tab-title-row {
  display: inline-flex;
  align-items: center;
  gap: 7px;
}
.category-tab-dot {
  width: 8px;
  height: 8px;
  flex: none;
  border-radius: 50%;
  background: var(--tab-accent);
}
.category-tab-label {
  color: var(--el-text-color-primary);
  font-size: 14px;
  font-weight: 600;
}
.category-tab.active .category-tab-label {
  color: var(--tab-accent);
}
.category-tab-desc {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.category-tab-count {
  flex: none;
  min-width: 38px;
  padding: 2px 10px;
  text-align: center;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 999px;
  color: var(--el-text-color-regular);
  font-size: 13px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.category-tab.active .category-tab-count {
  background: var(--tab-accent);
  border-color: var(--tab-accent);
  color: #fff;
}
.category-description {
  margin-bottom: 12px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

/* 明细表格 */
.detail-table {
  overflow: hidden;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.detail-table :deep(th.el-table__cell) {
  background: var(--el-fill-color-light);
  color: var(--el-text-color-regular);
  font-size: 12.5px;
  font-weight: 600;
}
.detail-table :deep(td.el-table__cell) {
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.field-compare {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 2px 0;
  font-size: 12.5px;
  line-height: 1.4;
}
.field-compare-item {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  min-width: 0;
  padding: 2px 6px;
  border-radius: 3px;
}
.field-side {
  flex: none;
  padding: 0 4px;
  border-radius: 3px;
  background: var(--el-fill-color);
  color: var(--el-text-color-secondary);
  font-size: 11px;
  font-weight: 600;
  line-height: 16px;
}
.field-value {
  min-width: 0;
  word-break: break-word;
}
.field-compare.is-diff .field-compare-left {
  background: #fff1f0;
  box-shadow: inset 2px 0 0 #ef4444;
  color: #b91c1c;
  font-weight: 600;
}
.field-compare.is-diff .field-compare-left .field-side {
  background: #fee2e2;
  color: #b91c1c;
}
.field-compare.is-diff .field-compare-right {
  background: #f0fdf4;
  box-shadow: inset 2px 0 0 #22c55e;
  color: #15803d;
  font-weight: 600;
}
.field-compare.is-diff .field-compare-right .field-side {
  background: #dcfce7;
  color: #15803d;
}
/* 空状态与加载 */
.detail-loading,
.detail-empty {
  padding: 44px 24px;
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  background: var(--el-fill-color-lighter);
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
}
.loading-dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  margin-right: 8px;
  border-radius: 50%;
  background: var(--el-color-primary);
  animation: pulse 1.2s ease-in-out infinite;
}

.log-content {
  max-height: 60vh;
  overflow: auto;
  padding: 14px;
  background: #0b1020;
  border-radius: 6px;
  color: #e5e7eb;
  white-space: pre-wrap;
  word-break: break-all;
  font-size: 12px;
  line-height: 1.6;
}

/* 差异选择与补偿 */
.detail-toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
  padding: 10px 12px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.detail-toolbar-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.detail-toolbar-spacer {
  flex: 1 1 auto;
}
.detail-selection-count {
  color: var(--el-text-color-regular);
  font-size: 12.5px;
}
.detail-selection-count strong {
  color: var(--el-color-primary);
  font-weight: 600;
}
.detail-compensation-disabled {
  margin: -4px 0 12px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

/* 数据补偿弹窗 */
.compensation-dialog {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.compensation-form-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.compensation-label {
  color: var(--el-text-color-regular);
  font-size: 13px;
  font-weight: 600;
}
.compensation-summary {
  display: grid;
  grid-template-columns: 1fr;
  gap: 10px;
  padding: 12px 14px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.compensation-summary-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
}
.compensation-summary-label {
  flex: none;
  color: var(--el-text-color-secondary);
  font-size: 12.5px;
}
.compensation-summary-value {
  min-width: 0;
  color: var(--el-text-color-primary);
  font-size: 12.5px;
  word-break: break-all;
}
.compensation-warning {
  margin: 0;
}
.compensation-subtitle {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
  color: var(--el-text-color-primary);
  font-size: 13px;
  font-weight: 600;
}
.compensation-subtitle-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  font-weight: 400;
}
.compensation-sql-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 300px;
  overflow: auto;
  padding-right: 2px;
}
.compensation-sql-item {
  padding: 10px 12px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.compensation-sql-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.compensation-sql-index {
  color: var(--el-color-primary);
  font-weight: 600;
}
.compensation-sql {
  margin: 0;
  padding: 8px 10px;
  background: #0b1020;
  border-radius: 5px;
  color: #e5e7eb;
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-all;
}
.compensation-sql-params {
  margin-top: 6px;
  color: var(--el-text-color-regular);
  font-size: 12px;
  line-height: 1.5;
  word-break: break-all;
}
.compensation-no-sql {
  padding: 14px;
  color: var(--el-text-color-secondary);
  font-size: 12.5px;
  text-align: center;
  background: var(--el-fill-color-lighter);
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
}
.compensation-delete-confirm {
  color: var(--el-color-danger);
}
.compensation-result {
  padding: 12px 14px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.compensation-result-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.compensation-result-head .compensation-subtitle {
  margin-bottom: 0;
}
.compensation-result-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  margin-top: 10px;
  color: var(--el-text-color-regular);
  font-size: 12.5px;
}
.compensation-result-stats .stat-success {
  color: #15803d;
}
.compensation-result-stats .stat-skipped {
  color: var(--el-text-color-secondary);
}
.compensation-result-stats .stat-failed {
  color: #b91c1c;
}
.compensation-result-message {
  margin-top: 8px;
  color: var(--el-text-color-regular);
  font-size: 12.5px;
  line-height: 1.5;
}
.compensation-failure-table {
  margin-top: 10px;
  border-radius: 6px;
  overflow: hidden;
}
.compensation-result-tip {
  margin-top: 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

@media (max-width: 1100px) {
  .result-actions {
    justify-content: flex-start;
  }
  .category-tabs {
    grid-template-columns: 1fr;
  }
  .compensation-summary {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 767px) {
  .data-compare-result-page {
    padding: 16px;
  }
  .result-page-header {
    flex-direction: column;
  }
  .result-actions {
    width: 100%;
    min-width: 0;
  }
  .history-select {
    width: 100%;
  }
  .result-task-name {
    max-width: 100%;
  }
}
</style>
