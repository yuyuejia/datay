import {
  type Ref,
  defineComponent,
  inject,
  nextTick,
  onMounted,
  ref,
  computed,
  watch,
} from "vue";
import { useRoute, useRouter } from "vue-router";

import DataModelService from "./data-model.service";
import DataSourceService from "../data-source/data-source.service";
import ModelDirectoryService from "./model-directory.service";
import ModelDataPreview from "./ModelDataPreview.vue";
import ModelLineage from "./ModelLineage.vue";
import { type IDataModel } from "@/shared/model/data-model.model";
import {
  type IModelDirectory,
  ModelDirectory,
} from "@/shared/model/model-directory.model";
import { type IModelField } from "@/shared/model/model-field.model";
import { DimensionRole, type IDimensionRole } from "@/shared/model/dimension-role.model";
import { useDateFormat } from "@/shared/composables";
import { useAlertService } from "@/shared/alert/alert.service";

interface TreeNode {
  id: string;
  label: string;
  type: "directory" | "model";
  children?: TreeNode[];
  data?: any;
}

const FIELD_TYPE_LABELS: Record<string, string> = {
  VARCHAR: "字符串",
  TEXT: "大文本",
  BINARY: "二进制",
  BLOB: "大对象(BLOB)",
  INTEGER: "整数",
  LONG: "长整型",
  DOUBLE: "双精度",
  DECIMAL: "高精度数值",
  DATE: "日期",
  DATETIME: "日期时间",
  BOOLEAN: "布尔",
};

const MODEL_TYPE_LABELS: Record<string, string> = {
  ODS: "ODS 贴源层",
  DWD: "DWD 明细层",
  DWS: "DWS 汇总层",
  ADS: "ADS 应用层",
  DIMENSION: "维度表",
};

const MODEL_TYPE_TAG_TYPES: Record<string, string> = {
  ODS: "info",
  DWD: "",
  DWS: "warning",
  ADS: "danger",
  DIMENSION: "primary",
};

const FIELD_TYPES_WITH_LENGTH_ONLY = ["VARCHAR"];
const FIELD_TYPES_WITH_PRECISION_AND_SCALE = ["DECIMAL", "DOUBLE"];

export default defineComponent({
  name: "DataModel",
  components: {
    ModelDataPreview,
    ModelLineage,
  },
  setup() {
    const dateFormat = useDateFormat();
    const dataModelService = inject(
      "dataModelService",
      () => new DataModelService(),
    );
    const dataSourceService = inject(
      "dataSourceService",
      () => new DataSourceService(),
    );
    const modelDirectoryService = inject(
      "modelDirectoryService",
      () => new ModelDirectoryService(),
    );
    const alertService = inject("alertService", () => useAlertService(), true);

    const router = useRouter();
    const route = useRoute();

    const treeData: Ref<TreeNode[]> = ref([]);
    const directoryList: Ref<IModelDirectory[]> = ref([]);
    const treeProps = { children: "children", label: "label" };
    const treeRef = ref(null);

    const selectedModel: Ref<IDataModel | null> = ref(null);
    const modelFields: Ref<IModelField[]> = ref([]);
    const fieldsLoading = ref(false);
    const activeDetailTab = ref("fields");

    const dimensionRoleList: Ref<IDimensionRole[]> = ref([]);
    const dimensionRolesLoading = ref(false);
    const dimensionRolesSaving = ref(false);

    const directoryDialogVisible = ref(false);
    const directoryDialogTitle = ref("新增目录");
    const directoryForm: Ref<IModelDirectory> = ref(new ModelDirectory());
    const editingDirectoryId: Ref<string | null> = ref(null);

    const deleteDialogVisible = ref(false);
    const deleteMessage = ref("");
    const deleteTarget: Ref<any> = ref(null);
    const deleteType: Ref<string> = ref("");

    const materializeDialogVisible = ref(false);
    const materializeLoading = ref(false);
    const dataSources: Ref<any[]> = ref([]);
    const defaultWarehouseId = ref<string | null>(null);
    const materializeSchemas: Ref<string[]> = ref([]);
    const materializeTableExists = ref(false);
    const materializeDDLPreview = ref("");
    const materializeDDLPreviewError = ref("");
    const materializeDDLPreviewLoading = ref(false);
    const materializePhysicalTypes: Ref<string[]> = ref([]);
    const activeMaterializeTab = ref<"fields" | "advanced" | "sql">("fields");
    const materializeOptionDefs: Ref<any[]> = ref([]);
    const materializeDbOptions: Ref<Record<string, string>> = ref({});

    const materializeForm = ref({
      dataSourceId: null as string | null,
      schemaName: "",
      tableName: "",
    });

    const materializeFields: Ref<any[]> = ref([]);
    const materializeGenerateData = ref(false);
    const materializeDataStart = ref("");
    const materializeDataEnd = ref("");

    const isTimeDimensionModel = computed(
      () =>
        selectedModel.value?.modelType === "DIMENSION" &&
        selectedModel.value?.dimensionKind === "TIME",
    );

    const isDegenerateDimensionModel = computed(
      () =>
        selectedModel.value?.modelType === "DIMENSION" &&
        selectedModel.value?.dimensionKind === "DEGENERATE",
    );

    const dimensionKindLabel = computed(() => {
      const kind = selectedModel.value?.dimensionKind;
      if (selectedModel.value?.modelType !== "DIMENSION") {
        return "-";
      }
      return (
        {
          NORMAL: "普通维度",
          HIERARCHY: "层级维度",
          TIME: "时间维度",
          DEGENERATE: "退化维度",
        }[kind || "NORMAL"] || kind || "普通维度"
      );
    });

    const canMaterialize = computed(() => {
      return (
        materializeForm.value.dataSourceId !== null &&
        materializeForm.value.tableName.trim() !== "" &&
        materializeFields.value.length > 0 &&
        materializeFields.value.every(
          (f) => f.physicalType && f.physicalType.trim() !== "",
        )
      );
    });

    const hasAdvancedOptions = computed(
      () => materializeOptionDefs.value.length > 0,
    );

    const hasCustomizedAdvancedOptions = computed(() =>
      materializeOptionDefs.value.some((option) => {
        const current = (materializeDbOptions.value[option.key] ?? "").trim();
        const defaultValue = (option.defaultValue ?? "").trim();
        return current !== defaultValue;
      }),
    );

    /** 按 group 汇总配置项，保持后端返回顺序。 */
    const materializeOptionGroups = computed(() => {
      const groups: { name: string; options: any[] }[] = [];
      for (const option of materializeOptionDefs.value) {
        const name = option.group || "高级设置";
        let group = groups.find((item) => item.name === name);
        if (!group) {
          group = { name, options: [] };
          groups.push(group);
        }
        group.options.push(option);
      }
      return groups;
    });

    const isMaterializeOptionVisible = (option: any): boolean => {
      if (!option.visibleWhenKey) {
        return true;
      }
      const current = materializeDbOptions.value[option.visibleWhenKey] ?? "";
      return (option.visibleWhenValues || []).includes(current);
    };

    const getMaterializeFieldOptionValue = (option: any): string[] => {
      const raw = materializeDbOptions.value[option.key] || "";
      return raw
        .split(",")
        .map((item: string) => item.trim())
        .filter((item: string) => item !== "");
    };

    const setMaterializeFieldOptionValue = (option: any, value: string[]) => {
      materializeDbOptions.value[option.key] = (value || []).join(",");
    };

    const modelTypeLabel = computed(() => {
      const type = selectedModel.value?.modelType;
      if (!type) return "-";
      return MODEL_TYPE_LABELS[type] || type;
    });

    const modelTypeTagType = computed(() => {
      const type = selectedModel.value?.modelType;
      if (!type) return "info";
      return MODEL_TYPE_TAG_TYPES[type] || "info";
    });

    const needsMaterializeLength = (logicalType: string) => {
      return FIELD_TYPES_WITH_LENGTH_ONLY.includes(
        (logicalType || "").toUpperCase(),
      );
    };

    const needsMaterializePrecision = (logicalType: string) => {
      return FIELD_TYPES_WITH_PRECISION_AND_SCALE.includes(
        (logicalType || "").toUpperCase(),
      );
    };

    const needsMaterializeScale = (logicalType: string) => {
      return FIELD_TYPES_WITH_PRECISION_AND_SCALE.includes(
        (logicalType || "").toUpperCase(),
      );
    };

    const openMaterializeDialog = async () => {
      if (!selectedModel.value) {
        alertService.showWarning("请先选择一个模型");
        return;
      }
      materializeDialogVisible.value = true;
      materializeDDLPreview.value = "";
      materializeDDLPreviewError.value = "";
      materializeTableExists.value = false;
      materializeForm.value = {
        dataSourceId: selectedModel.value.dataSourceId ?? null,
        schemaName: selectedModel.value.schemaName || "",
        tableName:
          selectedModel.value.tableName ||
          selectedModel.value.code ||
          selectedModel.value.name ||
          "",
      };
      materializeFields.value = [];
      materializeSchemas.value = [];
      materializePhysicalTypes.value = [];
      materializeOptionDefs.value = [];
      materializeDbOptions.value = {};
      activeMaterializeTab.value = "fields";
      defaultWarehouseId.value = null;
      materializeGenerateData.value = isTimeDimensionModel.value;
      materializeDataStart.value = selectedModel.value.timeStart || "";
      materializeDataEnd.value = selectedModel.value.timeEnd || "";

      try {
        const [dsRes, defaultRes] = await Promise.all([
          dataSourceService().retrieve(),
          dataSourceService()
            .getDefaultWarehouse()
            .catch(() => null),
        ]);
        dataSources.value = dsRes.data || [];
        defaultWarehouseId.value = defaultRes?.data?.dataSourceId ?? null;
        if (!materializeForm.value.dataSourceId) {
          materializeForm.value.dataSourceId = defaultWarehouseId.value;
        }
        if (!materializeForm.value.schemaName) {
          const ds = dataSources.value.find(
            (d) => d.id === materializeForm.value.dataSourceId,
          );
          if (ds?.schemaName) {
            materializeForm.value.schemaName = ds.schemaName;
          }
        }
      } catch (err) {
        alertService.showHttpError(err.response);
      }

      if (materializeForm.value.dataSourceId) {
        await onDataSourceChange();
      }
    };

    const onDataSourceChange = async () => {
      const dsId = materializeForm.value.dataSourceId;
      if (!dsId) return;
      materializeLoading.value = true;
      materializeTableExists.value = false;
      materializeDDLPreview.value = "";
      materializeDDLPreviewError.value = "";
      materializeOptionDefs.value = [];
      materializeDbOptions.value = {};
      activeMaterializeTab.value = "fields";

      try {
        const res = await dataModelService().getMaterializeFields(
          selectedModel.value!.id!,
          dsId,
        );
        materializeFields.value = res.data || [];

        try {
          const optionRes = await dataModelService().getMaterializeOptions(
            selectedModel.value!.id!,
            dsId,
          );
          materializeOptionDefs.value = optionRes.data?.options || [];
          materializeDbOptions.value = { ...(optionRes.data?.values || {}) };
        } catch (e) {
          materializeOptionDefs.value = [];
          materializeDbOptions.value = {};
        }

        try {
          const typeRes =
            await dataModelService().getSupportedPhysicalTypes(dsId);
          materializePhysicalTypes.value = typeRes.data || [];
        } catch (e) {
          materializePhysicalTypes.value = [];
        }

        try {
          const schemaRes = await dataSourceService().getSchemas(dsId);
          materializeSchemas.value = schemaRes.data || [];
          if (materializeSchemas.value.length === 0) {
            materializeSchemas.value = ["public"];
          }
          const currentSchema = materializeForm.value.schemaName;
          if (
            currentSchema &&
            materializeSchemas.value.includes(currentSchema)
          ) {
            materializeForm.value.schemaName = currentSchema;
          } else {
            const defaultDs = dataSources.value.find(
              (d) => d.id === defaultWarehouseId.value,
            );
            const selectedDs = dataSources.value.find((d) => d.id === dsId);
            const fallbackSchema =
              defaultDs?.schemaName || selectedDs?.schemaName;
            if (
              fallbackSchema &&
              materializeSchemas.value.includes(fallbackSchema)
            ) {
              materializeForm.value.schemaName = fallbackSchema;
            } else {
              materializeForm.value.schemaName =
                materializeSchemas.value[0] || "";
            }
          }
        } catch (e) {
          materializeSchemas.value = [];
          materializeForm.value.schemaName = "";
        }

        await checkMaterializeTableExists();
      } catch (err) {
        alertService.showHttpError(err.response);
      } finally {
        materializeLoading.value = false;
      }
    };

    const checkMaterializeTableExists = async () => {
      if (
        !materializeForm.value.dataSourceId ||
        !materializeForm.value.tableName
      )
        return;

      try {
        const res = await dataModelService().checkMaterialize(
          selectedModel.value!.id!,
          {
            dataSourceId: materializeForm.value.dataSourceId,
            schemaName: materializeForm.value.schemaName,
            tableName: materializeForm.value.tableName,
          },
        );
        materializeTableExists.value = res.data?.tableExists || false;
      } catch (err) {
        console.warn("检查表存在性失败", err);
      }
    };

    const previewMaterializeDDL = async (silent = false) => {
      materializeDDLPreviewError.value = "";
      if (!canMaterialize.value) {
        materializeDDLPreview.value = "";
        if (!silent) {
          alertService.showWarning("请先完善物化信息");
        }
        return;
      }
      materializeDDLPreviewLoading.value = true;
      try {
        const res = await dataModelService().generateMaterializeDDL(
          selectedModel.value!.id!,
          {
            dataSourceId: materializeForm.value.dataSourceId,
            schemaName: materializeForm.value.schemaName,
            tableName: materializeForm.value.tableName,
            fields: materializeFields.value,
            dbOptions: { ...materializeDbOptions.value },
          },
        );
        if (res.data?.success === false) {
          materializeDDLPreview.value = "";
          materializeDDLPreviewError.value =
            res.data?.message || "生成 DDL 失败";
        } else {
          materializeDDLPreview.value = res.data?.ddl || res.data || "";
        }
      } catch (err: any) {
        materializeDDLPreview.value = "";
        materializeDDLPreviewError.value =
          err?.response?.data?.message || "生成 DDL 失败";
        if (!silent) {
          alertService.showHttpError(err.response);
        }
      } finally {
        materializeDDLPreviewLoading.value = false;
      }
    };

    // 每次切到 SQL 预览页签都重新生成，确保反映最新的字段与高级设置。
    watch(activeMaterializeTab, (tab) => {
      if (tab === "sql") {
        void previewMaterializeDDL(true);
      }
    });

    const confirmMaterialize = async () => {
      if (!canMaterialize.value) {
        alertService.showWarning("请先完善物化信息");
        return;
      }

      materializeLoading.value = true;
      try {
        const res = await dataModelService().materialize(
          selectedModel.value!.id!,
          {
            dataSourceId: materializeForm.value.dataSourceId,
            schemaName: materializeForm.value.schemaName,
            tableName: materializeForm.value.tableName,
            overwrite: true,
            fields: materializeFields.value,
            dbOptions: { ...materializeDbOptions.value },
            generateData:
              isTimeDimensionModel.value && materializeGenerateData.value,
            dataStart: materializeDataStart.value || null,
            dataEnd: materializeDataEnd.value || null,
          },
        );

        const result = res.data;
        if (result?.success) {
          const dataRowsHint =
            result.dataRows != null
              ? `，已生成预置数据 ${result.dataRows} 行`
              : "";
          alertService.showSuccess(
            `物化成功！已生成表 ${materializeForm.value.schemaName ? materializeForm.value.schemaName + "." : ""}${materializeForm.value.tableName}${dataRowsHint}`,
          );
          materializeDialogVisible.value = false;
          const updated = await dataModelService().find(
            selectedModel.value!.id!,
          );
          selectedModel.value = updated;
          const updateNode = (nodes: TreeNode[]): boolean => {
            for (const node of nodes) {
              if (node.type === "model" && node.id === updated.id) {
                node.data = updated;
                return true;
              }
              if (node.children && updateNode(node.children)) {
                return true;
              }
            }
            return false;
          };
          updateNode(treeData.value);
        } else {
          if (
            hasAdvancedOptions.value &&
            isMaterializeDbOptionError(result?.message)
          ) {
            activeMaterializeTab.value = "advanced";
          }
          alertService.showError(result?.message || "物化失败");
        }
      } catch (err: any) {
        const message = err?.response?.data?.message || "物化失败";
        if (
          hasAdvancedOptions.value &&
          isMaterializeDbOptionError(message)
        ) {
          activeMaterializeTab.value = "advanced";
        }
        alertService.showError(message);
      } finally {
        materializeLoading.value = false;
      }
    };

    const isMaterializeDbOptionError = (message?: string): boolean => {
      if (!message) {
        return false;
      }
      return /Doris|KEY 列|分桶|副本|PROPERTIES|表模型|Merge-on-Write|Light Schema|存储介质|压缩|冷却时间/.test(
        message,
      );
    };

    const regenerateTimeData = async () => {
      if (!selectedModel.value || !isTimeDimensionModel.value) {
        alertService.showWarning("仅时间维度支持生成预置数据");
        return;
      }
      if (!selectedModel.value.dataSourceId || !selectedModel.value.tableName) {
        alertService.showWarning("请先物化该时间维度");
        return;
      }
      materializeLoading.value = true;
      try {
        const res = await dataModelService().generateTimeData(
          selectedModel.value.id!,
          {
            dataSourceId: selectedModel.value.dataSourceId,
            schemaName: selectedModel.value.schemaName,
            tableName: selectedModel.value.tableName,
            start: selectedModel.value.timeStart,
            end: selectedModel.value.timeEnd,
            overwrite: true,
          },
        );
        alertService.showSuccess(`已生成预置数据 ${res.data?.rows ?? 0} 行`);
      } catch (err: any) {
        alertService.showError(
          err?.response?.data?.message || "生成预置数据失败",
        );
      } finally {
        materializeLoading.value = false;
      }
    };

    const getDataSourceName = (
      dataSourceId: string | null | undefined,
    ): string => {
      if (!dataSourceId) return "-";
      const ds = dataSources.value.find((d) => d.id === dataSourceId);
      return ds?.name || String(dataSourceId);
    };

    const getPhysicalTableName = (model: IDataModel | null): string => {
      if (!model) return "-";
      const parts: string[] = [];
      if (model.schemaName) parts.push(model.schemaName);
      if (model.tableName) parts.push(model.tableName);
      return parts.length > 0 ? parts.join(".") : "-";
    };

    const loadTree = async () => {
      try {
        const dirRes = await modelDirectoryService().retrieve();
        const directories: IModelDirectory[] = dirRes.data;
        directoryList.value = directories;
        const modelRes = await dataModelService().retrieve();
        const models: IDataModel[] = modelRes.data;

        const modelMap = new Map<string, IDataModel[]>();
        for (const model of models) {
          const dirId = model.directoryId || "";
          if (!modelMap.has(dirId)) {
            modelMap.set(dirId, []);
          }
          modelMap.get(dirId)!.push(model);
        }

        const buildTree = (parentId: string | null): TreeNode[] => {
          const children: TreeNode[] = [];
          const dirs = directories.filter(
            (d) => (d.parentId || null) === parentId,
          );
          dirs.sort((a, b) => (a.sortOrder || 0) - (b.sortOrder || 0));
          for (const dir of dirs) {
            const node: TreeNode = {
              id: dir.id!,
              label: dir.name || "",
              type: "directory",
              children: [],
              data: dir,
            };
            const subChildren = buildTree(dir.id!);
            const dirModels = modelMap.get(dir.id!) || [];
            for (const model of dirModels) {
              subChildren.push({
                id: model.id!,
                label: model.name || "",
                type: "model",
                data: model,
              });
            }
            node.children = subChildren.length > 0 ? subChildren : undefined;
            children.push(node);
          }
          return children;
        };

        const rootNodes = buildTree(null);
        const rootModels = modelMap.get("") || [];
        for (const model of rootModels) {
          rootNodes.push({
            id: model.id!,
            label: model.name || "",
            type: "model",
            data: model,
          });
        }
        treeData.value = rootNodes;
      } catch (err) {
        alertService.showHttpError(err.response);
      }
    };

    const compareDirectories = (
      a: IModelDirectory,
      b: IModelDirectory,
    ): number =>
      (a.sortOrder ?? 0) - (b.sortOrder ?? 0) ||
      String(a.name || "").localeCompare(String(b.name || ""));

    const siblingDirectories = (
      directory: IModelDirectory,
    ): IModelDirectory[] =>
      directoryList.value
        .filter(
          (item) => (item.parentId || null) === (directory.parentId || null),
        )
        .slice()
        .sort(compareDirectories);

    const canMoveDirectory = (
      directory: IModelDirectory,
      offset: number,
    ): boolean => {
      const siblings = siblingDirectories(directory);
      const index = siblings.findIndex((item) => item.id === directory.id);
      const targetIndex = index + offset;
      return index >= 0 && targetIndex >= 0 && targetIndex < siblings.length;
    };

    /** 在同一父目录下上移 / 下移，通过重排 sortOrder 持久化顺序。 */
    const moveDirectory = async (
      directory: IModelDirectory,
      offset: number,
    ) => {
      const siblings = siblingDirectories(directory);
      const index = siblings.findIndex((item) => item.id === directory.id);
      const targetIndex = index + offset;
      if (index < 0 || targetIndex < 0 || targetIndex >= siblings.length) {
        return;
      }
      const reordered = siblings.slice();
      [reordered[index], reordered[targetIndex]] = [
        reordered[targetIndex],
        reordered[index],
      ];
      try {
        await Promise.all(
          reordered
            .map((item, order) => ({ item, order }))
            .filter(
              ({ item, order }) => (item.sortOrder ?? -1) !== order,
            )
            .map(({ item, order }) =>
              modelDirectoryService().update({ ...item, sortOrder: order }),
            ),
        );
        await loadTree();
      } catch (err) {
        alertService.showHttpError(err.response);
      }
    };

    const handleNodeClick = async (data: TreeNode) => {
      activeDetailTab.value = "fields";
      if (data.type === "model") {
        selectedModel.value = data.data;
        await loadModelFields(data.data.id!);
        if (data.data.modelType === "DIMENSION") {
          await loadDimensionRoles(data.data.id!);
        } else {
          dimensionRoleList.value = [];
        }
      } else {
        selectedModel.value = null;
        modelFields.value = [];
        dimensionRoleList.value = [];
      }
    };

    const findModelNode = (nodes: TreeNode[], modelId: string): TreeNode | null => {
      for (const node of nodes) {
        if (node.type === "model" && node.id === modelId) {
          return node;
        }
        if (node.children) {
          const found = findModelNode(node.children, modelId);
          if (found) return found;
        }
      }
      return null;
    };

    const handleLineageModelSelect = async (modelId: string) => {
      const targetNode = findModelNode(treeData.value, modelId);
      if (targetNode) {
        await handleNodeClick(targetNode);
        (treeRef.value as any)?.setCurrentKey(targetNode.id);
      }
    };

    watch(
      () => route.query.modelId,
      async modelId => {
        if (modelId) {
          await handleLineageModelSelect(String(modelId));
        }
      },
    );

    const loadModelFields = async (modelId: string) => {
      fieldsLoading.value = true;
      try {
        const res = await dataModelService().getFields(modelId);
        const fields: IModelField[] = res.data;
        for (const field of fields) {
          if (field.dimensionModelId) {
            try {
              const dimRes = await dataModelService().find(
                field.dimensionModelId,
              );
              (field as any)._dimensionModelName = dimRes.name;
            } catch (e) {
              (field as any)._dimensionModelName = String(
                field.dimensionModelId,
              );
            }
          }
        }
        modelFields.value = fields;
      } catch (err) {
        alertService.showHttpError(err.response);
      } finally {
        fieldsLoading.value = false;
      }
    };

    const loadDimensionRoles = async (modelId: string) => {
      dimensionRolesLoading.value = true;
      try {
        const roles = await dataModelService().getDimensionRoles(modelId);
        dimensionRoleList.value = (roles || []).map(
          (role) =>
            new DimensionRole(
              role.id,
              role.dimensionModelId,
              role.code,
              role.name,
              role.description,
              role.sortOrder,
            ),
        );
      } catch (err) {
        alertService.showHttpError(err.response);
      } finally {
        dimensionRolesLoading.value = false;
      }
    };

    const addDimensionRole = () => {
      if (!selectedModel.value?.id) {
        return;
      }
      dimensionRoleList.value.push(
        new DimensionRole(
          undefined,
          selectedModel.value.id,
          "",
          "",
          "",
          dimensionRoleList.value.length,
        ),
      );
    };

    const removeDimensionRole = (index: number) => {
      dimensionRoleList.value.splice(index, 1);
      dimensionRoleList.value.forEach((role, i) => {
        role.sortOrder = i;
      });
    };

    const moveDimensionRole = (index: number, offset: number) => {
      const target = index + offset;
      if (target < 0 || target >= dimensionRoleList.value.length) {
        return;
      }
      const roles = dimensionRoleList.value;
      [roles[index], roles[target]] = [roles[target], roles[index]];
      roles.forEach((role, i) => {
        role.sortOrder = i;
      });
    };

    const saveDimensionRoles = async () => {
      if (!selectedModel.value?.id) {
        return;
      }
      const normalized: IDimensionRole[] = [];
      const seen = new Set<string>();
      for (let i = 0; i < dimensionRoleList.value.length; i++) {
        const role = dimensionRoleList.value[i];
        const code = (role.code || "").trim().toUpperCase();
        if (!code) {
          alertService.showWarning("维度角色编码不能为空");
          return;
        }
        if (!/^[A-Z][A-Z0-9_]*$/.test(code)) {
          alertService.showWarning(
            `维度角色编码只能包含大写字母、数字和下划线，且必须以字母开头：${code}`,
          );
          return;
        }
        if (seen.has(code)) {
          alertService.showWarning(`维度角色编码重复：${code}`);
          return;
        }
        seen.add(code);
        normalized.push({
          id: role.id,
          dimensionModelId: selectedModel.value.id,
          code,
          name: (role.name || "").trim() || code,
          description: role.description,
          sortOrder: i,
        });
      }
      dimensionRolesSaving.value = true;
      const previous = dimensionRoleList.value.map(
        (role) =>
          new DimensionRole(
            role.id,
            role.dimensionModelId,
            role.code,
            role.name,
            role.description,
            role.sortOrder,
          ),
      );
      try {
        const saved = await dataModelService().saveDimensionRoles(
          selectedModel.value.id,
          normalized,
        );
        dimensionRoleList.value = (saved || []).map(
          (role) =>
            new DimensionRole(
              role.id,
              role.dimensionModelId,
              role.code,
              role.name,
              role.description,
              role.sortOrder,
            ),
        );
        alertService.showSuccess("维度角色已保存");
      } catch (err) {
        dimensionRoleList.value = previous;
        alertService.showHttpError(err.response);
      } finally {
        dimensionRolesSaving.value = false;
      }
    };

    const showAddDirectoryDialog = (parentId: string | null) => {
      editingDirectoryId.value = null;
      directoryDialogTitle.value = "新增目录";
      directoryForm.value = new ModelDirectory();
      directoryForm.value.parentId = parentId;
      directoryForm.value.sortOrder = 0;
      directoryDialogVisible.value = true;
    };

    const showEditDirectoryDialog = (directory: IModelDirectory) => {
      editingDirectoryId.value = directory.id ?? null;
      directoryDialogTitle.value = "编辑目录";
      directoryForm.value = { ...directory };
      directoryDialogVisible.value = true;
    };

    const saveDirectory = async () => {
      try {
        if (editingDirectoryId.value) {
          directoryForm.value.id = editingDirectoryId.value;
          await modelDirectoryService().update(directoryForm.value);
        } else {
          await modelDirectoryService().create(directoryForm.value);
        }
        directoryDialogVisible.value = false;
        alertService.showSuccess("目录保存成功");
        await loadTree();
      } catch (err) {
        alertService.showHttpError(err.response);
      }
    };

    const showAddModelDialog = (directoryId: string) => {
      router.push({
        name: "DataModelCreate",
        query: { directoryId: String(directoryId) },
      });
    };

    const handleDeleteNode = (data: TreeNode) => {
      deleteTarget.value = data;
      deleteType.value = data.type;
      if (data.type === "directory") {
        deleteMessage.value = `确定要删除目录"${data.label}"吗？删除后该目录下的所有模型将移到根目录。`;
      } else {
        deleteMessage.value = `确定要删除数据模型"${data.label}"吗？删除后模型的所有字段也将被删除。`;
      }
      deleteDialogVisible.value = true;
    };

    /** 目录节点「更多」下拉：上移 / 下移 / 删除。 */
    const handleDirectoryCommand = (command: string, node: TreeNode) => {
      switch (command) {
        case 'move-up':
          moveDirectory(node.data, -1);
          break;
        case 'move-down':
          moveDirectory(node.data, 1);
          break;
        case 'delete':
          handleDeleteNode(node);
          break;
        default:
          break;
      }
    };

    const prepareRemove = (model: IDataModel) => {
      deleteTarget.value = { id: model.id, label: model.name, type: "model" };
      deleteType.value = "model";
      deleteMessage.value = `确定要删除数据模型"${model.name}"吗？删除后模型的所有字段也将被删除。`;
      deleteDialogVisible.value = true;
    };

    const confirmDelete = async () => {
      try {
        if (deleteType.value === "directory") {
          await modelDirectoryService().delete(deleteTarget.value.id);
          alertService.showSuccess("目录删除成功");
        } else {
          await dataModelService().delete(deleteTarget.value.id);
          if (selectedModel.value?.id === deleteTarget.value.id) {
            selectedModel.value = null;
            modelFields.value = [];
          }
          alertService.showSuccess("模型删除成功");
        }
        deleteDialogVisible.value = false;
        await loadTree();
      } catch (err) {
        alertService.showHttpError(err.response);
      }
    };

    const getFieldTypeLabel = (type: string) => {
      return FIELD_TYPE_LABELS[type] || type;
    };

    const needsLength = (fieldType: string | null | undefined): boolean => {
      return FIELD_TYPES_WITH_LENGTH_ONLY.includes(
        (fieldType || "").toUpperCase(),
      );
    };

    const needsPrecision = (fieldType: string | null | undefined): boolean => {
      return FIELD_TYPES_WITH_PRECISION_AND_SCALE.includes(
        (fieldType || "").toUpperCase(),
      );
    };

    const needsScale = (fieldType: string | null | undefined): boolean => {
      return FIELD_TYPES_WITH_PRECISION_AND_SCALE.includes(
        (fieldType || "").toUpperCase(),
      );
    };

    onMounted(async () => {
      await loadTree();
      try {
        const dsRes = await dataSourceService().retrieve();
        dataSources.value = dsRes.data || [];
      } catch (err) {
        console.warn("加载数据源列表失败", err);
      }
      const modelId = route.query.modelId;
      if (modelId) {
        const findNode = (nodes: TreeNode[], id: string): TreeNode | null => {
          for (const node of nodes) {
            if (node.type === "model" && node.id === id) {
              return node;
            }
            if (node.children) {
              const found = findNode(node.children, id);
              if (found) return found;
            }
          }
          return null;
        };
        const targetNode = findNode(treeData.value, String(modelId));
        if (targetNode) {
          await nextTick();
          handleNodeClick(targetNode);
          (treeRef.value as any)?.setCurrentKey(targetNode.id);
        }
      }
    });

    return {
      treeData,
      treeProps,
      treeRef,
      selectedModel,
      modelFields,
      fieldsLoading,
      activeDetailTab,
      dimensionRoleList,
      dimensionRolesLoading,
      dimensionRolesSaving,
      addDimensionRole,
      removeDimensionRole,
      moveDimensionRole,
      saveDimensionRoles,
      isDegenerateDimensionModel,
      dimensionKindLabel,
      directoryDialogVisible,
      directoryDialogTitle,
      directoryForm,
      editingDirectoryId,
      deleteDialogVisible,
      deleteMessage,
      materializeDialogVisible,
      materializeLoading,
      dataSources,
      materializeSchemas,
      materializeForm,
      materializeFields,
      materializeTableExists,
      materializeDDLPreview,
      materializeDDLPreviewError,
      materializeDDLPreviewLoading,
      materializePhysicalTypes,
      materializeGenerateData,
      materializeDataStart,
      materializeDataEnd,
      activeMaterializeTab,
      materializeOptionDefs,
      materializeDbOptions,
      hasAdvancedOptions,
      hasCustomizedAdvancedOptions,
      materializeOptionGroups,
      isMaterializeOptionVisible,
      getMaterializeFieldOptionValue,
      setMaterializeFieldOptionValue,
      isTimeDimensionModel,
      canMaterialize,
      modelTypeLabel,
      modelTypeTagType,
      needsMaterializeLength,
      needsMaterializePrecision,
      needsMaterializeScale,
      handleNodeClick,
      handleLineageModelSelect,
      showAddDirectoryDialog,
      showEditDirectoryDialog,
      saveDirectory,
      showAddModelDialog,
      canMoveDirectory,
      moveDirectory,
      handleDirectoryCommand,
      handleDeleteNode,
      prepareRemove,
      confirmDelete,
      openMaterializeDialog,
      onDataSourceChange,
      checkMaterializeTableExists,
      previewMaterializeDDL,
      confirmMaterialize,
      regenerateTimeData,
      getFieldTypeLabel,
      needsLength,
      needsPrecision,
      needsScale,
      getDataSourceName,
      getPhysicalTableName,
      ...dateFormat,
    };
  },
});
