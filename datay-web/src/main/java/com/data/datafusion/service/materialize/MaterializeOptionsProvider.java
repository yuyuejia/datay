package com.data.datafusion.service.materialize;

import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.metadata.TableMeta;

import java.util.List;
import java.util.Map;

/**
 * 数据库特定的模型物化配置提供者。
 *
 * <p>新增数据库支持时只需实现该接口并注册为 Spring Bean，前端会自动渲染配置表单。</p>
 */
public interface MaterializeOptionsProvider {

    /** 对应 {@code DBUtils.getDBType} 返回的小写数据库类型。 */
    String dbType();

    /** 配置项定义，按展示顺序返回。 */
    List<MaterializeOptionDTO> describe();

    /** 把前端提交的配置写入目标表元数据，由对应方言在生成 DDL 时解释。 */
    void apply(TableMeta tableMeta, Map<String, String> options);
}
