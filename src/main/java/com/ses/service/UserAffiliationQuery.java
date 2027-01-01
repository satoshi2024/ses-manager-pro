package com.ses.service;

import com.ses.dto.user.SysUserListDto;
import com.ses.dto.user.UserAffiliationRow;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 利用者一覧の行に、今日有効な所属組織と、紐付いた要員の氏名を付ける（#1601）。1ページ分を2回の検索で取る。 */
@Service
@RequiredArgsConstructor
public class UserAffiliationQuery {

    /** 所属が無いと、顧客・案件・契約などを新規登録できないロール（初期設定のチェックリストと同じ）。 */
    static final Set<String> STAFF_ROLES = Set.of("営業", "HR", "マネージャー");

    private final UserOrganizationMapper userOrganizationMapper;
    private final EngineerAccountLinkMapper engineerAccountLinkMapper;
    private final Clock clock;

    @Transactional(readOnly = true)
    public void fill(List<SysUserListDto> users) {
        if (users.isEmpty()) {
            return;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<Long> ids = users.stream().map(SysUserListDto::getId).toList();
        Map<Long, List<String>> organizations = new HashMap<>();
        for (UserAffiliationRow row : userOrganizationMapper.selectCurrentOrganizationNames(
                tenantId, ids, LocalDate.now(clock))) {
            organizations.computeIfAbsent(row.getUserId(), key -> new ArrayList<>()).add(row.getName());
        }
        Map<Long, String> engineers = new HashMap<>();
        engineerAccountLinkMapper.selectLinkedEngineerNames(ids, tenantId)
                .forEach(row -> engineers.put(row.getUserId(), row.getName()));
        for (SysUserListDto user : users) {
            List<String> names = organizations.getOrDefault(user.getId(), List.of());
            user.setOrganizationNames(names);
            user.setOrganizationMissing(STAFF_ROLES.contains(user.getRole()) && names.isEmpty());
            if ("要員".equals(user.getRole())) {
                user.setEngineerName(engineers.get(user.getId()));
            }
        }
    }
}
