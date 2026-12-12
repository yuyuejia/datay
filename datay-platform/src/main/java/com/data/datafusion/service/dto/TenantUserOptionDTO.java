package com.data.datafusion.service.dto;

/**
 * 当前租户下的可选用户。
 */
public record TenantUserOptionDTO(String login, String firstName, String lastName, String displayName) {}
