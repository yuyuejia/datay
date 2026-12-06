<template>
  <li v-if="authenticated" class="nav-item notification-nav">
    <el-popover
      v-model:visible="popoverVisible"
      placement="bottom-end"
      :width="360"
      trigger="click"
      popper-class="notification-popover"
      @show="loadNotifications"
    >
      <template #reference>
        <a
          href="javascript:void(0)"
          class="nav-link notification-link"
          title="站内信"
          :aria-label="unread > 0 ? `站内信，${unread} 条未读` : '站内信'"
        >
          <el-badge :value="unread" :max="99" :hidden="unread === 0">
            <font-awesome-icon icon="bell" />
          </el-badge>
        </a>
      </template>

      <div class="notification-panel" v-loading="loading">
        <div class="notification-header">
          <span class="notification-title">站内信</span>
          <el-button v-if="unread > 0" link type="primary" size="small" @click="markAllRead">全部已读</el-button>
        </div>
        <div v-if="notifications.length === 0" class="notification-empty">暂无站内信</div>
        <div v-else class="notification-list">
          <div
            v-for="item in notifications"
            :key="item.id"
            class="notification-item"
            :class="{ unread: !item.readFlag }"
            @click="markRead(item)"
          >
            <div class="notification-item-title">
              <span class="unread-dot" v-if="!item.readFlag"></span>
              {{ item.title }}
            </div>
            <div class="notification-item-content">{{ item.content }}</div>
            <div class="notification-item-time">{{ formatTime(item.createTime) }}</div>
          </div>
        </div>
        <div class="notification-footer">
          <el-button link type="primary" size="small" @click="goToAlertCenter">查看告警中心</el-button>
        </div>
      </div>
    </el-popover>
  </li>
</template>

<script lang="ts" src="./notification-bell.component.ts"></script>

<style scoped>
.notification-nav {
  display: flex;
  align-items: center;
  height: 100%;
}

.notification-link {
  display: inline-flex;
  align-self: center;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  padding: 0 !important;
  border-radius: 4px;
  color: rgba(224, 235, 255, 0.72);
  font-size: 16px;
  transition:
    color 0.18s ease,
    background 0.18s ease;
}

.notification-link:hover,
.notification-link:focus {
  color: #fff;
  background: rgba(255, 255, 255, 0.08);
  outline: none;
}

.notification-link :deep(.el-badge) {
  display: inline-flex;
  line-height: 1;
}

.notification-link :deep(.el-badge__content) {
  font-size: 10px;
  height: 16px;
  line-height: 16px;
  padding: 0 4px;
}

.notification-link :deep(.el-badge__content.is-fixed) {
  top: 2px;
  right: 6px;
}

.notification-panel {
  max-height: 460px;
  display: flex;
  flex-direction: column;
}

.notification-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.notification-title {
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.notification-list {
  overflow-y: auto;
  max-height: 350px;
}

.notification-item {
  padding: 10px 4px;
  border-bottom: 1px solid var(--el-fill-color);
  cursor: pointer;
}

.notification-item:hover {
  background: var(--el-fill-color-light);
}

.notification-item-title {
  font-size: 13px;
  color: var(--el-text-color-primary);
  line-height: 1.5;
  word-break: break-word;
}

.notification-item-content {
  margin-top: 3px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.notification-item-time {
  margin-top: 4px;
  color: var(--el-text-color-placeholder);
  font-size: 11px;
}

.unread-dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 5px;
  border-radius: 50%;
  background: var(--el-color-danger);
  vertical-align: middle;
}

.notification-empty {
  padding: 28px 0;
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.notification-footer {
  padding-top: 8px;
  text-align: center;
  border-top: 1px solid var(--el-border-color-lighter);
}
</style>
