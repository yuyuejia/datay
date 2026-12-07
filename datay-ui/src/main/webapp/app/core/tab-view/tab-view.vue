<template>
  <div class="tab-view">
    <div class="tab-scroll">
      <div
        v-for="tab in tabs"
        :key="tab.name"
        class="tab-item"
        :class="{ 'tab-item--active': tab.name === activeName }"
        @click="handleTabClick(tab.name)"
      >
        <span class="tab-item-title">{{ tab.title }}</span>
        <span v-if="tab.closable" class="tab-item-close" @click.stop="handleTabRemove(tab.name)">
          <font-awesome-icon icon="times" />
        </span>
      </div>
    </div>
    <el-dropdown class="tab-actions" trigger="click" @command="handleCommand">
      <span class="tab-actions-trigger">
        <font-awesome-icon icon="ellipsis-vertical" />
      </span>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item command="others">关闭其他</el-dropdown-item>
          <el-dropdown-item command="all">关闭全部</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
  </div>
</template>

<script lang="ts" src="./tab-view.component.ts"></script>

<style scoped>
.tab-view {
  position: relative;
  display: flex;
  align-items: stretch;
  height: 32px;
  padding: 0 16px;
  background: #fff;
  user-select: none;
}

.tab-view::after {
  content: '';
  position: absolute;
  right: 0;
  bottom: 0;
  left: 0;
  height: 1px;
  background: #e8ecf2;
}

.tab-scroll {
  position: relative;
  z-index: 1;
  display: flex;
  flex: 1;
  align-items: stretch;
  gap: 0;
  height: 100%;
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-width: none;
}

.tab-scroll::-webkit-scrollbar {
  display: none;
}

.tab-item {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 100%;
  padding: 0 14px;
  margin: 0 2px;
  border: none;
  border-radius: 0;
  background: transparent;
  color: #57657a;
  font-size: 13px;
  font-weight: 500;
  line-height: 1;
  white-space: nowrap;
  cursor: pointer;
  transition:
    color 0.18s ease,
    background 0.18s ease;
}

.tab-item:hover {
  background: #f3f6fb;
  color: #3b82f6;
}

.tab-item--active {
  background: transparent;
  color: #3b82f6;
}

.tab-item--active::after {
  content: '';
  position: absolute;
  right: 12px;
  bottom: 0;
  left: 12px;
  height: 2px;
  border-radius: 2px 2px 0 0;
  background: #3b82f6;
}

.tab-item--active .tab-item-title {
  font-weight: 600;
}

.tab-item-close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  color: #a3adbd;
  font-size: 10px;
  transition:
    color 0.18s ease,
    background 0.18s ease;
}

.tab-item-close :deep(.svg-inline--fa) {
  padding: 0;
}

.tab-item-close:hover {
  color: #fff;
  background: #ef4444;
}

.tab-actions {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  align-self: stretch;
  margin-left: 8px;
  padding-left: 10px;
  border-left: 1px solid var(--el-border-color-lighter);
}

.tab-actions-trigger {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 4px;
  color: #57657a;
  cursor: pointer;
  outline: none;
  transition:
    color 0.18s ease,
    background 0.18s ease;
}

.tab-actions-trigger:hover {
  color: #3b82f6;
  background: #eef4ff;
}
</style>
