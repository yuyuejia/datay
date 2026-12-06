package com.data.datafusion.extension;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明某个接口或方法需要指定特性码。
 *
 * <p>未启用对应特性时，该注解由默认 {@code FeatureGate} 统一处理；
 * 启用授权校验的构建由 License 驱动的 {@code FeatureGate} 做服务端校验。前端隐藏按钮不能替代该校验。</p>
 */
@Target({ ElementType.TYPE, ElementType.METHOD })
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresFeature {

    /** 特性码，例如 {@code security.sso}。 */
    String value();
}
