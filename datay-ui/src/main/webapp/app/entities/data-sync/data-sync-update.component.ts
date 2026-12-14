import { type Ref, computed, defineComponent, inject, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useVuelidate } from '@vuelidate/core';
import { ElMessage } from 'element-plus';

import DataSourceSelector from '@/components/DataSourceSelector.vue';
import DataSourceTableSelector from '@/components/DataSourceTableSelector.vue';
import DbAdvancedOptions from '@/components/DbAdvancedOptions.vue';
import DataSourceService from '@/entities/data-source/data-source.service';
import { findDbType } from '@/entities/data-source/db-types';
import DataSyncService from './data-sync.service';
import { useDateFormat, useValidation } from '@/shared/composables';
import { useAlertService } from '@/shared/alert/alert.service';

import { DataSync, type IDataSync } from '@/shared/model/data-sync.model';

interface ColumnField {
  name?: string;
  type?: string;
}

interface FieldMapping {
  source: string;
  target: string;
}

interface TableRow {
  id?: string;
  table: string;
  srcTableName: string;
  desTableName: string;
  srcColPks?: string | null;
  desColPks?: string | null;
  columeConfig?: string | null;
  /** 读取分区字段；为空时后端回退单列主键。 */
  partitionColumn: string;
  fieldMapping: FieldMapping[];
  dbOptions: Record<string, string>;
  sourceFields: ColumnField[];
  targetFields: ColumnField[];
  fieldLoaded: boolean;
  fieldLoading: boolean;
  /** 用户手工输入的目标表名原始值（保留大小写），切换策略时用于重新计算显示值。 */
  targetTableNameBase: string;
  /** 用户是否手工改过目标表名；策略切换时未改过的行跟随源表名，改过的行保留自定义名称。 */
  targetTableNameEdited: boolean;
}

/** 按命名策略转换表名/字段名；SOURCE 保留原始大小写。 */
const applyNamingStrategy = (name: string, strategy?: string | null): string => {
  if (!name) {
    return name ?? '';
  }
  switch ((strategy || 'SOURCE').toUpperCase()) {
    case 'UPPER':
      return name.toUpperCase();
    case 'LOWER':
      return name.toLowerCase();
    default:
      return name;
  }
};

/** 并发数非法时回退默认值 1。 */
const normalizeParallelism = (value?: number | string | null): number => {
  const numeric = Number(value);
  return Number.isFinite(numeric) && numeric >= 1 ? Math.floor(numeric) : 1;
};

const parseColumeConfig = (
  raw?: string | null,
): { fieldMapping: FieldMapping[]; dbOptions: Record<string, string>; partitionColumn: string } => {
  if (!raw) {
    return { fieldMapping: [], dbOptions: {}, partitionColumn: '' };
  }
  try {
    const parsed = JSON.parse(raw);
    const fieldMapping: FieldMapping[] = Array.isArray(parsed?.fieldMapping)
      ? parsed.fieldMapping
          .filter((item: any) => item && (item.source || item.target))
          .map((item: any) => ({ source: item.source ?? '', target: item.target ?? '' }))
      : [];
    const dbOptions: Record<string, string> = parsed?.dbOptions && typeof parsed.dbOptions === 'object' ? { ...parsed.dbOptions } : {};
    const partitionColumn = typeof parsed?.partitionColumn === 'string' ? parsed.partitionColumn.trim() : '';
    return { fieldMapping, dbOptions, partitionColumn };
  } catch (error) {
    console.warn('解析表配置失败', error);
    return { fieldMapping: [], dbOptions: {}, partitionColumn: '' };
  }
};

export default defineComponent({
  name: 'DataSyncUpdate',
  components: {
    DataSourceSelector,
    DataSourceTableSelector,
    DbAdvancedOptions,
  },
  setup() {
    const dataSyncService = inject('dataSyncService', () => new DataSyncService());
    const alertService = inject('alertService', () => useAlertService(), true);

    const dataSync: Ref<IDataSync> = ref(new DataSync());
    const isSaving = ref(false);
    const currentLanguage = inject('currentLanguage', () => computed(() => navigator.language ?? 'zh-cn'), true);

    const dataSyncLoaded = ref(false);
    const sourceDataSourceId = ref<string | null>(null);
    const sourceSchema = ref<string | null>(null);
    const targetDataSourceId = ref<string | null>(null);
    const targetSchema = ref<string | null>(null);

    const targetType = ref<string | null>(null);
    const targetOptionDefs: Ref<any[]> = ref([]);
    const targetOptionDefaults: Ref<Record<string, string>> = ref({});
    const targetOptionLoading = ref(false);

    const dataSourceService = new DataSourceService();

    const route = useRoute();
    const router = useRouter();

    const previousState = () => router.go(-1);

    const selectedTables: Ref<TableRow[]> = ref([]);

    const targetTypeLabel = computed(() => {
      if (!targetType.value) {
        return '';
      }
      return findDbType(targetType.value)?.displayName ?? targetType.value.toUpperCase();
    });

    const fieldName = (field: ColumnField): string => field?.name ?? '';
    const fieldLabel = (field: ColumnField): string => (field.type ? `${field.name} (${field.type})` : (field.name ?? ''));

    const defaultDbOptions = () => ({ ...(targetOptionDefaults.value || {}) });

    const normalizeTableRow = (table: any): TableRow => {
      const srcTableName = table?.srcTableName ?? table?.table ?? '';
      const { fieldMapping, dbOptions, partitionColumn } = parseColumeConfig(table?.columeConfig);
      const namingStrategy = dataSync.value.namingStrategy || 'SOURCE';
      const configuredTarget = table?.desTableName || srcTableName;
      const derivedTarget = applyNamingStrategy(srcTableName, namingStrategy);
      // 保存值等于「策略应用到源表名」时视为自动生成，切换策略仍跟随源表；
      // 否则视为用户自定义名称，保留其原始大小写作为基准。
      const targetTableNameEdited = configuredTarget !== derivedTarget;
      const targetTableNameBase = targetTableNameEdited ? configuredTarget : srcTableName;
      const desTableName = applyNamingStrategy(targetTableNameBase, namingStrategy);
      return {
        ...table,
        table: srcTableName,
        srcTableName,
        desTableName,
        srcColPks: table?.srcColPks ?? null,
        desColPks: table?.desColPks ?? null,
        partitionColumn,
        fieldMapping,
        dbOptions: { ...defaultDbOptions(), ...dbOptions },
        sourceFields: [],
        targetFields: [],
        fieldLoaded: false,
        fieldLoading: false,
        targetTableNameBase,
        targetTableNameEdited,
      };
    };

    const loadTargetOptions = async () => {
      if (!targetDataSourceId.value) {
        targetOptionDefs.value = [];
        targetOptionDefaults.value = {};
        targetType.value = null;
        return;
      }
      targetOptionLoading.value = true;
      try {
        const res = await dataSyncService().getTargetOptions(targetDataSourceId.value);
        targetOptionDefs.value = Array.isArray(res?.options) ? res.options : [];
        targetOptionDefaults.value = res?.values && typeof res.values === 'object' ? { ...res.values } : {};
        targetType.value = res?.dbType || null;
        selectedTables.value.forEach(row => {
          row.dbOptions = { ...targetOptionDefaults.value, ...(row.dbOptions || {}) };
        });
      } catch (error) {
        console.error('获取目标端建表配置失败', error);
        targetOptionDefs.value = [];
        targetOptionDefaults.value = {};
      } finally {
        targetOptionLoading.value = false;
      }
    };

    const retrieveDataSync = async dataSyncId => {
      try {
        const res = await dataSyncService().find(dataSyncId);
        res.updateTime = new Date(res.updateTime);
        res.createTime = new Date(res.createTime);
        res.namingStrategy = res.namingStrategy || 'SOURCE';
        res.readParallelism = normalizeParallelism(res.readParallelism);
        res.writeParallelism = normalizeParallelism(res.writeParallelism);
        sourceDataSourceId.value = res.source;
        targetDataSourceId.value = res.target;
        dataSync.value = res;
        // 初始化已选中的表
        if (res.selectedTables?.length) {
          selectedTables.value = res.selectedTables.map(normalizeTableRow);
          sourceSchema.value = res.selectedTables[0].srcSchemaName;
          targetSchema.value = res.selectedTables[0].desSchemaName;
        }
        await loadTargetOptions();
        // 设置加载完成状态
        dataSyncLoaded.value = true;
      } catch (error) {
        alertService.showHttpError(error.response);
      }
    };

    if (route.params?.dataSyncId) {
      retrieveDataSync(route.params.dataSyncId);
    } else {
      dataSync.value.type = 'FULL_SYNC';
      dataSync.value.namingStrategy = 'SOURCE';
      dataSync.value.readParallelism = 1;
      dataSync.value.writeParallelism = 1;
      dataSyncLoaded.value = true;
    }

    const validations = useValidation();
    const validationRules = {
      jobName: {
        required: validations.required('请输入任务名称'),
      },
      jobCode: {},
      jobDesc: {},
      dir: {},
      type: {
        required: validations.required('请选择同步类型'),
      },
      readParallelism: {},
      writeParallelism: {},
      source: {},
      target: {},
      cron: {},
      jobContext: {},
      status: {},
      lastStatus: {},
      updateTime: {},
      createTime: {},
      project: {},
      tenantId: {},
      dr: {},
    };
    const v$ = useVuelidate(validationRules, dataSync as any);
    v$.value.$validate();

    const handleSourceSelected = (selection: { dataSourceId: string; schema: string }) => {
      const previousSourceId = sourceDataSourceId.value;
      const previousSchema = sourceSchema.value;
      dataSync.value.source = `${selection.dataSourceId}`;
      sourceDataSourceId.value = selection.dataSourceId;
      sourceSchema.value = selection.schema;
      const sourceChanged =
        String(previousSourceId ?? '') !== String(selection.dataSourceId ?? '') ||
        String(previousSchema ?? '') !== String(selection.schema ?? '');
      if (!sourceChanged) {
        return;
      }
      // 源端变化后字段缓存失效，展开时重新加载；原分区字段可能在新库中不存在，直接清空
      selectedTables.value.forEach(row => {
        row.sourceFields = [];
        row.fieldLoaded = false;
        row.partitionColumn = '';
      });
    };

    const handleTargetSelected = async (selection: { dataSourceId: string; schema: string }) => {
      const previousTargetId = targetDataSourceId.value;
      dataSync.value.target = `${selection.dataSourceId}`;
      targetDataSourceId.value = selection.dataSourceId;
      targetSchema.value = selection.schema;
      const dataSourceChanged = String(previousTargetId ?? '') !== String(selection.dataSourceId ?? '');
      selectedTables.value.forEach(row => {
        row.targetFields = [];
        row.fieldLoaded = false;
        if (dataSourceChanged) {
          // 切换目标数据库后旧的建表选项不再适用
          row.dbOptions = {};
        }
      });
      await loadTargetOptions();
    };

    const updateSelectedTables = (tables: any[]) => {
      const existing = new Map(selectedTables.value.map(row => [row.srcTableName, row] as const));
      selectedTables.value = (tables || [])
        .map(table => {
          const srcTableName = table?.srcTableName ?? table?.table;
          if (!srcTableName) {
            return null;
          }
          // 已选表保留字段映射与高级配置，避免再次选择时被覆盖
          return existing.get(srcTableName) ?? normalizeTableRow(table);
        })
        .filter((row): row is TableRow => Boolean(row));
    };

    /** 切换命名策略后同步刷新界面上的目标表名。 */
    const handleNamingStrategyChange = () => {
      const namingStrategy = dataSync.value.namingStrategy || 'SOURCE';
      selectedTables.value.forEach(row => {
        // 未手工改过的表跟随源表名；手工改过的表保留自定义名称，仅按新策略转换大小写
        const baseName = row.targetTableNameEdited && row.targetTableNameBase ? row.targetTableNameBase.trim() : row.srcTableName;
        row.desTableName = applyNamingStrategy(baseName, namingStrategy);
      });
    };

    /** 用户开始编辑目标表名时标记为自定义，避免保存前被源表名覆盖。 */
    const handleTargetTableNameInput = (row: TableRow) => {
      row.targetTableNameEdited = true;
      row.targetTableNameBase = row.desTableName ?? '';
    };

    /** 目标表名输入完成后按当前命名策略归一化；SOURCE 下原样保留用户输入。 */
    const handleTargetTableNameChange = (row: TableRow, value: string | null | undefined) => {
      const namingStrategy = dataSync.value.namingStrategy || 'SOURCE';
      const targetName = (value ?? '').trim();
      if (!targetName) {
        row.targetTableNameEdited = false;
        row.targetTableNameBase = row.srcTableName;
        row.desTableName = applyNamingStrategy(row.srcTableName, namingStrategy);
        return;
      }
      row.targetTableNameEdited = true;
      row.targetTableNameBase = targetName;
      row.desTableName = applyNamingStrategy(targetName, namingStrategy);
    };

    const removeTable = (index: number) => {
      selectedTables.value.splice(index, 1);
    };

    const loadRowFields = async (row: TableRow, force = false) => {
      if (row.fieldLoading || (!force && row.fieldLoaded)) {
        return;
      }
      if (!sourceDataSourceId.value || !sourceSchema.value || !row.srcTableName) {
        return;
      }
      row.fieldLoading = true;
      try {
        const sourceRequest = dataSourceService.getFields(sourceDataSourceId.value, sourceSchema.value, row.srcTableName).catch(() => null);
        const requests: Promise<any>[] = [sourceRequest];
        if (targetDataSourceId.value && targetSchema.value) {
          requests.push(
            dataSourceService
              .getFields(targetDataSourceId.value, targetSchema.value, row.desTableName || row.srcTableName)
              .catch(() => null),
          );
        }
        const results = await Promise.all(requests);
        row.sourceFields = Array.isArray(results[0]?.data) ? results[0].data : [];
        row.targetFields = Array.isArray(results[1]?.data) ? results[1].data : [];
        row.fieldLoaded = true;
      } catch (error) {
        console.error('获取表字段失败', error);
      } finally {
        row.fieldLoading = false;
      }
    };

    const handleExpandChange = (row: TableRow, expandedRows: TableRow[]) => {
      const expanded = Array.isArray(expandedRows) ? expandedRows.includes(row) : Boolean(expandedRows);
      if (expanded) {
        loadRowFields(row);
      }
    };

    const addMapping = (row: TableRow) => {
      row.fieldMapping.push({ source: '', target: '' });
    };

    const removeMapping = (row: TableRow, index: number) => {
      row.fieldMapping.splice(index, 1);
    };

    const clearMapping = (row: TableRow) => {
      row.fieldMapping = [];
    };

    const fillSameNameMapping = (row: TableRow) => {
      const sourceNames = row.sourceFields.map(fieldName).filter(Boolean);
      if (!sourceNames.length) {
        return;
      }
      const targetNames = new Set(
        row.targetFields
          .map(fieldName)
          .filter(Boolean)
          .map(name => name.toLowerCase()),
      );
      let names = targetNames.size ? sourceNames.filter(name => targetNames.has(name.toLowerCase())) : sourceNames;
      if (!names.length) {
        // 目标表尚未创建时没有目标字段，按源字段同名生成映射
        names = sourceNames;
      }
      const existingTargets = new Set(row.fieldMapping.map(mapping => (mapping.target || '').trim().toLowerCase()).filter(Boolean));
      const additions = names.filter(name => !existingTargets.has(name.toLowerCase())).map(name => ({ source: name, target: name }));
      if (!additions.length) {
        ElMessage.info('没有可填充的同名字段');
        return;
      }
      row.fieldMapping.push(...additions);
    };

    const hasCustomDbOptions = (row: TableRow): boolean =>
      Object.keys(row.dbOptions || {}).some(key => (row.dbOptions[key] ?? '') !== (targetOptionDefaults.value[key] ?? ''));

    /** 目标表尚未创建时用源表字段作为目标字段建议。 */
    const targetFieldCandidates = (row: TableRow): ColumnField[] => (row.targetFields.length ? row.targetFields : row.sourceFields);

    return {
      dataSyncService,
      alertService,
      dataSync,
      previousState,
      isSaving,
      currentLanguage,
      v$,
      handleSourceSelected,
      handleTargetSelected,
      selectedTables,
      sourceDataSourceId,
      sourceSchema,
      targetDataSourceId,
      targetSchema,
      targetType,
      targetTypeLabel,
      targetOptionDefs,
      targetOptionDefaults,
      targetOptionLoading,
      updateSelectedTables,
      handleNamingStrategyChange,
      handleTargetTableNameInput,
      handleTargetTableNameChange,
      removeTable,
      handleExpandChange,
      loadRowFields,
      addMapping,
      removeMapping,
      clearMapping,
      fillSameNameMapping,
      hasCustomDbOptions,
      targetFieldCandidates,
      fieldName,
      fieldLabel,
      dataSyncLoaded,
      ...useDateFormat({ entityRef: dataSync }),
    };
  },
  created(): void {},
  methods: {
    /** 只在校验过且已改动时提示，避免一进页面就显示红字. */
    fieldError(field: any, message: string): string {
      return field?.$anyDirty && field?.$invalid ? message : '';
    },
    save(): void {
      const jobName = this.dataSync.jobName?.trim();
      this.dataSync.jobName = jobName ?? '';
      if (!jobName || this.v$.$invalid) {
        this.v$.$touch();
        return;
      }
      this.isSaving = true;
      // 保存前按当前命名策略再归一化一次，避免输入框尚未失焦时提交原始大小写
      this.handleNamingStrategyChange();
      // 并发数非法时回退默认值 1
      this.dataSync.readParallelism = normalizeParallelism(this.dataSync.readParallelism);
      this.dataSync.writeParallelism = normalizeParallelism(this.dataSync.writeParallelism);
      // 构建表配置信息
      this.dataSync.selectedTables = this.selectedTables.map(table => ({
        id: table.id,
        srcTableName: table.srcTableName,
        srcSchemaName: this.sourceSchema,
        desTableName: table.desTableName || table.srcTableName,
        desSchemaName: this.targetSchema,
        srcColPks: table.srcColPks || null,
        desColPks: table.desColPks || null,
        columeConfig: JSON.stringify({
          fieldMapping: table.fieldMapping || [],
          dbOptions: table.dbOptions || {},
          // 未配置分区字段时不写入该键，保持历史 columeConfig 结构不变
          ...(table.partitionColumn?.trim() ? { partitionColumn: table.partitionColumn.trim() } : {}),
        }),
      }));

      if (this.dataSync.id) {
        this.dataSyncService()
          .update(this.dataSync)
          .then(param => {
            this.isSaving = false;
            this.previousState();
            this.alertService.showInfo(`A DataSync is updated with identifier ${param.id}`);
          })
          .catch(error => {
            this.isSaving = false;
            this.alertService.showHttpError(error.response);
          });
      } else {
        this.dataSyncService()
          .create(this.dataSync)
          .then(param => {
            this.isSaving = false;
            this.previousState();
            this.alertService.showSuccess(`A DataSync is created with identifier ${param.id}`);
          })
          .catch(error => {
            this.isSaving = false;
            this.alertService.showHttpError(error.response);
          });
      }
    },
  },
});
