package com.data.datafusion.extension;

/**
 * DataY 版本标识。
 *
 * <p>默认构建固定为 {@link #COMMUNITY}；扩展模块可在运行时声明其他版本。
 * 平台代码不得根据该枚举隐藏已有能力，仅用于模块装配与诊断。</p>
 */
public enum Edition {
    COMMUNITY,
    ENTERPRISE
}
