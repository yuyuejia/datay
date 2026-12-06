package com.data.datafusion.config;

import com.data.datafusion.extension.FeatureGate;
import com.data.datafusion.module.CommunityFeatureGate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 默认 FeatureGate 配置。
 *
 * <p>外部模块可注册一个 {@code @Primary FeatureGate} 覆盖本 Bean；两个 Bean 同时存在时，
 * 注入点使用外部实现。默认实现始终只放行 {@code community.*} 命名空间。</p>
 */
@Configuration
public class FeatureConfiguration {

    @Bean
    public FeatureGate communityFeatureGate() {
        return new CommunityFeatureGate();
    }
}
