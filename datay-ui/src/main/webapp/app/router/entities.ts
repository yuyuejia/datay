import { Authority } from "@/shared/security/authority";
const Entities = () => import("@/entities/entities.vue");

const DataSource = () => import("@/entities/data-source/data-source.vue");
const DataSourceUpdate = () =>
  import("@/entities/data-source/data-source-update.vue");
const DataSourceDetails = () =>
  import("@/entities/data-source/data-source-details.vue");
const DataSourceQuery = () => import("@/entities/data-source/data-query.vue");

const FileManagement = () => import("@/entities/file-management/file-management.vue");

const DataMap = () => import("@/entities/data-map/data-map.vue");
const AssetCatalog = () => import("@/entities/asset-catalog/asset-catalog.vue");
const AssetTag = () => import("@/entities/asset-tag/asset-tag.vue");

const DataQualityRuleList = () =>
  import("@/entities/data-quality-rule/data-quality-rule.vue");
const DataQualityRuleEdit = () =>
  import("@/entities/data-quality-rule/data-quality-rule-update.vue");
const DataQualityTaskList = () =>
  import("@/entities/data-quality-task/data-quality-task.vue");
const DataQualityTaskEdit = () =>
  import("@/entities/data-quality-task/data-quality-task-update.vue");
const DataQualityReportList = () =>
  import("@/entities/data-quality-report/data-quality-report.vue");
const DataQualityReportEdit = () =>
  import("@/entities/data-quality-report/data-quality-report-update.vue");
const DataQualityReportView = () =>
  import("@/entities/data-quality-report/data-quality-report-view.vue");
const DataQualityWorkOrderList = () =>
  import("@/entities/data-quality-work-order/data-quality-work-order.vue");

const JobInstance = () => import("@/entities/job-instance/job-instance.vue");
const JobInstanceUpdate = () =>
  import("@/entities/job-instance/job-instance-update.vue");
const JobInstanceDetails = () =>
  import("@/entities/job-instance/job-instance-details.vue");

const Job = () => import("@/entities/job/job.vue");
const JobUpdate = () => import("@/entities/job/job-update.vue");
const JobDetails = () => import("@/entities/job/job-details.vue");

const DagJob = () => import("@/entities/dag-job/dag-job.vue");
const DagJobDesign = () => import("@/entities/dag-job/dag-job-design.vue");

const JobDepend = () => import("@/entities/job-depend/job-depend.vue");
const JobDependUpdate = () =>
  import("@/entities/job-depend/job-depend-update.vue");
const JobDependDetails = () =>
  import("@/entities/job-depend/job-depend-details.vue");

const DataSync = () => import("@/entities/data-sync/data-sync.vue");
const DataSyncUpdate = () =>
  import("@/entities/data-sync/data-sync-update.vue");
const DataSyncDetails = () =>
  import("@/entities/data-sync/data-sync-details.vue");

const DataSyncTableConfig = () =>
  import("@/entities/data-sync-table-config/data-sync-table-config.vue");
const DataSyncTableConfigUpdate = () =>
  import("@/entities/data-sync-table-config/data-sync-table-config-update.vue");
const DataSyncTableConfigDetails = () =>
  import(
    "@/entities/data-sync-table-config/data-sync-table-config-details.vue"
  );

const ETLTask = () => import("@/entities/etl-task/etl-task.vue");
const ETLTaskUpdate = () => import("@/entities/etl-task/etl-task-update.vue");
const ETLTaskDetails = () => import("@/entities/etl-task/etl-task-details.vue");
const ETLTaskDesign = () => import("@/entities/etl-task/etl-task-design.vue");

const DataCompareList = () => import("@/entities/data-compare/data-compare.vue");
const DataCompareEdit = () =>
  import("@/entities/data-compare/data-compare-update.vue");
const DataCompareResult = () =>
  import("@/entities/data-compare/data-compare-result.vue");

const ETLComponent = () => import("@/entities/etl-component/etl-component.vue");
const ETLComponentUpdate = () =>
  import("@/entities/etl-component/etl-component-update.vue");
const ETLComponentDetails = () =>
  import("@/entities/etl-component/etl-component-details.vue");

const ETLNode = () => import("@/entities/etl-node/etl-node.vue");
const ETLNodeUpdate = () => import("@/entities/etl-node/etl-node-update.vue");
const ETLNodeDetails = () => import("@/entities/etl-node/etl-node-details.vue");

const ETLEdge = () => import("@/entities/etl-edge/etl-edge.vue");
const ETLEdgeUpdate = () => import("@/entities/etl-edge/etl-edge-update.vue");
const ETLEdgeDetails = () => import("@/entities/etl-edge/etl-edge-details.vue");

const DpTable = () => import("@/entities/dp-table/dp-table.vue");
const DpTableUpdate = () => import("@/entities/dp-table/dp-table-update.vue");
const DpTableDetails = () => import("@/entities/dp-table/dp-table-details.vue");

const ServiceConfig = () =>
  import("@/entities/service-config/service-config-settings.vue");
const ServiceConfigAdvanced = () =>
  import("@/entities/service-config/service-config.vue");
const ServiceConfigUpdate = () =>
  import("@/entities/service-config/service-config-update.vue");
const ServiceConfigDetails = () =>
  import("@/entities/service-config/service-config-details.vue");

const DataModelList = () => import("@/entities/data-model/data-model.vue");
const DataModelUpdate = () =>
  import("@/entities/data-model/data-model-update.vue");

const MetricList = () => import("@/entities/metric/metric.vue");
const MetricUpdate = () => import("@/entities/metric/metric-update.vue");
const MetricAi = () => import("@/entities/metric-ai/metric-ai.vue");

const DataApiList = () => import("@/entities/data-api/data-api.vue");
const DataApiUpdate = () => import("@/entities/data-api/data-api-update.vue");
const DataApiStats = () => import("@/entities/data-api/data-api-stats.vue");

const SqlJob = () => import("@/entities/sql-job/sql-job.vue");
const SqlJobUpdate = () => import("@/entities/sql-job/sql-job-update.vue");

const ShellJob = () => import("@/entities/shell-job/shell-job.vue");
const ShellJobUpdate = () =>
  import("@/entities/shell-job/shell-job-update.vue");

const AnalysisDashboardList = () =>
  import("@/entities/analysis-dashboard/analysis-dashboard.vue");
const AnalysisDashboardDesign = () =>
  import("@/entities/analysis-dashboard/analysis-dashboard-design.vue");
const AnalysisDashboardDesigner = () =>
  import("@/entities/analysis-dashboard/analysis-dashboard-designer.vue");

const AnalysisDatasetList = () =>
  import("@/entities/analysis-dataset/analysis-dataset.vue");
const AnalysisDatasetEdit = () =>
  import("@/entities/analysis-dataset/analysis-dataset-edit.vue");

const AppPackageList = () => import("@/entities/app-package/app-package.vue");
const AppPackageExportPage = () =>
  import("@/entities/app-package/app-package-export.vue");
const AppPackageDetails = () =>
  import("@/entities/app-package/app-package-details.vue");

const AlertCenter = () => import("@/entities/alert-center/alert-center.vue");
const ClusterManagement = () => import("@/entities/cluster/cluster.vue");

// jhipster-needle-add-entity-to-router-import - JHipster will import entities to the router here

export default {
  path: "/",
  name: "Entities",
  component: Entities,
  children: [
    {
      path: "data-source",
      name: "DataSource",
      component: DataSource,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-source/new",
      name: "DataSourceCreate",
      component: DataSourceUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-source/:dataSourceId/edit",
      name: "DataSourceEdit",
      component: DataSourceUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-source/:dataSourceId/view",
      name: "DataSourceView",
      component: DataSourceDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-source/:dataSourceId/query",
      name: "DataSourceQuery",
      component: DataSourceQuery,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "file-management",
      name: "FileManagement",
      component: FileManagement,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-map",
      name: "DataMap",
      component: DataMap,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "asset-catalog",
      name: "AssetCatalog",
      component: AssetCatalog,
      // 保留列表页的铺满布局，同时启用 keep-alive，切换菜单后回到资产目录不重新加载。
      meta: { listPage: true, keepAlive: true, authorities: [Authority.USER] },
    },
    {
      path: "asset-tags",
      name: "AssetTag",
      component: AssetTag,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-quality",
      redirect: "/data-quality/rule",
    },
    {
      path: "data-quality/rule",
      name: "DataQualityRule",
      component: DataQualityRuleList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-quality/rule/new",
      name: "DataQualityRuleCreate",
      component: DataQualityRuleEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-quality/rule/:id/edit",
      name: "DataQualityRuleEdit",
      component: DataQualityRuleEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-quality/task",
      name: "DataQualityTask",
      component: DataQualityTaskList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-quality/task/new",
      name: "DataQualityTaskCreate",
      component: DataQualityTaskEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-quality/task/:id/edit",
      name: "DataQualityTaskEdit",
      component: DataQualityTaskEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-quality/report",
      name: "DataQualityReport",
      component: DataQualityReportList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-quality/report/new",
      name: "DataQualityReportCreate",
      component: DataQualityReportEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-quality/report/:id/edit",
      name: "DataQualityReportEdit",
      component: DataQualityReportEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-quality/report/:id/view",
      name: "DataQualityReportView",
      component: DataQualityReportView,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-quality/work-order",
      name: "DataQualityWorkOrder",
      component: DataQualityWorkOrderList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "job-instance",
      name: "JobInstance",
      component: JobInstance,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "job-instance/new",
      name: "JobInstanceCreate",
      component: JobInstanceUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "job-instance/:jobInstanceId/edit",
      name: "JobInstanceEdit",
      component: JobInstanceUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "job-instance/:jobInstanceId/view",
      name: "JobInstanceView",
      component: JobInstanceDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "job",
      name: "Job",
      component: Job,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "job/new",
      name: "JobCreate",
      component: JobUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "job/:jobId/edit",
      name: "JobEdit",
      component: JobUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "job/:jobId/view",
      name: "JobView",
      component: JobDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "dag-job",
      name: "DagJob",
      component: DagJob,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "dag-job/design-new",
      name: "DagJobDesignNew",
      component: DagJobDesign,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "dag-job/:jobId/design",
      name: "DagJobDesign",
      component: DagJobDesign,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "job-depend",
      name: "JobDepend",
      component: JobDepend,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "job-depend/new",
      name: "JobDependCreate",
      component: JobDependUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "job-depend/:jobDependId/edit",
      name: "JobDependEdit",
      component: JobDependUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "job-depend/:jobDependId/view",
      name: "JobDependView",
      component: JobDependDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-sync",
      name: "DataSync",
      component: DataSync,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-sync/new",
      name: "DataSyncCreate",
      component: DataSyncUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-sync/:dataSyncId/edit",
      name: "DataSyncEdit",
      component: DataSyncUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-sync/:dataSyncId/view",
      name: "DataSyncView",
      component: DataSyncDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-sync-table-config",
      name: "DataSyncTableConfig",
      component: DataSyncTableConfig,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-sync-table-config/new",
      name: "DataSyncTableConfigCreate",
      component: DataSyncTableConfigUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-sync-table-config/:dataSyncTableConfigId/edit",
      name: "DataSyncTableConfigEdit",
      component: DataSyncTableConfigUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-sync-table-config/:dataSyncTableConfigId/view",
      name: "DataSyncTableConfigView",
      component: DataSyncTableConfigDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-task",
      name: "ETLTask",
      component: ETLTask,
      meta: { listPage: true, taskKind: "BATCH", authorities: [Authority.USER] },
    },
    {
      path: "etl-task-realtime",
      name: "ETLTaskRealtime",
      component: ETLTask,
      meta: { listPage: true, taskKind: "STREAM", authorities: [Authority.USER] },
    },
    {
      path: "etl-task/new",
      name: "ETLTaskCreate",
      component: ETLTaskDesign,
      meta: { taskKind: "BATCH", authorities: [Authority.USER] },
    },
    {
      path: "etl-task/design-new",
      name: "ETLTaskDesignNew",
      component: ETLTaskDesign,
      meta: { taskKind: "BATCH", authorities: [Authority.USER] },
    },
    {
      path: "etl-task-realtime/design-new",
      name: "ETLTaskRealtimeDesignNew",
      component: ETLTaskDesign,
      meta: { taskKind: "STREAM", authorities: [Authority.USER] },
    },
    {
      path: "etl-task/:eTLTaskId/edit",
      name: "ETLTaskEdit",
      component: ETLTaskUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-task/:eTLTaskId/view",
      name: "ETLTaskView",
      component: ETLTaskDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-task/:eTLTaskId/design",
      name: "ETLTaskDesign",
      component: ETLTaskDesign,
      meta: { taskKind: "BATCH", authorities: [Authority.USER] },
    },
    {
      path: "etl-task-realtime/:eTLTaskId/design",
      name: "ETLTaskRealtimeDesign",
      component: ETLTaskDesign,
      meta: { taskKind: "STREAM", authorities: [Authority.USER] },
    },
    {
      path: "data-compare",
      name: "DataCompare",
      component: DataCompareList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-compare/new",
      name: "DataCompareCreate",
      component: DataCompareEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-compare/:id/edit",
      name: "DataCompareEdit",
      component: DataCompareEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-compare/:id/result",
      name: "DataCompareResult",
      component: DataCompareResult,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-component",
      name: "ETLComponent",
      component: ETLComponent,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "etl-component/new",
      name: "ETLComponentCreate",
      component: ETLComponentUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-component/:eTLComponentId/edit",
      name: "ETLComponentEdit",
      component: ETLComponentUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-component/:eTLComponentId/view",
      name: "ETLComponentView",
      component: ETLComponentDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-node",
      name: "ETLNode",
      component: ETLNode,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "etl-node/new",
      name: "ETLNodeCreate",
      component: ETLNodeUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-node/:eTLNodeId/edit",
      name: "ETLNodeEdit",
      component: ETLNodeUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-node/:eTLNodeId/view",
      name: "ETLNodeView",
      component: ETLNodeDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-edge",
      name: "ETLEdge",
      component: ETLEdge,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "etl-edge/new",
      name: "ETLEdgeCreate",
      component: ETLEdgeUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-edge/:eTLEdgeId/edit",
      name: "ETLEdgeEdit",
      component: ETLEdgeUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "etl-edge/:eTLEdgeId/view",
      name: "ETLEdgeView",
      component: ETLEdgeDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "dp-table",
      name: "DpTable",
      component: DpTable,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "dp-table/new",
      name: "DpTableCreate",
      component: DpTableUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "dp-table/:dpTableId/edit",
      name: "DpTableEdit",
      component: DpTableUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "dp-table/:dpTableId/view",
      name: "DpTableView",
      component: DpTableDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "service-config",
      name: "ServiceConfig",
      component: ServiceConfig,
      meta: { authorities: [Authority.ADMIN, Authority.TENANT_ADMIN] },
    },
    {
      path: "service-config/advanced",
      name: "ServiceConfigAdvanced",
      component: ServiceConfigAdvanced,
      meta: { authorities: [Authority.ADMIN, Authority.TENANT_ADMIN] },
    },
    {
      path: "service-config/new",
      name: "ServiceConfigCreate",
      component: ServiceConfigUpdate,
      meta: { authorities: [Authority.ADMIN, Authority.TENANT_ADMIN] },
    },
    {
      path: "service-config/:serviceConfigId/edit",
      name: "ServiceConfigEdit",
      component: ServiceConfigUpdate,
      meta: { authorities: [Authority.ADMIN, Authority.TENANT_ADMIN] },
    },
    {
      path: "service-config/:serviceConfigId/view",
      name: "ServiceConfigView",
      component: ServiceConfigDetails,
      meta: { authorities: [Authority.ADMIN, Authority.TENANT_ADMIN] },
    },
    {
      path: "data-model",
      name: "DataModel",
      component: DataModelList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-model/new",
      name: "DataModelCreate",
      component: DataModelUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-model/:dataModelId/edit",
      name: "DataModelEdit",
      component: DataModelUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "metric",
      name: "Metric",
      component: MetricList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "metric/new",
      name: "MetricCreate",
      component: MetricUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "metric/:metricId/edit",
      name: "MetricEdit",
      component: MetricUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "metric-ai",
      name: "MetricAi",
      component: MetricAi,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-api",
      name: "DataApi",
      component: DataApiList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "data-api/new",
      name: "DataApiCreate",
      component: DataApiUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-api/:dataApiId/edit",
      name: "DataApiEdit",
      component: DataApiUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "data-api/:dataApiId/stats",
      name: "DataApiStats",
      component: DataApiStats,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "sql-job",
      name: "SqlJob",
      component: SqlJob,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "sql-job/new",
      name: "SqlJobCreate",
      component: SqlJobUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "sql-job/:jobId/edit",
      name: "SqlJobEdit",
      component: SqlJobUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "shell-job",
      name: "ShellJob",
      component: ShellJob,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "shell-job/new",
      name: "ShellJobCreate",
      component: ShellJobUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "shell-job/:jobId/edit",
      name: "ShellJobEdit",
      component: ShellJobUpdate,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "analysis-dashboard",
      name: "AnalysisDashboard",
      component: AnalysisDashboardList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "analysis-dashboard/design",
      name: "AnalysisDashboardDesign",
      component: AnalysisDashboardDesign,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "analysis-dashboard/designer",
      name: "AnalysisDashboardDesigner",
      component: AnalysisDashboardDesigner,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "analysis-dataset",
      name: "AnalysisDataset",
      component: AnalysisDatasetList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "analysis-dataset/edit",
      name: "AnalysisDatasetEdit",
      component: AnalysisDatasetEdit,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "app-package",
      name: "AppPackage",
      component: AppPackageList,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "app-package/export",
      name: "AppPackageExport",
      component: AppPackageExportPage,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "app-package/:packageId/view",
      name: "AppPackageView",
      component: AppPackageDetails,
      meta: { authorities: [Authority.USER] },
    },
    {
      path: "alert-center",
      name: "AlertCenter",
      component: AlertCenter,
      meta: { listPage: true, authorities: [Authority.USER] },
    },
    {
      path: "cluster",
      name: "ClusterManagement",
      component: ClusterManagement,
      meta: { listPage: true, authorities: [Authority.ADMIN] },
    },
    // jhipster-needle-add-entity-to-router - JHipster will add entities to the router here
  ],
};
