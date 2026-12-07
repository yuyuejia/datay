package com.data.ai.embedding;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本向量化客户端。
 *
 * <p>索引与查询必须使用同一模型和维度，否则向量空间不一致。
 */
public interface EmbeddingClient {

    /** 提供方标识。 */
    String provider();

    /** 向量维度；未知时返回 0。 */
    int dimensions();

    /** 当前客户端是否可用。 */
    boolean available();

    /** 将单段文本向量化。 */
    float[] embed(String text);

    /** 批量向量化。 */
    default List<float[]> embedAll(List<String> texts) {
        List<float[]> vectors = new ArrayList<>();
        if (texts == null) {
            return vectors;
        }
        for (String text : texts) {
            vectors.add(embed(text));
        }
        return vectors;
    }
}
