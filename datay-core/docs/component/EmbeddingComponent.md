# EmbeddingComponent 组件配置文档

## 组件概述

`EmbeddingComponent` 按批调用 OpenAI 兼容的 `/embeddings` 接口，将文本字段转换为向量字段，并携带模型与维度信息，供 `MilvusOutput` 自动建集合和写入使用。

连接参数（地址、API Key、模型、超时、重试）统一从「服务配置 · 向量化」读取，由平台在生成任务时注入，避免在任务 JSON 中暴露密钥。

## 输出记录

上游记录的文本字段会被替换为/新增一个向量字段：

```json
{
  "doc_id": "milvus-guide",
  "chunk_id": "8f14e45fceea167a5a36dedd4bea2543",
  "content": "Milvus 是一个向量数据库...",
  "embedding": [0.0123, -0.0456, 0.0789]
}
```

同时 FlowFile 会写入：

| 属性 | 说明 |
| --- | --- |
| `_embedding_dimension` | 向量维度 |
| `_embedding_model` | Embedding 模型名 |
| `_embedding_provider` | 提供方标识 |

## 配置参数

### 基础配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `textField` | String | 是 | `content` | 待向量化文本字段 |
| `outputField` | String | 是 | `embedding` | 向量字段名，需与 Milvus collection 的向量字段一致 |

### 向量化配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `batchSize` | Integer | 否 | `64` | 单次 Embedding 请求的最大文本条数 |
| `normalize` | Boolean | 否 | `false` | 是否对向量做 L2 归一化 |
| `skipEmpty` | Boolean | 否 | `true` | 空文本记录是否跳过 |

## 服务配置 · 向量化

在「服务配置 · 向量化」中配置：

| 参数 | 说明 |
| --- | --- |
| API 地址 | OpenAI 兼容接口根地址，例如 `https://api.openai.com/v1` |
| API Key | 留空时回退大模型配置；本地 Ollama 可留空 |
| Embedding 模型 | 例如 `text-embedding-3-small`、`text-embedding-v3`、`bge-m3` |
| 向量维度 | 已知模型维度时填写，便于提前校验；`0` 表示按首次响应自动识别 |
| 请求超时 / 单批条数 / 重试次数 / 重试间隔 | 批量与稳定性配置 |

> DeepSeek 默认不提供 `/embeddings` 接口。如果 Chat 使用 DeepSeek，需要单独配置 OpenAI、通义千问、智谱或 Ollama 等 Embedding 服务。

## 使用示例

```json
{
  ".name": "EmbeddingComponent",
  ".id": "n3",
  "textField": "content",
  "outputField": "embedding",
  "batchSize": 64,
  "normalize": false,
  "skipEmpty": true
}
```

## 注意事项

- 向量维度必须与目标 Milvus collection 的向量字段维度一致。
- 组件会按 `batchSize` 自动分批；失败时按服务配置的重试次数和间隔重试。
- 空文本默认跳过，避免写入空向量。
- 调试模式下只处理前 3 条记录，避免产生不必要的模型费用。
