package com.data.datafusion.config;

import com.data.duckdb.DuckDbExtensions;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * DuckDB 扩展离线包配置。
 *
 * <p>只负责把配置传给 {@link DuckDbExtensions}，不会主动安装或加载任何扩展。
 * 扩展仍在真正使用时按需安装：优先使用本地离线包，本地不存在时再联网下载。</p>
 */
@Component
@ConfigurationProperties(prefix = "datay.duckdb.extensions")
public class DuckDbExtensionProperties {

    private static final Logger LOG = LoggerFactory.getLogger(DuckDbExtensionProperties.class);

    /** 离线包根目录，默认工作目录下的 duckdb-extensions。 */
    private String dir = "duckdb-extensions";

    /** 本地离线包不存在时是否允许联网安装。 */
    private boolean fallbackRemote = true;

    @PostConstruct
    public void init() {
        DuckDbExtensions.configure(dir, fallbackRemote);
        LOG.info("DuckDB 扩展离线包目录: {}, 本地缺失时联网安装: {}", dir, fallbackRemote);
    }

    public String getDir() {
        return dir;
    }

    public void setDir(String dir) {
        this.dir = dir;
    }

    public boolean isFallbackRemote() {
        return fallbackRemote;
    }

    public void setFallbackRemote(boolean fallbackRemote) {
        this.fallbackRemote = fallbackRemote;
    }
}
