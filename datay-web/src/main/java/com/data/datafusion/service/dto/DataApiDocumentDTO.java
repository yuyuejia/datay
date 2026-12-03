package com.data.datafusion.service.dto;

import java.util.List;

/**
 * 数据服务的对外接口文档模型。
 *
 * <p>文档只根据服务配置与数据源元数据推导，不执行服务自身的查询，避免导出文档时产生业务副作用。</p>
 */
public record DataApiDocumentDTO(
    String name,
    String code,
    String description,
    String status,
    String sourceType,
    String datasetType,
    String baseUrl,
    List<Parameter> parameters,
    List<Field> responseFields,
    List<ErrorCode> errorCodes,
    List<Example> examples,
    String responseNote
) {
    /**
     * 请求参数。
     *
     * @param name        参数名
     * @param location    参数位置，目前为 query
     * @param type        参数类型（展示用，保留数据库原始类型）
     * @param required    是否必填
     * @param description 参数说明
     * @param example     示例值
     */
    public record Parameter(String name, String location, String type, boolean required, String description, String example) {}

    /**
     * 返回字段。
     *
     * @param name        字段名
     * @param type        字段类型
     * @param description 字段说明
     */
    public record Field(String name, String type, String description) {}

    /**
     * 错误码说明。
     *
     * @param code    错误码
     * @param meaning 含义
     */
    public record ErrorCode(int code, String meaning) {}

    /**
     * 调用示例。
     *
     * @param title    示例标题
     * @param language 代码语言
     * @param content  示例内容
     */
    public record Example(String title, String language, String content) {}
}
