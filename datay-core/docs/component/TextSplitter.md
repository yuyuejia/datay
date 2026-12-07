# TextSplitter 组件配置文档

## 组件概述

`TextSplitter` 把上游每行文本切分为多个 chunk，每个 chunk 输出一行，并生成确定性的 `chunk_id`、`chunk_index`、`chunk_total` 与 `content_hash`，便于下游 Embedding 与 Milvus UPSERT。

支持三种策略：

- `RECURSIVE`：按分隔符递归切分，再按 `chunkSize` 合并（默认）
- `FIXED`：按固定字符窗口切分
- `MARKDOWN`：先按 Markdown 标题分节，再递归切分，标题会带入每个 chunk

## 输出记录

```json
{
  "doc_id": "milvus-guide",
  "chunk_id": "8f14e45fceea167a5a36dedd4bea2543",
  "chunk_index": 0,
  "chunk_total": 6,
  "content_hash": "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9",
  "content": "Milvus 是一个向量数据库...",
  "source": "/data/docs/milvus-guide.md",
  "title": "Milvus 指南"
}
```

上游的其它字段会自动复制到每个 chunk，便于保留 `source`、`title` 等元数据。

## 配置参数

### 基础配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `textField` | String | 是 | `content` | 待切分文本字段 |
| `outputField` | String | 是 | `content` | chunk 文本字段；与文本字段相同时直接替换 |

### 切分配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `strategy` | String | 否 | `RECURSIVE` | `RECURSIVE` / `FIXED` / `MARKDOWN` |
| `chunkSize` | Integer | 否 | `800` | 每个 chunk 最大字符数 |
| `chunkOverlap` | Integer | 否 | `100` | 相邻 chunk 重叠字符数，必须小于 `chunkSize` |
| `minChunkSize` | Integer | 否 | `0` | 小于该长度的尾块合并到上一块 |

### 高级配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `separators` | String | 否 | 见下方 | 递归分隔符，使用 `|` 分隔，支持 `\n`、`\t` 转义 |
| `keepSourceField` | Boolean | 否 | `false` | 文本字段与输出字段不同时，是否保留原始全文字段 |
| `trim` | Boolean | 否 | `true` | 去除 chunk 首尾空白 |
| `skipEmpty` | Boolean | 否 | `true` | 跳过空 chunk |

默认分隔符：

```text
\n\n|\n|。|！|？|.|!|?|;|；|，|,| 
```

### 标识与元数据

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `docIdField` | String | 否 | `doc_id` | 文档 ID 字段；缺失时依次回退 `source` / `id` / `title` / 内容哈希 |
| `chunkIdField` | String | 否 | `chunk_id` | 分块 ID 字段 |
| `chunkIndexField` | String | 否 | `chunk_index` | 分块序号字段 |
| `chunkIdType` | String | 否 | `STRING` | `STRING`（32 位十六进制）/ `INT64`（非负长整型） |
| `chunkIdStrategy` | String | 否 | `DOC_INDEX` | `DOC_INDEX` / `CONTENT` |

`chunkIdStrategy` 说明：

- `DOC_INDEX`：`hash(doc_id + chunk_index)`，适合同一文档内容更新时复用一个位置
- `CONTENT`：`hash(doc_id + chunk_index + content)`，对相同内容幂等，内容变化时会生成新 ID

## 使用示例

```json
{
  ".name": "TextSplitter",
  ".id": "n2",
  "textField": "content",
  "outputField": "content",
  "strategy": "RECURSIVE",
  "chunkSize": 800,
  "chunkOverlap": 100,
  "chunkIdType": "STRING",
  "chunkIdStrategy": "DOC_INDEX"
}
```

## 注意事项

- 中文和英文都按字符数计算，不依赖模型 tokenizer。
- `chunkOverlap` 必须小于 `chunkSize`，否则组件会自动收敛到 `chunkSize - 1`。
- 如需 Milvus `UPSERT`，请将 `chunkIdField` 作为 collection 主键，并保持类型一致。
- 文档内容更新时，旧的多余 chunk 不会被自动删除；后续可通过 `MilvusDelete`（规划中）按 `doc_id` 清理。
