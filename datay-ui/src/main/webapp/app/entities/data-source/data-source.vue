<template>
  <div>
    <h2 id="page-heading" data-cy="DataSourceHeading" class="d-flex align-items-center justify-content-between flex-wrap-nowrap">
      <span id="data-source-heading">数据源列表</span>
      <div class="d-flex align-items-center">
        <el-input class="mr-2" style="width: 280px" v-model="search" placeholder="按名称 / IP / 端口 / 地址搜索" clearable />
        <el-button
          v-if="canManageDefaultWarehouse"
          type="warning"
          @click="openDefaultDialog"
          id="jh-set-default-warehouse"
          data-cy="setDefaultWarehouseButton"
          class="mr-2"
        >
          <font-awesome-icon icon="database"></font-awesome-icon>
          <span>设置默认数仓</span>
        </el-button>
        <el-button
          type="primary"
          @click="openCreateModal"
          id="jh-create-entity"
          data-cy="entityCreateButton"
          class="jh-create-entity create-data-source"
        >
          <font-awesome-icon icon="plus"></font-awesome-icon>
          <span>创建数据源</span>
        </el-button>
      </div>
    </h2>
    <div v-if="!isFetching && dataSources && dataSources.length === 0" class="d-flex align-items-center justify-content-center py-5">
      <el-empty :description="search ? '没有找到匹配的数据源' : '暂无数据源'" :image-size="72" />
    </div>
    <div v-if="dataSources && dataSources.length > 0" class="list-page-scroll">
      <el-table :data="dataSources" style="width: 100%" @sort-change="handleSortChange">
        <el-table-column prop="name" label="名称" sortable="custom" min-width="150"></el-table-column>
        <el-table-column prop="description" label="描述" sortable="custom" min-width="240" show-overflow-tooltip></el-table-column>
        <el-table-column prop="type" label="类型" sortable="custom" min-width="130">
          <template #default="scope">
            <span class="type-cell">
              <img v-if="getTypeImage(scope.row.type)" :src="getTypeImage(scope.row.type)" class="type-icon" :alt="scope.row.type" />
              <font-awesome-icon v-else icon="database" class="type-fa-icon" />
              <span>{{ typeLabel(scope.row.type) }}</span>
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="url" label="地址" sortable="custom" min-width="320" show-overflow-tooltip></el-table-column>
        <el-table-column prop="schemaName" label="数据库名" sortable="custom" min-width="130"></el-table-column>
        <el-table-column prop="createTime" label="创建时间" sortable="custom" width="150">
          <template #default="scope">
            {{ formatDateShort(scope.row.createTime) || '' }}
          </template>
        </el-table-column>
        <el-table-column label="操作" fixed="right" width="230">
          <template #default="scope">
            <div class="btn-group">
              <el-button type="primary" size="small" @click="openEditModal(scope.row)" class="edit" data-cy="entityEditButton">
                <span class="d-none d-md-inline">编辑</span>
              </el-button>
              <router-link :to="{ name: 'DataSourceQuery', params: { dataSourceId: scope.row.id } }" custom v-slot="{ navigate }">
                <el-button type="success" size="small" @click="navigate" class="query" data-cy="entityQueryButton">
                  <span class="d-none d-md-inline">数据查询</span>
                </el-button>
              </router-link>
              <el-dropdown trigger="click" @command="command => handleRowCommand(command, scope.row)">
                <el-button type="info" plain size="small" data-cy="entityMoreButton">
                  <span class="d-none d-md-inline">更多</span>
                  <font-awesome-icon icon="ellipsis-vertical"></font-awesome-icon>
                </el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item command="metadata" data-cy="entityMetadataCollectButton">元数据采集</el-dropdown-item>
                    <el-dropdown-item command="delete" divided data-cy="entityDeleteButton">删除</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </div>
    <app-modal ref="removeEntity" id="removeEntity">
      <template #modal-title>
        <span id="datafusionApp.dataSource.delete.question" data-cy="dataSourceDeleteDialogHeading">确认删除</span>
      </template>
      <div class="modal-body">
        <p id="jhi-delete-dataSource-heading">确定要删除数据源 {{ removeId }} 吗？</p>
        <div v-if="referencesLoading" class="text-muted">正在检查引用关系...</div>
        <el-alert v-else-if="references.length > 0" type="warning" :closable="false" show-icon>
          <template #title> 该数据源正在被 {{ references.length }} 个对象引用，删除后相关任务、模型或数据服务将无法正常运行。 </template>
          <ul class="data-source-reference-list">
            <li v-for="item in references" :key="`${item.type}-${item.id}`">
              <el-tag size="small" type="warning">{{ item.typeLabel }}</el-tag>
              <span>{{ item.name || item.id }}</span>
              <span v-if="item.cascadeDelete" class="text-muted">（删除数据源时一并删除）</span>
            </li>
          </ul>
        </el-alert>
        <el-checkbox v-if="references.length > 0" v-model="forceDelete" class="data-source-force-delete">
          我已了解风险，仍要强制删除
        </el-checkbox>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="closeDialog()">取消</el-button>
          <el-button
            type="primary"
            id="jhi-confirm-delete-dataSource"
            data-cy="entityConfirmDeleteButton"
            :disabled="referencesLoading || (references.length > 0 && !forceDelete)"
            @click="removeDataSource()"
          >
            {{ references.length > 0 ? '强制删除' : '删除' }}
          </el-button>
        </div>
      </template>
    </app-modal>

    <app-modal ref="defaultWarehouseModal" id="defaultWarehouseModal">
      <template #modal-title>
        <span id="datafusionApp.dataSource.defaultWarehouse.title">设置默认数仓</span>
      </template>
      <div class="modal-body">
        <p>选择该租户的默认数仓，数据模型物化时将默认使用该数据源。</p>
        <el-select v-model="selectedDefaultId" placeholder="请选择数据源" filterable clearable style="width: 420px">
          <el-option
            v-for="ds in defaultWarehouseOptions"
            :key="ds.id"
            :label="`${ds.name} (${typeLabel(ds.type)})`"
            :value="ds.id"
          ></el-option>
        </el-select>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="closeDefaultDialog()">取消</el-button>
          <el-button
            type="primary"
            id="jhi-confirm-default-warehouse"
            data-cy="confirmDefaultWarehouseButton"
            @click="saveDefaultWarehouse()"
          >
            保存
          </el-button>
        </div>
      </template>
    </app-modal>

    <data-source-modal
      v-model:show="modalShow"
      :mode="modalMode"
      :data-source-id="modalDataSourceId"
      @saved="onModalSaved"
    ></data-source-modal>

    <metadata-collect-modal
      v-model:show="metadataModalShow"
      :data-source="metadataDataSource"
      @saved="onMetadataSaved"
    ></metadata-collect-modal>

    <div v-show="dataSources && dataSources.length > 0">
      <div class="list-pagination">
        <jhi-item-count :page="page" :total="queryCount" :items-per-page="itemsPerPage"></jhi-item-count>
        <el-pagination
          background
          layout="sizes, prev, pager, next, jumper"
          :total="totalItems"
          :page-sizes="[10, 20, 50, 100]"
          :pager-count="7"
          v-model:current-page="page"
          v-model:page-size="itemsPerPage"
        />
      </div>
    </div>
  </div>
</template>

<script lang="ts" src="./data-source.component.ts"></script>

<style scoped>
.type-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.type-cell > span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.type-icon {
  width: 18px;
  height: 18px;
  object-fit: contain;
  flex-shrink: 0;
}

.type-fa-icon {
  color: var(--el-color-primary);
  font-size: 14px;
  flex-shrink: 0;
}

.data-source-reference-list {
  margin: 8px 0 0;
  padding-left: 18px;
  max-height: 240px;
  overflow-y: auto;
}

.data-source-reference-list li {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.data-source-force-delete {
  margin-top: 12px;
}
</style>
