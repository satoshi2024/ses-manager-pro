package com.ses.service;

import com.ses.dto.dashboard.SetupChecklistItemDto;
import com.ses.mapper.SetupChecklistMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.impl.ExpenseRequestApprovalAdapter;
import com.ses.service.leave.LeaveApprovalAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * 運用を始める前に要る設定の不足を、管理者へ一覧で知らせる（#1602）。
 * 足りない設定は、利用者が入力・申請した時に初めて分かっていた（#1589・#1597・#1601 と同型）。
 */
@Service
@RequiredArgsConstructor
public class SetupChecklistService {

    private final SetupChecklistMapper mapper;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<SetupChecklistItemDto> list() {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        LocalDate today = LocalDate.now(clock);
        long organizations = mapper.countOrganizations(today);
        long withoutLegalEntity = mapper.countOrganizationsWithoutLegalEntity(today);
        long withoutCalendar = mapper.countOrganizationsWithoutCalendar(today);
        return List.of(
                new SetupChecklistItemDto("legalEntity", organizations > 0 && withoutLegalEntity == 0,
                        withoutLegalEntity, "/organization", false),
                counted("affiliation", mapper.countStaffWithoutOrganization(tenantId, today), "/organization"),
                counted("employeeLink", mapper.countUnlinkedEmployeeAccounts(tenantId), "/user/list"),
                new SetupChecklistItemDto("calendar", organizations > 0 && withoutCalendar == 0,
                        withoutCalendar, "/work-calendar", false),
                present("expenseRoute", mapper.countApprovalRoutes(tenantId,
                        ExpenseRequestApprovalAdapter.REQUEST_TYPE, today), "/approval/routes", false),
                present("leaveRoute", mapper.countApprovalRoutes(tenantId,
                        LeaveApprovalAdapter.REQUEST_TYPE, today), "/approval/routes", false),
                present("lifecycleTemplate", mapper.countLifecycleTemplates("JOIN", today),
                        "/lifecycle/templates", false),
                // 入社直後などまだ付与の対象でない人も含むため、これだけでは「未完了」として残さない。
                optional("paidLeave", mapper.countEmployeesWithoutPaidLeave(tenantId), "/leave"),
                present("payroll", mapper.countPayrollConnections(), "/payroll", true));
    }

    private static SetupChecklistItemDto counted(String key, long missing, String link) {
        return new SetupChecklistItemDto(key, missing == 0, missing, link, false);
    }

    private static SetupChecklistItemDto optional(String key, long missing, String link) {
        return new SetupChecklistItemDto(key, missing == 0, missing, link, true);
    }

    private static SetupChecklistItemDto present(String key, long count, String link, boolean optional) {
        return new SetupChecklistItemDto(key, count > 0, 0, link, optional);
    }
}
