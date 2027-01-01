package com.ses.service;

import com.ses.dto.dashboard.SetupChecklistItemDto;
import com.ses.mapper.SetupChecklistMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.portal.PortalMailService;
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

    private static final String ISSUER_PROFILE = "/system-config/issuer-profile";

    private final SetupChecklistMapper mapper;
    private final Clock clock;
    private final PortalMailService portalMailService;

    @Transactional(readOnly = true)
    public List<SetupChecklistItemDto> list() {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        LocalDate today = LocalDate.now(clock);
        long organizations = mapper.countOrganizations(today);
        long withoutLegalEntity = mapper.countOrganizationsWithoutLegalEntity(today);
        long withoutCalendar = mapper.countOrganizationsWithoutCalendar(today);
        boolean hasLegalEntity = mapper.countLegalEntities(today) > 0;
        long withoutProfile = mapper.countLegalEntitiesWithoutIssuerProfile(today);
        long withoutRegistration = mapper.countLegalEntitiesWithoutRegistrationNumber(today);
        long withoutBankAccount = mapper.countLegalEntitiesWithoutBankAccount(today);
        return List.of(
                new SetupChecklistItemDto("legalEntity", organizations > 0 && withoutLegalEntity == 0,
                        withoutLegalEntity, "/organization", false),
                // 帳票の発行者（会社の名称・住所・電話）と振込先。無いと請求書・見積書を正しく出せない。
                new SetupChecklistItemDto("issuerProfile", hasLegalEntity && withoutProfile == 0,
                        withoutProfile, ISSUER_PROFILE, false),
                new SetupChecklistItemDto("bankAccount", hasLegalEntity && withoutBankAccount == 0,
                        withoutBankAccount, ISSUER_PROFILE, false),
                // 免税事業者は登録番号を持たない。
                new SetupChecklistItemDto("registrationNumber", hasLegalEntity && withoutRegistration == 0,
                        withoutRegistration, ISSUER_PROFILE, true),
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
                present("payroll", mapper.countPayrollConnections(), "/payroll", true),
                // 取引先ポータルを使う会社だけに要る。初期値の localhost のままでは、招待や通知のリンクを相手が開けない。
                new SetupChecklistItemDto("portalDomain", portalMailService.isPublicHostConfigured(), 0,
                        "/system-config", true));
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
