<template>
  <div class="execution-load-panel">
    <div class="load-header">
      <h2 class="load-title">
        <font-awesome-icon icon="chart-line" class="load-title-icon" />
        <span>近 24 小时任务执行负载</span>
        <span class="load-subtitle">按创建时间统计 · 含 DAG 子任务</span>
      </h2>
      <div class="load-header-actions">
        <font-awesome-icon v-if="loading" icon="sync" spin class="load-loading" />
        <div class="load-switch" role="group" aria-label="分布维度">
          <button type="button" class="load-switch-btn" :class="{ active: loadDimension === 'status' }" @click="loadDimension = 'status'">
            按状态
          </button>
          <button type="button" class="load-switch-btn" :class="{ active: loadDimension === 'type' }" @click="loadDimension = 'type'">
            按类型
          </button>
        </div>
        <button type="button" class="load-toggle" @click="expanded = !expanded">{{ expanded ? '收起' : '展开' }}</button>
      </div>
    </div>

    <div v-show="expanded" class="load-body">
      <template v-if="loadView.summary.totalCount > 0">
        <div class="load-summary">
          <div class="load-metrics">
            <span class="load-metric">
              <b class="load-metric-value">{{ loadView.summary.totalCount }}</b>
              <span class="load-metric-label">最近24 小时执行总数</span>
            </span>
            <span class="load-metric">
              <b class="load-metric-value">{{ loadView.summary.peakLabel }}</b>
              <span class="load-metric-label">峰值时段 · {{ loadView.summary.peakCount }} 次</span>
            </span>
            <span class="load-metric">
              <b class="load-metric-value">{{ loadView.summary.failureRate }}%</b>
              <span class="load-metric-label">失败率</span>
            </span>
          </div>
          <div class="load-legend">
            <span v-for="item in loadView.legend" :key="item.key" class="load-legend-item">
              <i class="load-legend-dot" :style="{ background: item.color }"></i>
              <span>{{ item.label }}</span>
              <b>{{ item.count }}</b>
            </span>
          </div>
        </div>

        <div class="load-chart-scroll">
          <div class="load-chart">
            <div class="load-axis">
              <span v-for="tick in loadView.yTicks.slice().reverse()" :key="tick">{{ tick }}</span>
            </div>
            <div class="load-plot">
              <div class="load-grid">
                <span v-for="tick in loadView.yTicks.slice().reverse()" :key="tick"></span>
              </div>
              <div class="load-bars">
                <el-tooltip
                  v-for="(hour, hourIndex) in loadView.hours"
                  :key="`${hour.label}-${hourIndex}`"
                  placement="top"
                  effect="dark"
                  :show-after="80"
                >
                  <template #content>
                    <div class="load-tooltip">
                      <div class="load-tooltip-title">{{ hour.dateLabel }} {{ hour.rangeLabel }}</div>
                      <div class="load-tooltip-total">共 {{ hour.total }} 次</div>
                      <div v-for="segment in hour.segments" :key="segment.key" class="load-tooltip-row">
                        <i :style="{ background: segment.color }"></i>
                        <span>{{ segment.label }}</span>
                        <b>{{ segment.count }}</b>
                      </div>
                    </div>
                  </template>
                  <div class="load-col">
                    <div class="load-bar-area">
                      <div class="load-bar" :style="{ height: hour.heightPercent + '%' }">
                        <div
                          v-for="segment in hour.segments"
                          :key="segment.key"
                          class="load-bar-seg"
                          :style="{ height: segment.percent + '%', background: segment.color }"
                        ></div>
                      </div>
                    </div>
                    <span class="load-hour-label">{{ hour.label }}</span>
                  </div>
                </el-tooltip>
              </div>
            </div>
          </div>
        </div>
      </template>

      <div v-else-if="loading" class="load-empty">
        <font-awesome-icon icon="sync" spin class="load-empty-icon" />
        <span>正在加载负载数据...</span>
      </div>

      <div v-else class="load-empty">
        <font-awesome-icon icon="chart-line" class="load-empty-icon" />
        <span>近 24 小时暂无任务执行记录</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, inject, onMounted, ref } from 'vue';

import JobInstanceService from './job-instance.service';
import { buildExecutionLoadView, type ExecutionLoadDimension } from './execution-load';
import { type IJobExecutionLoad } from '@/shared/model/job-execution-load.model';

const jobInstanceService = inject('jobInstanceService', () => new JobInstanceService());

const executionLoad = ref<IJobExecutionLoad | null>(null);
const loadDimension = ref<ExecutionLoadDimension>('status');
const expanded = ref(true);
const loading = ref(false);

const loadView = computed(() => buildExecutionLoadView(executionLoad.value, loadDimension.value));

/** 用浏览器时区对齐小时桶；部分嵌入环境可能无法获取，此时由后端使用服务器时区。 */
const resolveBrowserTimeZone = (): string | undefined => {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || undefined;
  } catch {
    return undefined;
  }
};

const loadData = async () => {
  if (loading.value) return;
  loading.value = true;
  try {
    executionLoad.value = await jobInstanceService().getExecutionLoad(24, resolveBrowserTimeZone());
  } catch (e) {
    console.error('Failed to load execution load data', e);
  } finally {
    loading.value = false;
  }
};

onMounted(loadData);

defineExpose({ reload: loadData });
</script>

<style scoped>
.execution-load-panel {
  flex: none;
  margin-bottom: 6px;
  padding: 8px 14px;
  background: #fff;
  border: 1px solid var(--el-border-color);
  border-radius: 3px;
}

.load-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  flex-wrap: wrap;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.load-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.load-title-icon {
  margin-right: 2px;
  font-size: 13px;
  color: var(--el-color-primary);
}

.load-subtitle {
  font-size: 10px;
  font-weight: 400;
  color: #a9aeb8;
}

.load-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.load-loading {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.load-switch {
  display: inline-flex;
  border: 1px solid var(--el-border-color);
  border-radius: 3px;
  overflow: hidden;
}

.load-switch-btn {
  padding: 2px 8px;
  border: none;
  background: #fff;
  color: var(--el-text-color-regular);
  font-size: 11px;
  cursor: pointer;
  transition:
    background 0.2s ease,
    color 0.2s ease;
}

.load-switch-btn + .load-switch-btn {
  border-left: 1px solid var(--el-border-color);
}

.load-switch-btn.active {
  background: var(--el-color-primary);
  color: #fff;
}

.load-switch-btn:not(.active):hover {
  color: var(--el-color-primary);
}

.load-toggle {
  padding: 0;
  border: none;
  background: transparent;
  color: var(--el-color-primary);
  font-size: 11px;
  cursor: pointer;
}

.load-toggle:hover {
  text-decoration: underline;
}

.load-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin: 6px 0;
}

.load-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 3px 14px;
}

.load-metric {
  display: inline-flex;
  align-items: baseline;
  gap: 3px;
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.load-metric-value {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  line-height: 1.2;
}

.load-metric-label {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.load-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 3px 10px;
}

.load-legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--el-text-color-regular);
}

.load-legend-item b {
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.load-legend-dot {
  width: 8px;
  height: 8px;
  border-radius: 2px;
  flex-shrink: 0;
}

.load-chart-scroll {
  overflow-x: auto;
  padding-bottom: 2px;
}

.load-chart {
  display: flex;
  gap: 10px;
  height: 110px;
  min-width: 600px;
}

.load-axis {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  height: calc(100% - 16px);
  width: 28px;
  flex-shrink: 0;
  padding-right: 4px;
  text-align: right;
  font-size: 10px;
  color: var(--el-text-color-secondary);
}

.load-plot {
  position: relative;
  flex: 1;
  min-width: 0;
}

.load-grid {
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  bottom: 16px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  pointer-events: none;
}

.load-grid span {
  display: block;
  border-top: 1px dashed var(--el-border-color-lighter);
}

.load-bars {
  position: relative;
  display: flex;
  align-items: flex-end;
  gap: 6px;
  height: 100%;
}

.load-col {
  display: flex;
  flex-direction: column;
  flex: 1 1 0;
  min-width: 0;
  height: 100%;
  border-radius: 2px;
  transition: background 0.15s ease;
}

.load-col:hover {
  background: var(--el-fill-color-light);
}

.load-bar-area {
  display: flex;
  align-items: flex-end;
  justify-content: center;
  flex: 1;
  min-height: 0;
}

.load-bar {
  display: flex;
  flex-direction: column-reverse;
  width: 100%;
  max-width: 22px;
  overflow: hidden;
  border-radius: 2px 2px 0 0;
  transition: height 0.35s ease;
}

.load-bar-seg {
  width: 100%;
  transition: height 0.35s ease;
}

.load-hour-label {
  height: 16px;
  line-height: 16px;
  text-align: center;
  font-size: 10px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

.load-tooltip {
  min-width: 132px;
  font-size: 12px;
}

.load-tooltip-title {
  font-weight: 600;
  margin-bottom: 4px;
}

.load-tooltip-total {
  color: var(--el-text-color-placeholder);
  margin-bottom: 6px;
}

.load-tooltip-row {
  display: flex;
  align-items: center;
  gap: 6px;
  line-height: 1.7;
}

.load-tooltip-row i {
  width: 8px;
  height: 8px;
  border-radius: 2px;
  flex-shrink: 0;
}

.load-tooltip-row span {
  flex: 1;
}

.load-tooltip-row b {
  font-weight: 600;
}

.load-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 12px 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.load-empty-icon {
  font-size: 16px;
  color: var(--el-text-color-placeholder);
}

@media (max-width: 768px) {
  .execution-load-panel {
    padding: 8px 10px;
  }

  .load-subtitle {
    display: none;
  }
}
</style>
