import { type Ref, computed, defineComponent, inject, ref, watch } from 'vue';
import { ElMessageBox } from 'element-plus';
import { useRoute, useRouter } from 'vue-router';
import { useVuelidate } from '@vuelidate/core';

import DataSourceService from './data-source.service';
import { useDateFormat, useValidation } from '@/shared/composables';
import { useAlertService } from '@/shared/alert/alert.service';
import {
  dbTypes,
  findDbType,
  type ConnectionModeDef,
  type DbFormConfig,
  type ExtraParamDef,
  type IdentifierTypeDef,
  resolveDbFormConfig,
} from './db-types';
import {
  type OracleIdentifierType,
  type UrlMode,
  appendExtraParamsToUrl,
  buildSimpleUrl,
  parseConnectionModeUrl,
  renderUrlTemplate,
} from './db-url.util';

import { DataSource, type IDataSource } from '@/shared/model/data-source.model';

interface ExtraParamRow {
  key: string;
  value: string;
  required: boolean;
  label: string;
  description?: string;
}

export default defineComponent({
  name: 'DataSourceUpdate',
  setup() {
    const dataSourceService = inject('dataSourceService', () => new DataSourceService());
    const alertService = inject('alertService', () => useAlertService(), true);

    const dataSource: Ref<IDataSource> = ref(new DataSource());
    const isSaving = ref(false);
    const isTestingConnection = ref(false);
    const currentLanguage = inject('currentLanguage', () => computed(() => navigator.language ?? 'zh-cn'), true);

    const route = useRoute();
    const router = useRouter();

    const previousState = () => router.go(-1);

    const selectedDbType = computed(() => {
      if (!dataSource.value.type) return null;
      return findDbType(dataSource.value.type) || null;
    });

    // 表单字段/连接能力完全由数据源类型配置驱动，避免按类型硬编码判断
    const formConfig = computed<DbFormConfig>(() => resolveDbFormConfig(selectedDbType.value));

    const extraParamRows: Ref<ExtraParamRow[]> = ref([]);
    const selectedConnectionMode = ref('');
    const filePath = ref('');
    const urlMode = ref<UrlMode>('simple');
    // 自定义模式下用户填写的 URL，切换模式时用于保存与恢复
    const customUrl = ref('');
    // 连接字段是否被用户主动编辑过；用于区分“加载已有自定义 URL”与“用户重新填写地址”
    const connectionFieldsEdited = ref(false);
    const oracleIdentifierType = ref<OracleIdentifierType>('service');
    const driverStatus: Ref<any> = ref(null);
    const isUploadingDriver = ref(false);
    const driverUploadRef = ref<any>(null);
    const selectedDriverFiles: Ref<File[]> = ref([]);

    // 通用 JDBC 驱动按数据源隔离：路径由上传接口返回并写入 jdbc.driverJar
    const isGenericJdbc = computed(() => selectedDbType.value?.name === 'JDBC');
    const genericDriverPath = computed(() => {
      const value = dataSource.value.extraParams?.['jdbc.driverJar'];
      return typeof value === 'string' ? value.trim() : '';
    });
    const genericDriverOwner = computed(() => {
      if (!isGenericJdbc.value) return undefined;
      if (genericDriverPath.value) {
        const match = genericDriverPath.value.replace(/\\/g, '/').match(/drivers\/jdbc\/([^/]+)\/default\/?$/);
        // 旧版本共享目录 drivers/jdbc/default 不作为归属，重新上传时迁移到独立目录
        if (match && match[1] !== 'default' && /^[A-Za-z0-9_-]+$/.test(match[1])) {
          return match[1];
        }
      }
      // 已保存的数据源使用稳定归属，避免路径被清空后重复创建目录
      const id = dataSource.value.id ? String(dataSource.value.id).replace(/[^A-Za-z0-9_-]/g, '') : '';
      return id ? `ds${id}` : undefined;
    });
    const driverInstalled = computed(() => (isGenericJdbc.value ? !!genericDriverPath.value : !!driverStatus.value?.installed));
    const driverDisplayName = computed(() => {
      if (driverStatus.value?.jars?.length) {
        return driverStatus.value.jars.join('、');
      }
      return isGenericJdbc.value ? genericDriverPath.value || '驱动未上传' : '驱动未上传';
    });

    const selectedConnectionModeDef = computed<ConnectionModeDef | undefined>(() =>
      formConfig.value.connectionModes.find(m => m.value === selectedConnectionMode.value),
    );

    const showConnectionModeSelector = computed(() => formConfig.value.connectionModes.length > 0);
    const hasConnectionModes = computed(() => formConfig.value.connectionModes.length > 0);
    const showFileField = computed(() => !!selectedConnectionModeDef.value?.file);
    const showNetworkFields = computed(
      () => (formConfig.value.network && urlMode.value === 'simple') || !!selectedConnectionModeDef.value?.network,
    );
    const hostLabel = computed(() =>
      selectedConnectionModeDef.value?.network ? selectedConnectionModeDef.value.hostLabel || '主机' : 'IP/主机',
    );
    const identifierTypes = computed<IdentifierTypeDef[]>(() => formConfig.value.identifierTypes);
    const hasIdentifierTypes = computed(() => identifierTypes.value.length > 0);
    const databaseLabel = computed(() => {
      const configured = selectedDbType.value?.databaseLabel;
      if (configured) return configured;
      if (!hasIdentifierTypes.value) return '数据库名';
      const selected = identifierTypes.value.find(t => t.value === oracleIdentifierType.value);
      return selected ? selected.label.replace(/\s*\(.*\)\s*$/, '') : '数据库名';
    });
    // 需要用户名密码（与表单/测试连接逻辑共用）
    const requiresCredentials = computed(() => formConfig.value.credentials);

    const effectiveExtraParamsTemplate = computed<ExtraParamDef[]>(() => {
      const mode = selectedConnectionModeDef.value;
      return mode?.extraParamsTemplate ?? selectedDbType.value?.extraParamsTemplate ?? [];
    });

    const syncExtraParamsFromTemplate = () => {
      const dbType = selectedDbType.value;
      if (!dbType) {
        extraParamRows.value = [];
        return;
      }
      const template = effectiveExtraParamsTemplate.value;
      if (!template || template.length === 0) {
        extraParamRows.value = [];
        return;
      }

      const existingParams = dataSource.value.extraParams || {};
      const rows: ExtraParamRow[] = template.map(def => ({
        key: def.key,
        value: existingParams[def.key] ?? def.defaultValue ?? '',
        required: def.required,
        label: def.label,
        description: def.description,
      }));

      Object.keys(existingParams).forEach(k => {
        if (!template.find(t => t.key === k)) {
          rows.push({ key: k, value: existingParams[k], required: false, label: k });
        }
      });

      extraParamRows.value = rows;
    };

    const buildExtraParamsFromRows = () => {
      const result: Record<string, string> = {};
      extraParamRows.value.forEach(row => {
        if (row.value !== '' && row.value !== null && row.value !== undefined) {
          result[row.key] = row.value;
        }
      });
      dataSource.value.extraParams = Object.keys(result).length > 0 ? result : null;
    };

    const addExtraParam = () => {
      extraParamRows.value.push({ key: '', value: '', required: false, label: '' });
    };

    const removeExtraParam = (index: number) => {
      extraParamRows.value.splice(index, 1);
      buildExtraParamsFromRows();
    };

    watch(
      () => dataSource.value.type,
      () => {
        syncExtraParamsFromTemplate();
        loadDriverStatus();
      },
    );

    watch(selectedConnectionMode, () => {
      syncExtraParamsFromTemplate();
    });

    watch(
      () => dataSource.value.version,
      () => {
        loadDriverStatus();
      },
    );

    const showDriverUpload = computed(() => !!driverStatus.value && !driverStatus.value.preinstalled);

    const loadDriverStatus = async () => {
      driverStatus.value = null;
      if (selectedDbType.value?.jdbc === false || !dataSource.value.type) {
        return;
      }
      try {
        driverStatus.value = await dataSourceService().getDriverStatus(
          dataSource.value.type,
          dataSource.value.version || undefined,
          isGenericJdbc.value ? genericDriverOwner.value : undefined,
        );
      } catch (error) {
        driverStatus.value = null;
      }
    };

    let driverSelectTimer: ReturnType<typeof setTimeout> | null = null;

    const resetDriverFiles = () => {
      selectedDriverFiles.value = [];
      driverUploadRef.value?.clearFiles?.();
    };

    const onDriverFilesSelected = (_file: any, fileList: any[]) => {
      if (driverSelectTimer) {
        clearTimeout(driverSelectTimer);
      }
      driverSelectTimer = setTimeout(() => {
        driverSelectTimer = null;
        selectedDriverFiles.value = (fileList || []).map(item => item?.raw).filter((file): file is File => !!file);
        onDriverUpload();
      }, 0);
    };

    const onDriverFilesExceed = () => {
      alertService.showWarning('一次最多上传 10 个驱动文件');
    };

    const applyGenericDriverPath = (path: string) => {
      if (!isGenericJdbc.value || !path) return;
      const row = extraParamRows.value.find(item => item.key === 'jdbc.driverJar');
      if (row) {
        row.value = path;
      } else {
        extraParamRows.value.push({
          key: 'jdbc.driverJar',
          value: path,
          required: false,
          label: '驱动 Jar 路径',
          description: '驱动 Jar 文件或目录路径',
        });
      }
      dataSource.value.extraParams = { ...(dataSource.value.extraParams || {}), 'jdbc.driverJar': path };
    };

    const onDriverUpload = async () => {
      if (!dataSource.value.type || selectedDriverFiles.value.length === 0) {
        return;
      }
      if (driverInstalled.value) {
        const target = isGenericJdbc.value ? '该数据源' : '该类型';
        try {
          await ElMessageBox.confirm(`上传会替换${target}已有驱动，是否继续？`, '上传驱动', { type: 'warning' });
        } catch (error) {
          resetDriverFiles();
          return;
        }
      }
      isUploadingDriver.value = true;
      try {
        const result = await dataSourceService().uploadDriver(
          dataSource.value.type,
          selectedDriverFiles.value,
          true,
          isGenericJdbc.value ? genericDriverOwner.value : undefined,
        );
        if (isGenericJdbc.value && (result.driverPath || result.driverDir)) {
          applyGenericDriverPath(result.driverPath || result.driverDir);
        }
        driverStatus.value = result;
        alertService.showSuccess(result.message || '驱动上传成功');
      } catch (error) {
        alertService.showHttpError(error.response);
      } finally {
        isUploadingDriver.value = false;
        resetDriverFiles();
      }
    };

    let lastSelectedType: string | null = null;

    const clearConnectionFields = () => {
      dataSource.value.url = '';
      dataSource.value.hostname = '';
      dataSource.value.port = '';
      dataSource.value.database = '';
      dataSource.value.schemaName = '';
      dataSource.value.extraParams = null;
      customUrl.value = '';
      filePath.value = '';
      connectionFieldsEdited.value = false;
    };

    const onTypeChange = () => {
      const dbType = selectedDbType.value;
      if (!dbType) return;
      if (lastSelectedType && lastSelectedType !== dbType.name) {
        // 切换数据源类型后清空旧类型的连接字段，避免旧端口/库名参与新类型连接。
        clearConnectionFields();
        extraParamRows.value = [];
      }
      lastSelectedType = dbType.name;
      const cfg = formConfig.value;
      selectedConnectionMode.value = cfg.defaultConnectionMode ?? cfg.connectionModes[0]?.value ?? '';
      urlMode.value = cfg.network ? 'simple' : 'custom';
      customUrl.value = '';
      connectionFieldsEdited.value = false;
      oracleIdentifierType.value = cfg.identifierTypes[0]?.value ?? 'service';
      if (dbType.defaultPort && !dataSource.value.port) {
        dataSource.value.port = dbType.defaultPort;
      }
      if (dbType.supportedVersions.length > 0) {
        if (!dataSource.value.version || !dbType.supportedVersions.includes(dataSource.value.version)) {
          dataSource.value.version = dbType.supportedVersions[dbType.supportedVersions.length - 1];
        }
      } else {
        dataSource.value.version = null;
      }
      updateUrl();
    };

    const onUrlModeChange = (mode: UrlMode) => {
      urlMode.value = mode;
      connectionFieldsEdited.value = false;
      if (mode === 'simple') {
        // 切换前 url 仍是自定义值，先保存，避免生成简易 URL 时丢失
        if (dataSource.value.url && dataSource.value.url.trim()) {
          customUrl.value = dataSource.value.url;
        }
        updateUrl();
      } else if (customUrl.value && customUrl.value.trim()) {
        // 切回自定义模式：恢复之前保存的自定义 URL
        dataSource.value.url = customUrl.value;
      } else {
        updateUrl();
      }
    };

    const onOracleIdentifierTypeChange = (value: OracleIdentifierType) => {
      oracleIdentifierType.value = value;
      updateUrl();
    };

    const onConnectionModeChange = (mode: string) => {
      const previousMode = selectedConnectionMode.value;
      selectedConnectionMode.value = mode;
      const modeDef = formConfig.value.connectionModes.find(m => m.value === mode);
      connectionFieldsEdited.value = false;
      if (previousMode && previousMode !== mode) {
        // 切换连接方式后清理不属于新方式的旧地址字段。
        dataSource.value.url = '';
        dataSource.value.hostname = '';
        dataSource.value.port = '';
        dataSource.value.database = '';
        dataSource.value.schemaName = '';
        dataSource.value.extraParams = null;
        if (modeDef?.network) {
          filePath.value = '';
        }
      }
      if (modeDef?.defaultPort && !dataSource.value.port) {
        dataSource.value.port = modeDef.defaultPort;
      }
      updateUrl();
    };

    const onVersionChange = () => {};

    const inferConnectionModeFromUrl = (url?: string | null) => {
      const modes = formConfig.value.connectionModes;
      if (modes.length === 0) {
        selectedConnectionMode.value = '';
        filePath.value = '';
        return;
      }
      const matched = modes.find(m => m.urlPrefix && url && url.startsWith(m.urlPrefix));
      selectedConnectionMode.value = matched?.value ?? formConfig.value.defaultConnectionMode ?? modes[0].value;
      const fileMode = modes.find(m => m.file && m.urlPrefix);
      filePath.value = fileMode && url && url.startsWith(fileMode.urlPrefix!) ? url.substring(fileMode.urlPrefix!.length) : '';
    };

    const applyUrlModeFromUrl = () => {
      const cfg = formConfig.value;
      urlMode.value = dataSource.value.connectionMode === 'simple' ? 'simple' : 'custom';
      connectionFieldsEdited.value = false;
      lastSelectedType = dataSource.value.type ?? null;
      inferConnectionModeFromUrl(dataSource.value.url);
      const modeDef = selectedConnectionModeDef.value;
      const shouldParseUrlFields =
        (urlMode.value === 'simple' && cfg.network) || !!modeDef?.network || formConfig.value.connectionModes.length > 0;
      if (shouldParseUrlFields) {
        const fields = parseConnectionModeUrl(dataSource.value.type, dataSource.value.url, selectedConnectionMode.value);
        if (fields) {
          dataSource.value.hostname = fields.hostname;
          dataSource.value.port = fields.port;
          if (formConfig.value.connectionModes.length > 0) {
            if (fields.database) {
              dataSource.value.database = fields.database;
            }
          } else {
            dataSource.value.database = dataSource.value.database || fields.database;
          }
          if (!dataSource.value.schemaName && fields.schema) {
            dataSource.value.schemaName = fields.schema;
          }
          if (fields.oracleIdentifierType) {
            oracleIdentifierType.value = fields.oracleIdentifierType;
          }
        }
      }
    };

    const extraParamsInUrlValues = (): Record<string, string> => {
      if (!selectedDbType.value?.extraParamsInUrl) {
        return {};
      }
      const values: Record<string, string> = {};
      extraParamRows.value.forEach(row => {
        if (row.key && row.value !== null && row.value !== undefined && String(row.value).trim() !== '') {
          values[row.key] = row.value;
        }
      });
      return values;
    };

    const updateUrl = (event?: Event | string) => {
      // el-input 的 @input 事件参数是字符串，而不是 DOM Event；只要用户编辑了连接字段就要标记，
      // 否则自定义模式下会把新填写的文件路径/主机等 URL 重建逻辑提前返回。
      if (event !== undefined) {
        connectionFieldsEdited.value = true;
      }
      const dbType = selectedDbType.value;
      if (!dbType) return;

      const modeDef = selectedConnectionModeDef.value;
      if (modeDef?.urlTemplate) {
        // 自定义模式下加载已有地址且用户未修改连接字段时，保留原始 URL，避免被旧字段/模板重建。
        if (urlMode.value === 'custom' && !connectionFieldsEdited.value && dataSource.value.url?.trim()) {
          return;
        }
        if (modeDef.network && !dataSource.value.hostname) {
          dataSource.value.url = '';
          return;
        }
        dataSource.value.url = appendExtraParamsToUrl(
          dbType.name,
          renderUrlTemplate(modeDef.urlTemplate, {
            host: dataSource.value.hostname || '',
            port: dataSource.value.port || '',
            database: dataSource.value.database || '',
            file: filePath.value || '',
          }),
          extraParamsInUrlValues(),
        );
        return;
      }

      if (urlMode.value === 'custom') {
        // 非网络型/自定义模式：URL 由用户填写，为空时填入模板默认值
        if (!dataSource.value.url || !dataSource.value.url.trim()) {
          dataSource.value.url = buildSimpleUrl(dbType.name, { hostname: '', port: '', database: '' }, dataSource.value.version);
        }
        return;
      }

      dataSource.value.url = appendExtraParamsToUrl(
        dbType.name,
        buildSimpleUrl(
          dbType.name,
          {
            hostname: dataSource.value.hostname || '',
            port: dataSource.value.port || '',
            database: dataSource.value.database || '',
            schema: dataSource.value.schemaName || '',
            oracleIdentifierType: oracleIdentifierType.value,
          },
          dataSource.value.version,
        ),
        extraParamsInUrlValues(),
      );
    };

    const syncDerivedFields = () => {
      const cfg = formConfig.value;
      dataSource.value.connectionMode = urlMode.value;
      if (urlMode.value === 'custom') {
        const parsed = parseConnectionModeUrl(dataSource.value.type, dataSource.value.url, selectedConnectionMode.value);
        if (parsed) {
          dataSource.value.hostname = parsed.hostname;
          dataSource.value.port = parsed.port;
          if (parsed.database) {
            dataSource.value.database = parsed.database;
          }
          if (parsed.schema) {
            dataSource.value.schemaName = parsed.schema;
          }
          if (parsed.oracleIdentifierType) {
            oracleIdentifierType.value = parsed.oracleIdentifierType;
          }
        }
      }
      if (!cfg.schemaEnabled) {
        dataSource.value.schemaName = cfg.clearSchemaOnSave
          ? null
          : cfg.schemaFromUsername
            ? (dataSource.value.username || '').toUpperCase()
            : dataSource.value.database;
      }
    };

    const retrieveDataSource = async dataSourceId => {
      try {
        const res = await dataSourceService().find(dataSourceId);
        res.updateTime = new Date(res.updateTime);
        res.createTime = new Date(res.createTime);
        res.type = findDbType(res.type)?.name ?? (res.type || '').toUpperCase();
        dataSource.value = res;
        applyUrlModeFromUrl();
        syncExtraParamsFromTemplate();
        loadDriverStatus();
      } catch (error) {
        alertService.showHttpError(error.response);
      }
    };

    if (route.params?.dataSourceId) {
      retrieveDataSource(route.params.dataSourceId);
    }

    const validations = useValidation();
    const validationRules = {
      name: {},
      description: {},
      type: {},
      url: {},
      hostname: {},
      port: {},
      schemaName: {},
      username: {},
      password: {},
      updateTime: {},
      createTime: {},
      tenantId: {},
    };
    const v$ = useVuelidate(validationRules, dataSource as any);
    v$.value.$validate();

    const testConnectionDisabled = computed(() => {
      if (isTestingConnection.value || !dataSource.value.type || !dataSource.value.url) return true;
      const cfg = formConfig.value;
      if (!cfg.credentials) return false;
      if (cfg.network && urlMode.value === 'simple' && !dataSource.value.hostname) return true;
      if (cfg.credentialsOptional) return false;
      return !dataSource.value.username;
    });

    const testConnection = async () => {
      updateUrl();
      syncDerivedFields();
      buildExtraParamsFromRows();
      if (!dataSource.value.type || !dataSource.value.url) {
        alertService.showError('请先完成数据源配置');
        return;
      }
      if (requiresCredentials.value && !formConfig.value.credentialsOptional && !dataSource.value.username) {
        alertService.showError('请先填写用户名');
        return;
      }

      isTestingConnection.value = true;
      try {
        const result = await dataSourceService().testConnection(dataSource.value);
        if (result.success) {
          alertService.showSuccess(result.message || '连接测试成功');
        } else {
          alertService.showErrorDetail('连接测试失败', result.message || '连接测试失败，请检查数据源配置');
        }
      } catch (error) {
        alertService.showHttpError(error.response);
      } finally {
        isTestingConnection.value = false;
      }
    };

    return {
      dataSourceService,
      alertService,
      dataSource,
      previousState,
      isSaving,
      isTestingConnection,
      currentLanguage,
      v$,
      dbTypes,
      selectedDbType,
      formConfig,
      extraParamRows,
      selectedConnectionMode,
      selectedConnectionModeDef,
      filePath,
      requiresCredentials,
      urlMode,
      oracleIdentifierType,
      showConnectionModeSelector,
      hasConnectionModes,
      showFileField,
      showNetworkFields,
      hostLabel,
      identifierTypes,
      hasIdentifierTypes,
      databaseLabel,
      effectiveExtraParamsTemplate,
      driverStatus,
      showDriverUpload,
      driverInstalled,
      driverDisplayName,
      isUploadingDriver,
      driverUploadRef,
      selectedDriverFiles,
      onDriverFilesSelected,
      onDriverFilesExceed,
      onDriverUpload,
      testConnectionDisabled,
      onTypeChange,
      onConnectionModeChange,
      onUrlModeChange,
      onOracleIdentifierTypeChange,
      onVersionChange,
      updateUrl,
      testConnection,
      addExtraParam,
      removeExtraParam,
      buildExtraParamsFromRows,
      syncDerivedFields,
      ...useDateFormat({ entityRef: dataSource }),
    };
  },
  created(): void {},
  methods: {
    save(): void {
      this.updateUrl();
      this.syncDerivedFields();
      this.buildExtraParamsFromRows();
      const cfg: DbFormConfig = this.formConfig;
      if (cfg.clearCredentialsOnSave) {
        this.dataSource.username = null;
        this.dataSource.password = null;
      }
      if (cfg.clearDatabaseOnSave) {
        this.dataSource.database = null;
        this.dataSource.schemaName = null;
      }
      if (this.urlMode === 'custom' && (!this.dataSource.url || !this.dataSource.url.trim())) {
        this.alertService.showError('请输入 JDBC URL');
        return;
      }
      this.isSaving = true;
      if (this.dataSource.id) {
        this.dataSourceService()
          .update(this.dataSource)
          .then(param => {
            this.isSaving = false;
            this.previousState();
            this.alertService.showInfo(`A DataSource is updated with identifier ${param.id}`);
          })
          .catch(error => {
            this.isSaving = false;
            this.alertService.showHttpError(error.response);
          });
      } else {
        this.dataSourceService()
          .create(this.dataSource)
          .then(param => {
            this.isSaving = false;
            this.previousState();
            this.alertService.showSuccess(`A DataSource is created with identifier ${param.id}`);
          })
          .catch(error => {
            this.isSaving = false;
            this.alertService.showHttpError(error.response);
          });
      }
    },
  },
});
