package com.data.datafusion.security;

/**
 * Constants for Spring Security authorities.
 */
public final class AuthoritiesConstants {

    public static final String ADMIN = "ROLE_ADMIN";

    public static final String TENANT_ADMIN = "ROLE_TENANT_ADMIN";

    /** 资产目录编辑权限：维护业务目录、挂载关系与资产管理属性。 */
    public static final String ASSET_CATALOG_EDITOR = "ROLE_ASSET_CATALOG_EDITOR";

    /** 数据质量工单管理权限：可对任意工单派单、复核与关闭。 */
    public static final String DATA_QUALITY_MANAGER = "ROLE_DATA_QUALITY_MANAGER";

    public static final String USER = "ROLE_USER";

    public static final String ANONYMOUS = "ROLE_ANONYMOUS";

    private AuthoritiesConstants() {}
}
