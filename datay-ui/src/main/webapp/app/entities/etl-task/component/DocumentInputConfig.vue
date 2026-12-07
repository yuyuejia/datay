<template>
  <el-form name="documentInputForm" label-position="top">
    <el-form-item label="文件或目录" required>
      <el-input
        class="file-path-input"
        :model-value="formData.sourcePath"
        placeholder="点击选择文件管理中的文件或目录"
        readonly
        @click="openPicker"
      >
        <template v-if="formData.sourcePath" #suffix>
          <font-awesome-icon icon="times" class="file-clear" @click.stop="clearPath" />
        </template>
        <template #append>
          <el-button @click="openPicker">选择</el-button>
        </template>
      </el-input>
      <div class="path-hint">
        <el-tag size="small" :type="formData.pathKind === 'DIRECTORY' ? 'warning' : 'success'">
          {{ formData.pathKind === 'DIRECTORY' ? '目录' : '文件' }}
        </el-tag>
        <span class="form-text">
          {{
            formData.pathKind === 'DIRECTORY'
              ? '将读取该目录下所有 TXT / Markdown / HTML 文档'
              : '只读取选中的单个文档'
          }}
        </span>
      </div>
    </el-form-item>

    <el-form-item v-if="formData.pathKind === 'DIRECTORY'" label="递归读取子目录">
      <el-switch v-model="formData.recursive" />
    </el-form-item>

    <el-form-item v-if="formData.pathKind === 'DIRECTORY'" label="文件扩展名">
      <el-input v-model="formData.fileExtensions" placeholder=".txt,.log,.md,.markdown,.html,.htm" />
      <small class="form-text">逗号分隔；仅解析 TXT / Markdown / HTML，PDF / Word 会被跳过</small>
    </el-form-item>

    <el-form-item v-if="formData.pathKind === 'DIRECTORY'" label="最大文件数">
      <el-input-number v-model="formData.maxFiles" :min="1" :max="100000" :step="1" />
    </el-form-item>

    <el-form-item label="文档格式">
      <el-select v-model="formData.format" placeholder="AUTO">
        <el-option value="AUTO" label="AUTO - 按扩展名识别" />
        <el-option value="TEXT" label="TEXT - 纯文本" />
        <el-option value="MARKDOWN" label="MARKDOWN - Markdown" />
        <el-option value="HTML" label="HTML - HTML" />
      </el-select>
    </el-form-item>

    <div class="form-row">
      <el-form-item label="文件编码">
        <el-input v-model="formData.encoding" placeholder="UTF-8" />
      </el-form-item>
      <el-form-item label="单文件大小上限（MB）">
        <el-input-number v-model="formData.maxSizeMb" :min="1" :max="1024" :step="1" />
      </el-form-item>
    </div>

    <el-form-item label="文档ID">
      <el-input v-model="formData.docId" placeholder="留空时使用文件路径；目录模式会忽略此配置" />
    </el-form-item>

    <el-form-item label="文档标题">
      <el-input v-model="formData.title" placeholder="留空时从 HTML/Markdown 或文件名提取；目录模式会忽略此配置" />
    </el-form-item>

    <el-collapse class="advanced-collapse">
      <el-collapse-item title="输出字段名" name="fields">
        <div class="form-row">
          <el-form-item label="正文字段">
            <el-input v-model="formData.contentField" placeholder="content" />
          </el-form-item>
          <el-form-item label="文档ID字段">
            <el-input v-model="formData.docIdField" placeholder="doc_id" />
          </el-form-item>
        </div>
        <div class="form-row">
          <el-form-item label="标题字段">
            <el-input v-model="formData.titleField" placeholder="title" />
          </el-form-item>
          <el-form-item label="来源字段">
            <el-input v-model="formData.sourceField" placeholder="source" />
          </el-form-item>
        </div>
        <el-form-item label="MIME类型字段">
          <el-input v-model="formData.mimeTypeField" placeholder="mime_type" />
        </el-form-item>
      </el-collapse-item>
    </el-collapse>

    <app-modal v-model="showPicker" title="选择文件或目录" size="lg">
      <div class="picker-breadcrumb">
        <span class="crumb-item" :class="{ active: !picker.currentPath }" @click="navigatePicker('')">根目录</span>
        <template v-for="(seg, idx) in pickerSegments" :key="idx">
          <span class="crumb-sep">/</span>
          <span class="crumb-item" :class="{ active: idx === pickerSegments.length - 1 }" @click="navigatePicker(seg.path)">{{
            seg.name
          }}</span>
        </template>
      </div>

      <div v-if="picker.loading" class="picker-loading"><font-awesome-icon icon="spinner" spin class="mr-1" />加载中...</div>
      <div v-else-if="picker.files.length === 0" class="picker-empty">当前目录为空</div>

      <el-table v-else :data="picker.files" style="width: 100%" height="420" highlight-current-row @row-click="handlePickerRowClick">
        <el-table-column label="名称" min-width="280">
          <template #default="scope">
            <div class="picker-name">
              <font-awesome-icon
                :icon="scope.row.isDirectory ? 'folder' : fileIcon(scope.row.name)"
                :class="scope.row.isDirectory ? 'text-warning' : 'text-muted'"
                class="mr-2"
              />
              <span>{{ scope.row.name }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="120" align="center">
          <template #default="scope">
            <el-tag v-if="scope.row.isDirectory" type="warning" size="small">目录</el-tag>
            <el-tag v-else-if="isSupportedFile(scope.row.name)" type="success" size="small">{{ extLabel(scope.row.name) }}</el-tag>
            <el-tag v-else type="info" size="small">{{ extLabel(scope.row.name) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="大小" width="120" align="center">
          <template #default="scope">{{ scope.row.isDirectory ? '-' : formatSize(scope.row.size) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="190" align="center">
          <template #default="scope">
            <template v-if="scope.row.isDirectory">
              <el-button size="small" type="primary" link @click.stop="navigatePicker(scope.row.path)">进入</el-button>
              <el-button size="small" type="primary" link @click.stop="selectDirectory(scope.row.path)">选择目录</el-button>
            </template>
            <el-button
              v-else-if="isSupportedFile(scope.row.name)"
              size="small"
              type="primary"
              link
              @click.stop="selectFile(scope.row)"
              >选择文件</el-button
            >
            <span v-else class="picker-disabled">不支持</span>
          </template>
        </el-table-column>
      </el-table>

      <template #modal-footer>
        <div class="picker-footer">
          <el-button @click="selectDirectory(picker.currentPath)" :disabled="!picker.currentPath">选择当前目录</el-button>
          <div>
            <el-button @click="showPicker = false">取消</el-button>
            <el-button type="primary" :disabled="!picker.selectedFile" @click="confirmPickFile">确认选择</el-button>
          </div>
        </div>
      </template>
    </app-modal>
  </el-form>
</template>

<script setup>
import { computed, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import FileManagementService from '@/entities/file-management/file-management.service';

const props = defineProps({ node: Object });
const emits = defineEmits(['save']);

const fileService = new FileManagementService();
const SUPPORTED_EXTS = ['.txt', '.md', '.markdown', '.html', '.htm'];

const config = props.node?.data?.config || {};
const formData = reactive({
  sourcePath: config.sourcePath || config.source || '',
  pathKind: config.pathKind || 'FILE',
  recursive: config.recursive !== false,
  fileExtensions: config.fileExtensions || '.txt,.log,.md,.markdown,.html,.htm',
  maxFiles: config.maxFiles || 1000,
  format: config.format || 'AUTO',
  encoding: config.encoding || 'UTF-8',
  maxSizeMb: config.maxSizeMb || 20,
  docId: config.docId || '',
  title: config.title || '',
  contentField: config.contentField || 'content',
  docIdField: config.docIdField || 'doc_id',
  titleField: config.titleField || 'title',
  sourceField: config.sourceField || 'source',
  mimeTypeField: config.mimeTypeField || 'mime_type',
});

const showPicker = ref(false);
const picker = reactive({
  currentPath: '',
  files: [],
  loading: false,
  selectedFile: null,
});

const pickerSegments = computed(() => {
  const segments = [];
  let acc = '';
  for (const part of picker.currentPath.split('/').filter(Boolean)) {
    acc = acc ? `${acc}/${part}` : part;
    segments.push({ name: part, path: acc });
  }
  return segments;
});

function isSupportedFile(name) {
  const lower = (name || '').toLowerCase();
  return SUPPORTED_EXTS.some(ext => lower.endsWith(ext));
}

function extLabel(name) {
  const lower = (name || '').toLowerCase();
  if (lower.endsWith('.md') || lower.endsWith('.markdown')) return 'Markdown';
  if (lower.endsWith('.html') || lower.endsWith('.htm')) return 'HTML';
  if (lower.endsWith('.txt')) return 'TXT';
  const dot = lower.lastIndexOf('.');
  return dot >= 0 ? lower.substring(dot + 1).toUpperCase() : '文件';
}

function fileIcon(name) {
  const lower = (name || '').toLowerCase();
  if (lower.endsWith('.md') || lower.endsWith('.markdown')) return 'file-alt';
  if (lower.endsWith('.html') || lower.endsWith('.htm')) return 'file-code';
  return 'file';
}

function formatSize(bytes) {
  if (bytes == null) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function extractDir(path, kind) {
  if (!path) return '';
  if (kind === 'DIRECTORY') return path;
  const index = path.lastIndexOf('/');
  return index >= 0 ? path.substring(0, index) : '';
}

async function openPicker() {
  picker.currentPath = extractDir(formData.sourcePath, formData.pathKind);
  picker.selectedFile = null;
  showPicker.value = true;
  await loadPickerDir();
}

async function loadPickerDir() {
  picker.loading = true;
  try {
    picker.files = (await fileService.list(picker.currentPath)) || [];
  } catch (e) {
    ElMessage.error('读取文件目录失败');
    picker.files = [];
  } finally {
    picker.loading = false;
  }
}

async function navigatePicker(path) {
  picker.currentPath = path || '';
  picker.selectedFile = null;
  await loadPickerDir();
}

function handlePickerRowClick(row) {
  if (row.isDirectory) {
    navigatePicker(row.path);
  } else if (isSupportedFile(row.name)) {
    picker.selectedFile = row;
  }
}

function selectFile(row) {
  picker.selectedFile = row;
  confirmPickFile();
}

function selectDirectory(path) {
  formData.sourcePath = path || '';
  formData.pathKind = 'DIRECTORY';
  showPicker.value = false;
}

function confirmPickFile() {
  if (!picker.selectedFile) return;
  formData.sourcePath = picker.selectedFile.path;
  formData.pathKind = 'FILE';
  if (!formData.format || formData.format === 'AUTO') {
    formData.format = 'AUTO';
  }
  showPicker.value = false;
}

function clearPath() {
  formData.sourcePath = '';
  formData.pathKind = 'FILE';
}

function saveConfig() {
  if (!formData.sourcePath) {
    ElMessage.error('请选择文件或目录');
    return;
  }
  if (formData.pathKind === 'DIRECTORY') {
    formData.docId = '';
    formData.title = '';
  }
  emits('save', { ...formData });
}

defineExpose({ saveConfig });
</script>

<style scoped>
.file-path-input {
  width: 100%;
  cursor: pointer;
}
.file-clear {
  cursor: pointer;
  color: var(--el-text-color-secondary);
}
.path-hint {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
}
.form-row {
  display: flex;
  gap: 16px;
}
.form-row > * {
  flex: 1;
}
.advanced-collapse {
  margin-top: 8px;
}
.picker-breadcrumb {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  margin-bottom: 12px;
  font-size: 13px;
}
.crumb-item {
  cursor: pointer;
  color: var(--el-color-primary);
}
.crumb-item.active {
  color: var(--el-text-color-primary);
  font-weight: 600;
  cursor: default;
}
.crumb-sep {
  color: var(--el-text-color-secondary);
}
.picker-name {
  display: flex;
  align-items: center;
}
.picker-loading,
.picker-empty {
  padding: 40px 0;
  text-align: center;
  color: var(--el-text-color-secondary);
}
.picker-disabled {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.picker-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}
</style>
