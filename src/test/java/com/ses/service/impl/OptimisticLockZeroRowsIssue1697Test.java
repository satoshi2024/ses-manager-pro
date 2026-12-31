package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.dispatch.DispatchAnnualReportDtos;
import com.ses.entity.AssetAssignment;
import com.ses.entity.BpCompany;
import com.ses.entity.Candidate;
import com.ses.entity.Customer;
import com.ses.entity.DispatchOffice;
import com.ses.entity.DispatchReportSubmission;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.Engineer;
import com.ses.entity.HealthCheckupReport;
import com.ses.entity.LaborWorkplace;
import com.ses.mapper.AssetAssignmentMapper;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.ComplianceFindingMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.DispatchReportSubmissionMapper;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.HealthCheckupReportMapper;
import com.ses.mapper.LaborWorkplaceMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.compliance.ComplianceFindingStore;
import com.ses.service.compliance.ComplianceTenantResolver;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.health.HealthServiceImpl;
import com.ses.service.security.AuthorizationService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1697: 読取りと更新の間に別の更新が入って更新が0件になった時、保存されていないのに
 * 成功と出ないこと。mapper が0件を返す形で並行更新を再現する（架空データのみ）。
 */
class OptimisticLockZeroRowsIssue1697Test {

    @org.junit.jupiter.api.BeforeAll
    static void initializeTableInfo() {
        // LambdaUpdateWrapper の列解決に必要な lambda cache を用意する。
        org.apache.ibatis.builder.MapperBuilderAssistant assistant =
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        for (Class<?> entity : List.of(BpCompany.class, Customer.class, DocumentDelivery.class,
                AssetAssignment.class, com.ses.entity.ComplianceFinding.class,
                DispatchReportSubmission.class, DispatchOffice.class, HealthCheckupReport.class,
                LaborWorkplace.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, entity);
        }
    }

    @BeforeEach
    void bindSecurity() {
        TenantTestSecurity.bindAs("default", "HR");
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void BP会社の適用区分の確認が0件なら409() throws Exception {
        Built<BpCompanyServiceImpl> built = build(BpCompanyServiceImpl.class);
        BpCompanyMapper mapper = mock(BpCompanyMapper.class);
        ReflectionTestUtils.setField(built.service(), "baseMapper", mapper);
        BpCompany existing = new BpCompany();
        existing.setId(11L);
        existing.setVersion(3);
        when(mapper.selectById(11L)).thenReturn(existing);
        when(mapper.update(any(), any())).thenReturn(0);

        assertOptimisticLock(() -> built.service()
                .updateComplianceApplicability(11L, "FREELANCE_ACT", "架空メモ", 7L));

        when(mapper.update(any(), any())).thenReturn(1);
        assertThatCode(() -> built.service()
                .updateComplianceApplicability(11L, "FREELANCE_ACT", "架空メモ", 7L))
                .doesNotThrowAnyException();
    }

    @Test
    void 関係派遣先の印が0件なら409() throws Exception {
        Built<DispatchAnnualReportServiceImpl> built = build(DispatchAnnualReportServiceImpl.class);
        when(built.mock(ComplianceTenantResolver.class).currentTenantId()).thenReturn("default");
        Customer customer = new Customer();
        customer.setId(21L);
        customer.setVersion(2);
        when(built.mock(CustomerMapper.class).selectOne(any())).thenReturn(customer);
        when(built.mock(CustomerMapper.class).update(any(), any())).thenReturn(0);

        assertOptimisticLock(() -> built.service().setRelatedFlag(21L, true));

        when(built.mock(CustomerMapper.class).update(any(), any())).thenReturn(1);
        assertThatCode(() -> built.service().setRelatedFlag(21L, true))
                .doesNotThrowAnyException();
    }

    @Test
    void 事業報告の提出記録が0件なら409() throws Exception {
        Built<DispatchAnnualReportServiceImpl> built = build(DispatchAnnualReportServiceImpl.class);
        when(built.mock(ComplianceTenantResolver.class).currentTenantId()).thenReturn("default");
        DispatchOffice office = new DispatchOffice();
        office.setId(31L);
        office.setFiscalYearEndMonth(3);
        when(built.mock(DispatchOfficeMapper.class).selectOne(any())).thenReturn(office);
        DispatchReportSubmission submission = new DispatchReportSubmission();
        submission.setId(32L);
        submission.setVersion(1);
        submission.setSubmittedDate(LocalDate.of(2026, 5, 1));
        submission.setReceiptNumber("架空受付旧");
        when(built.mock(DispatchReportSubmissionMapper.class).selectOne(any())).thenReturn(submission);
        when(built.mock(DispatchReportSubmissionMapper.class).updateById(any(DispatchReportSubmission.class))).thenReturn(0);

        DispatchAnnualReportDtos.SubmissionRequest request =
                new DispatchAnnualReportDtos.SubmissionRequest();
        request.setDispatchOfficeId(31L);
        request.setFiscalYear(2026);
        request.setReportKind(DispatchReportSubmission.KIND_FORM11);
        request.setSubmittedDate(LocalDate.of(2026, 5, 20));
        request.setReceiptNumber("架空受付新");

        assertOptimisticLock(() -> built.service().recordSubmission(request));
    }

    @Test
    void 健診報告の提出日が0件なら409で成功の監査が残らない() throws Exception {
        Built<HealthServiceImpl> built = build(HealthServiceImpl.class);
        when(built.mock(AuthorizationService.class)
                .isAllowed(any(), eq(HealthServiceImpl.CHECKUP_EDIT))).thenReturn(true);
        LaborWorkplace workplace = new LaborWorkplace();
        workplace.setId(41L);
        when(built.mock(LaborWorkplaceMapper.class).selectOne(any())).thenReturn(workplace);
        HealthCheckupReport report = new HealthCheckupReport();
        report.setId(42L);
        report.setVersion(1);
        when(built.mock(HealthCheckupReportMapper.class).selectOne(any())).thenReturn(report);
        when(built.mock(HealthCheckupReportMapper.class).updateById(any(HealthCheckupReport.class))).thenReturn(0);

        assertOptimisticLock(() -> built.service()
                .recordCheckupReportSubmitted(41L, 2026, LocalDate.of(2026, 5, 20)));
        verify(built.mock(AuditLogMapper.class), never()).insert(any(com.ses.entity.AuditLog.class));
    }

    @Test
    void 候補者変換で交付記録の紐付けが0件なら409で文書linkを作らない() throws Exception {
        Built<CandidateServiceImpl> built = build(CandidateServiceImpl.class);
        CandidateMapper candidateMapper = mock(CandidateMapper.class);
        ReflectionTestUtils.setField(built.service(), "baseMapper", candidateMapper);
        Candidate candidate = new Candidate();
        candidate.setId(51L);
        candidate.setVersion(1);
        candidate.setCurrentStage("入社");
        when(candidateMapper.selectByIdForUpdateForTenant(51L, "default")).thenReturn(candidate);
        Engineer engineer = new Engineer();
        engineer.setId(52L);
        when(built.mock(EngineerMapper.class).selectByIdForTenant(52L, "default"))
                .thenReturn(engineer);
        when(candidateMapper.countByConvertedEngineerForTenant(52L, "default")).thenReturn(0L);
        when(candidateMapper.linkConvertedEngineerForTenant(51L, 52L, "default", 1)).thenReturn(1);
        DocumentDeliveryMapper deliveryMapper = mock(DocumentDeliveryMapper.class);
        ReflectionTestUtils.setField(built.service(), "documentDeliveryMapper", deliveryMapper);
        DocumentDelivery delivery = new DocumentDelivery();
        delivery.setId(53L);
        delivery.setDocumentId(54L);
        when(deliveryMapper.selectList(any())).thenReturn(List.of(delivery));
        when(deliveryMapper.update(any(), any())).thenReturn(0);
        DocumentLinkCommandService linkService = mock(DocumentLinkCommandService.class);
        ReflectionTestUtils.setField(built.service(), "documentLinkCommandService", linkService);

        assertOptimisticLock(() -> built.service().linkConvertedEngineer(51L, 52L, 1));
        verify(linkService, never()).link(any(), org.mockito.ArgumentMatchers.anyLong(), any(), any());
    }

    @Test
    void 資産の期限超過遷移が0件なら通知しない() throws Exception {
        Built<AssetAlertServiceImpl> built = build(AssetAlertServiceImpl.class);
        AssetAssignment assignment = new AssetAssignment();
        assignment.setId(61L);
        assignment.setAssetId(62L);
        assignment.setStatus("ACTIVE");
        assignment.setExpectedReturnDate(LocalDate.now().minusDays(1));
        when(built.mock(AssetAssignmentMapper.class).selectList(any()))
                .thenReturn(List.of(assignment), List.of(), List.of(), List.of());
        when(built.mock(AssetAssignmentMapper.class).update(any(), any())).thenReturn(0);

        assertThat(built.service().checkOverdueAssignments()).isZero();
        verify(built.mock(NotificationService.class), never())
                .publishToUser(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void findingの再オープンと自動解消が0件なら件数に数えない() {
        ComplianceFindingMapper mapper = mock(ComplianceFindingMapper.class);
        ComplianceFindingStore store = new ComplianceFindingStore(mapper);
        com.ses.entity.ComplianceFinding resolved = finding("RESOLVED");
        when(mapper.selectList(any())).thenReturn(List.of(resolved));
        when(mapper.update(any(), any())).thenReturn(0);
        com.ses.dto.compliance.ComplianceFinding candidate =
                new com.ses.dto.compliance.ComplianceFinding(
                        "RULE_X", "HIGH", "架空", 71L, "fp", LocalDate.of(2026, 6, 1));

        ComplianceFindingStore.SyncResult reopened = store.sync(71L, List.of(candidate));
        assertThat(reopened.opened()).isZero();
        assertThat(reopened.kept()).isEqualTo(1);

        com.ses.entity.ComplianceFinding open = finding("OPEN");
        when(mapper.selectList(any())).thenReturn(List.of(open));
        ComplianceFindingStore.SyncResult autoResolved = store.sync(71L, List.of());
        assertThat(autoResolved.resolved()).isZero();
        assertThat(autoResolved.kept()).isEqualTo(1);
    }

    private static com.ses.entity.ComplianceFinding finding(String status) {
        com.ses.entity.ComplianceFinding entity = new com.ses.entity.ComplianceFinding();
        entity.setId(72L);
        entity.setContractId(71L);
        entity.setCode("RULE_X");
        entity.setConditionFingerprint("fp");
        entity.setStatus(status);
        entity.setVersion(1);
        return entity;
    }

    private static void assertOptimisticLock(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.common.optimisticLock");
                });
    }

    // ---------------------------------------------------------------- mock 構築

    private record Built<T>(T service, Map<Class<?>, Object> mocks) {
        @SuppressWarnings("unchecked")
        <M> M mock(Class<M> type) {
            return (M) mocks.get(type);
        }
    }

    /** 一番大きい constructor の引数をすべて mock（Clock は固定値）にして作る。 */
    private static <T> Built<T> build(Class<T> type) throws Exception {
        Constructor<?> constructor = Arrays.stream(type.getDeclaredConstructors())
                .max(Comparator.comparingInt(Constructor::getParameterCount)).orElseThrow();
        Map<Class<?>, Object> mocks = new LinkedHashMap<>();
        Object[] args = Arrays.stream(constructor.getParameterTypes()).map(param -> {
            if (param == Clock.class) {
                return Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"),
                        ZoneId.of("Asia/Tokyo"));
            }
            return mocks.computeIfAbsent(param, p -> mock(p));
        }).toArray();
        constructor.setAccessible(true);
        return new Built<>(type.cast(constructor.newInstance(args)), mocks);
    }
}
