<template>
  <router-view v-slot="{ Component }">
    <!-- 列表页默认每次进入重新挂载；标记 keepAlive 的页面（如资产目录）继续使用 keep-alive 缓存。 -->
    <keep-alive :include="cachedViews" :max="50">
      <component v-if="!isListPage" :is="Component" :key="innerKey" />
    </keep-alive>
    <component v-if="isListPage" :is="Component" :key="innerKey" />
  </router-view>
</template>

<script lang="ts" src="./entities.component.ts"></script>
