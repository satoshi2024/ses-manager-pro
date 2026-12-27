package com.ses.service.health;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ses.common.exception.BusinessException;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.Engineer;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborCondition;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.UserCalendarSubscription;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.HealthWorkerMapper;
import com.ses.mapper.LaborConditionAllowanceMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborWorkplaceMapper;
import com.ses.mapper.UserCalendarSubscriptionMapper;
import com.ses.service.compliance.ComplianceDocumentGenerator;
import com.ses.service.interview.CalendarConnectionServiceImpl;
import com.ses.service.labor.LaborNoticeServiceImpl;
import com.ses.service.security.AuthorizationService;
import com.ses.common.util.PdfFontUtils;
import com.ses.config.PdfProperties;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1498（同時登録の DuplicateKeyException → 409）と #1499（通知書生成前の非対応文字拒否）の単体テスト。
 */
class Issues1498And1499UnitTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, HealthWorker.class);
        TableInfoHelper.initTableInfo(assistant, LaborWorkplace.class);
        TableInfoHelper.initTableInfo(assistant, UserCalendarSubscription.class);
        TableInfoHelper.initTableInfo(assistant, LaborCondition.class);
        TableInfoHelper.initTableInfo(assistant, com.ses.entity.LaborConditionAllowance.class);
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void 健康対象者の同時挿入でDuplicateKeyExceptionが409になる_1498() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("1", "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_HR"))));
        HealthWorkerMapper workerMapper = mock(HealthWorkerMapper.class);
        EngineerMapper engineerMapper = mock(EngineerMapper.class);
        LaborWorkplaceMapper workplaceMapper = mock(LaborWorkplaceMapper.class);
        EngineerAccountLinkMapper linkMapper = mock(EngineerAccountLinkMapper.class);
        AuthorizationService authz = mock(AuthorizationService.class);
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setTenantId("default");
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.DocumentService> docProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.SystemConfigService> cfgProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.privacy.production.retention.hold.PrivacyHoldPathGuard> holdProvider =
                mock(ObjectProvider.class);

        when(authz.isAllowed(any(), any())).thenReturn(true);
        Engineer eng = new Engineer();
        eng.setId(10L);
        eng.setFullName("架空太郎");
        eng.setEmploymentType("正社員");
        eng.setTenantId("default");
        when(engineerMapper.selectByIdForTenant(10L, "default")).thenReturn(eng);
        LaborWorkplace wp = new LaborWorkplace();
        wp.setId(5L);
        wp.setTenantId("default");
        when(workplaceMapper.selectOne(any())).thenReturn(wp);
        when(workerMapper.selectOne(any())).thenReturn(null);
        when(workerMapper.insert(any(HealthWorker.class)))
                .thenThrow(new DuplicateKeyException("uk_health_worker_engineer"));

        HealthServiceImpl service = new HealthServiceImpl(
                workplaceMapper, workerMapper, null, null, null, null, null, null, null, null,
                null, null, null, null, null, engineerMapper, null, linkMapper, null, null,
                null, authz, null, null, oidc,
                Clock.fixed(Instant.parse("2026-12-26T00:00:00Z"), ZoneId.of("Asia/Tokyo")),
                docProvider, cfgProvider, holdProvider);

        HealthWorker input = new HealthWorker();
        input.setEngineerId(10L);
        input.setWorkplaceId(5L);
        BusinessException ex = assertThrows(BusinessException.class, () -> service.saveWorker(input));
        assertEquals(409, ex.getCode());
        assertEquals("error.health.workerDuplicate", ex.getMessageKey());
    }

    @Test
    void 購読URLの同時発行でDuplicateKeyExceptionが409になる_1498() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(42L);
        user.setUsername("cal-user");
        user.setRole("営業");
        user.setStatus(1);
        user.setTenantId("default");
        var principal = new com.ses.config.LoginUser(
                user, List.of(new SimpleGrantedAuthority("ROLE_営業")), "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

        UserCalendarSubscriptionMapper subMapper = mock(UserCalendarSubscriptionMapper.class);
        when(subMapper.selectOne(any())).thenReturn(null);
        when(subMapper.insert(any(UserCalendarSubscription.class)))
                .thenThrow(new DuplicateKeyException("uk_calendar_subscription_user"));

        CalendarConnectionServiceImpl service = new CalendarConnectionServiceImpl(
                subMapper, null, null, null, null, null, null, null, null, null, null,
                null, null, List.of(),
                Clock.fixed(Instant.parse("2026-12-26T00:00:00Z"), ZoneId.of("Asia/Tokyo")),
                "", "https://example.invalid");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.issueSubscription(false, false, false));
        assertEquals(409, ex.getCode());
        assertEquals("error.calendar.subscriptionConflict", ex.getMessageKey());
    }

    @Test
    void 労働条件通知書の生成は非対応文字を400で知らせて止める_1499() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("1", "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_HR"))));

        LaborConditionMapper conditionMapper = mock(LaborConditionMapper.class);
        LaborConditionAllowanceMapper allowanceMapper = mock(LaborConditionAllowanceMapper.class);
        com.ses.mapper.DocumentDeliveryMapper deliveryMapper = mock(com.ses.mapper.DocumentDeliveryMapper.class);
        EngineerMapper engineerMapper = mock(EngineerMapper.class);
        com.ses.mapper.EngineerDispatchEmploymentMapper dispatchMapper =
                mock(com.ses.mapper.EngineerDispatchEmploymentMapper.class);
        com.ses.service.security.DataScopeService scopeService =
                mock(com.ses.service.security.DataScopeService.class);

        LaborCondition c = new LaborCondition();
        c.setId(1L);
        c.setTenantId("default");
        c.setEngineerId(10L);
        c.setStatus(LaborCondition.STATUS_CONFIRMED);
        c.setRevisionReason(LaborCondition.REASON_HIRE);
        c.setEffectiveFrom(LocalDate.of(2026, 4, 1));
        c.setContractConclusionDate(LocalDate.of(2026, 3, 20));
        c.setTermType(LaborCondition.TERM_INDEFINITE);
        c.setContractStartDate(LocalDate.of(2026, 4, 1));
        c.setWorkplaceInitial("IT35 😀 ｶﾅｶﾞ ① 𠮷野 髙橋");
        c.setWorkplaceScope("当社指定場所");
        c.setJobInitial("開発");
        c.setJobScope("当社業務");
        c.setWorkStartTime("09:00");
        c.setWorkEndTime("18:00");
        c.setBreakMinutes(60);
        c.setWorkStyle("FIXED");
        c.setWeeklyScheduledHours(new java.math.BigDecimal("40"));
        c.setOvertimeFlag(0);
        c.setHolidaysDetail("土日祝");
        c.setLeaveDetail("法定どおり");
        c.setWageType("MONTHLY");
        c.setWageAmount(new java.math.BigDecimal("300000"));
        c.setOvertimePremiumRate(new java.math.BigDecimal("25"));
        c.setWageClosingDay("末日");
        c.setWagePaymentDay("翌月25日");
        c.setWagePaymentMethod("銀行振込");
        c.setDeductionFlag(0);
        c.setSalaryRaiseFlag(0);
        c.setBonusFlag(0);
        c.setRetirementAllowanceFlag(0);
        c.setRetirementAge(60);
        c.setResignationNoticeDays(30);
        c.setDismissalGroundsDetail("就業規則どおり");
        c.setSocialInsuranceDetail("加入");
        c.setEmploymentInsuranceDetail("加入");
        c.setConsultationContactDetail("人事部");
        c.setWorkRulesLocation("社内ポータル");

        Engineer eng = new Engineer();
        eng.setId(10L);
        eng.setFullName("架空花子");
        eng.setEmploymentType("正社員");

        when(conditionMapper.selectOne(any())).thenReturn(c);
        when(engineerMapper.selectById(eq(10L))).thenReturn(eng);
        when(dispatchMapper.selectList(any())).thenReturn(List.of());
        when(dispatchMapper.selectCount(any())).thenReturn(0L);
        when(deliveryMapper.selectOne(any())).thenReturn(null);
        when(deliveryMapper.selectList(any())).thenReturn(List.of());
        when(allowanceMapper.selectList(any())).thenReturn(List.of());

        ComplianceDocumentGenerator generator =
                new ComplianceDocumentGenerator(new PdfFontUtils(new PdfProperties()));
        LaborNoticeServiceImpl service = new LaborNoticeServiceImpl(
                conditionMapper, allowanceMapper, deliveryMapper, null, engineerMapper, null,
                dispatchMapper, null, null, null, generator, scopeService, null);

        var req = new com.ses.dto.labor.LaborNoticeGenerateRequest();
        req.setDeliveryMethod("PAPER");
        req.setFormType("GENERAL");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.generateAndDeliver(1L, req));
        assertEquals(400, ex.getCode());
        assertEquals("laborNotice.error.unsupportedCharacters", ex.getMessageKey());
        String chars = String.valueOf(ex.getArgs()[0]);
        org.junit.jupiter.api.Assertions.assertFalse(chars.contains("𠮷"), chars);
        assertTrue(chars.contains("😀"), chars);
    }
}
