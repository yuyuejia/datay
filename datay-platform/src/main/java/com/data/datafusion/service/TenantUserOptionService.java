package com.data.datafusion.service;

import com.data.datafusion.domain.User;
import com.data.datafusion.repository.UserRepository;
import com.data.datafusion.security.CurrentTenantResolver;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.service.dto.TenantUserOptionDTO;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 当前租户用户候选，用于资产负责人、数据责任人等人员选择。
 */
@Service
public class TenantUserOptionService {

    private static final int MAX_USERS = 500;

    private final UserRepository userRepository;

    private final CurrentTenantResolver currentTenantResolver;

    public TenantUserOptionService(UserRepository userRepository, CurrentTenantResolver currentTenantResolver) {
        this.userRepository = userRepository;
        this.currentTenantResolver = currentTenantResolver;
    }

    @Transactional(readOnly = true)
    public List<TenantUserOptionDTO> listCurrentTenantUsers() {
        Long tenantId = SecurityUtils.getCurrentTenantId().orElse(null);
        if (tenantId == null) {
            return List.of();
        }
        PageRequest pageable = PageRequest.of(0, MAX_USERS, Sort.by(Sort.Direction.ASC, "login"));
        // 社区版为单租户模式，历史用户可能没有 jhi_user_tenant 成员关系；
        // 此时取全部启用用户，避免新建用户无法出现在负责人/责任人下拉中。
        List<User> users = currentTenantResolver.supportsMultipleTenants()
            ? userRepository.findAllByTenantId(tenantId, pageable).getContent()
            : userRepository.findAllByIdNotNullAndActivatedIsTrue(pageable).getContent();
        return users
            .stream()
            .filter(User::isActivated)
            .map(user -> {
                String displayName = trimToNull((nullToEmpty(user.getFirstName()) + " " + nullToEmpty(user.getLastName())).trim());
                return new TenantUserOptionDTO(
                    user.getLogin(),
                    user.getFirstName(),
                    user.getLastName(),
                    displayName == null ? user.getLogin() : displayName
                );
            })
            .toList();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
