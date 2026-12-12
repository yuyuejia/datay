package com.data.datafusion.service.quality;

import com.data.job.quality.QualityRuleType;
import java.util.Locale;

/**
 * 数据质量六维度。
 *
 * <p>每条质量规则在规则库中显式配置唯一维度，报告按配置维度计算通过率并绘制雷达图。
 * 预置规则已配置默认维度；未配置维度的历史规则按规则类型回退映射。</p>
 */
public enum QualityDimension {
    COMPLETENESS("COMPLETENESS", "完整性"),
    ACCURACY("ACCURACY", "准确性"),
    CONSISTENCY("CONSISTENCY", "一致性"),
    TIMELINESS("TIMELINESS", "时效性"),
    UNIQUENESS("UNIQUENESS", "唯一性"),
    VALIDITY("VALIDITY", "有效性");

    private final String code;

    private final String label;

    QualityDimension(String code, String label) {
        this.code = code;
        this.label = label;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    public static QualityDimension of(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("质量维度不能为空");
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        for (QualityDimension dimension : values()) {
            if (dimension.code.equals(normalized)) {
                return dimension;
            }
        }
        throw new IllegalArgumentException("不支持的质量维度: " + code);
    }

    /**
     * 按规则类型推导默认维度，用于预置规则或未配置维度的历史规则。
     *
     * <p>无法识别的自定义规则类型默认归入准确性，保证每条规则都能参与维度统计。</p>
     */
    public static QualityDimension fromRuleType(String ruleType) {
        if (ruleType == null || ruleType.isBlank()) {
            return ACCURACY;
        }
        try {
            QualityRuleType type = QualityRuleType.of(ruleType);
            return switch (type) {
                case ROW_COUNT_MIN, ROW_COUNT_RANGE, NOT_NULL -> COMPLETENESS;
                case RANGE, ENUM -> ACCURACY;
                case COMPOSITE_UNIQUE, CUSTOM_SQL -> CONSISTENCY;
                case FRESHNESS -> TIMELINESS;
                case UNIQUE -> UNIQUENESS;
                case REGEX, LENGTH -> VALIDITY;
            };
        } catch (IllegalArgumentException e) {
            return ACCURACY;
        }
    }
}
