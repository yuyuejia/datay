# DocumentInput 组件配置文档

## 组件概述

`DocumentInput` 从**文件管理**读取文件或目录，解析为统一的文本记录，供 `TextSplitter`、`EmbeddingComponent` 和 `MilvusOutput` 使用。

- 选择**文件**：只读取该文档
- 选择**目录**：递归读取目录下所有受支持的文档（每个文档输出一个 FlowFile）

首期支持：

- 纯文本（`.txt` / `.log`）
- Markdown（`.md` / `.markdown`）
- HTML（`.html` / `.htm`，自动提取正文并去除 script/style）

PDF / Word 解析在后续阶段扩展。

## 输出记录

每个文档输出一行记录：

```json
{
  "doc_id": "docs/milvus-guide.md",
  "title": "Milvus 指南",
  "source": "docs/milvus-guide.md",
  "content": "# Milvus 指南\n\n正文...",
  "mime_type": "text/markdown; charset=utf-8"
}
```

| 字段 | 说明 |
| --- | --- |
| `doc_id` | 默认使用文件管理相对路径；单文件模式可通过 `docId` 覆盖 |
| `title` | HTML 读取 `<title>` / `<h1>`，Markdown 读取第一个一级标题，其它使用文件名 |
| `source` | 文件管理相对路径 |
| `content` | 解析后的正文 |
| `mime_type` | 文档 MIME 类型 |

## 配置参数

### 基础配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `sourcePath` | String | 是 | - | 文件管理相对路径（文件或目录） |
| `pathKind` | String | 否 | `FILE` | `FILE` / `DIRECTORY`；由文件/目录选择器自动写入 |
| `recursive` | Boolean | 否 | `true` | 目录模式是否递归读取子目录 |
| `fileExtensions` | String | 否 | `.txt,.log,.md,.markdown,.html,.htm` | 目录模式下参与读取的扩展名，逗号分隔 |
| `maxFiles` | Integer | 否 | `1000` | 目录模式单次最多读取的文件数 |
| `format` | String | 否 | `AUTO` | `AUTO` / `TEXT` / `MARKDOWN` / `HTML` |

> 文件管理路径由平台在生成任务时自动补成 `tenants/{租户}/...` 的物理路径，任务 JSON 中只保存相对路径。
> `fileExtensions` 只能缩小读取范围；首期仅解析 TXT / Markdown / HTML，填写 `.pdf` / `.docx` 也不会解析。

### 高级配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `encoding` | String | 否 | `UTF-8` | 文件编码 |
| `maxSizeMb` | Integer | 否 | `20` | 单个文件最大大小 |

### 输出配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `docId` | String | 否 | - | 单文件模式显式指定文档 ID；目录模式忽略 |
| `title` | String | 否 | - | 单文件模式显式指定标题；目录模式忽略 |
| `contentField` | String | 否 | `content` | 正文字段名 |
| `docIdField` | String | 否 | `doc_id` | 文档 ID 字段名 |
| `titleField` | String | 否 | `title` | 标题字段名 |
| `sourceField` | String | 否 | `source` | 来源字段名 |
| `mimeTypeField` | String | 否 | `mime_type` | MIME 类型字段名 |

## 使用示例

### 选择单个文件

```json
{
  ".name": "DocumentInput",
  ".id": "n1",
  "sourcePath": "docs/milvus-guide.md",
  "pathKind": "FILE",
  "format": "AUTO",
  "docId": "milvus-guide",
  "title": "Milvus 指南"
}
```

### 选择目录并递归读取

```json
{
  ".name": "DocumentInput",
  ".id": "n1",
  "sourcePath": "docs",
  "pathKind": "DIRECTORY",
  "recursive": true,
  "fileExtensions": ".txt,.log,.md,.markdown,.html,.htm",
  "maxFiles": 1000,
  "format": "AUTO"
}
```

目录模式会读取 `docs/guide.md`、`docs/notes.txt`、`docs/sub/faq.md` 等所有匹配扩展名的文档，未匹配的文件（如 PDF / Word）会被跳过。

## 注意事项

- 文件管理支持本地存储与 MinIO，具体后端由「服务配置 · 文件存储」决定。
- 目录模式默认递归读取；可通过 `recursive=false` 只读取当前目录。
- 单文件超过 `maxSizeMb` 会直接失败；目录模式会逐个文件校验。
- HTML 会移除 `script`、`style`、`noscript`、`iframe`、`svg`、`canvas` 等非正文内容。
- PDF / Word 解析尚未支持，目录中这类文件会被跳过。
