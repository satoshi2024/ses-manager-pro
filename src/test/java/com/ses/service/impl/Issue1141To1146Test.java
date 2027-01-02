package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.attendance.AttendanceDayRequest;
import com.ses.dto.compliance.ProcurementComplianceFinding;
import com.ses.dto.dispatch.DispatchMarginDtos;
import com.ses.entity.Acceptance;
import com.ses.entity.BpCompany;
import com.ses.entity.BpOrder;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.EngineerBpAffiliation;
import com.ses.entity.Proposal;
import com.ses.entity.WorkRecord;
import com.ses.mapper.AcceptanceMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpOrderMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerBpAffiliationMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.AcceptanceService;
import com.ses.service.BpTermsResolver;
import com.ses.service.InvoiceService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.SystemConfigService;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalSnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1141〜#1144・#1146 の回帰テスト（モック単体）。 */
class Issue1141To1146Test {

    private static Contract contract(LocalDate start, LocalDate paymentDue) {
        Contract contract = new Contract();
        contract.setContractDate(start.minusDays(10));
        contract.setStartDate(start);
        contract.setEndDate(start.plusMonths(6));
        contract.setJobDescription("システム開発支援");
        contract.setWorkLocation("東京都内");
        contract.setInspectionDueDate(start.plusMonths(1).withDayOfMonth(10));
        contract.setPaymentMethod("銀行振込");
        contract.setCostPrice(new BigDecimal("600000"));
        contract.setPaymentDueDate(paymentDue);
        return contract;
    }

    private static BpComplianceServiceImpl compliance(BpCompany company) {
        BpCompanyMapper mapper = mock(BpCompanyMapper.class);
        when(mapper.selectById(anyLong())).thenReturn(company);
        BpTermsResolver terms = mock(BpTermsResolver.class);
        when(terms.resolveTermsAsOf(anyLong(), any())).thenReturn(null);
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt("procurement.payment-max-days", 60)).thenReturn(60);
        return new BpComplianceServiceImpl(mapper, terms, config);
    }

    private static BpCompany company(String status) {
        BpCompany company = new BpCompany();
        company.setId(1L);
        company.setStatus(status);
        company.setComplianceApplicability("SUBCOMMITTEE_ACT");
        return company;
    }

    @Test
    @DisplayName("#1141 12/1・7/1開始でも翌月末払いは締め日（月末）起算で60日以内")
    void paymentDaysCountFromClosingDate() {
        BpComplianceServiceImpl service = compliance(company("ACTIVE"));
        for (LocalDate start : List.of(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 7, 1))) {
            LocalDate paymentDue = start.plusMonths(1).withDayOfMonth(
                    start.plusMonths(1).lengthOfMonth());
            List<ProcurementComplianceFinding> findings =
                    service.evaluateContractCompliance(1L, contract(start, paymentDue), null);
            assertTrue(findings.stream()
                            .noneMatch(f -> "EXCEEDS_MAX_PAYMENT_DAYS".equals(f.getCode())),
                    () -> start + "開始・" + paymentDue + "払いが超過扱い: " + findings);
        }
    }

    @Test
    @DisplayName("#1141 超過時は起算日・支払日・上限日数がfindingとcode詳細に残る")
    void paymentDaysExceedsCarriesDetail() {
        BpComplianceServiceImpl service = compliance(company("ACTIVE"));
        List<ProcurementComplianceFinding> findings = service.evaluateContractCompliance(
                1L, contract(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 3, 15)), null);
        ProcurementComplianceFinding exceeds = findings.stream()
                .filter(f -> "EXCEEDS_MAX_PAYMENT_DAYS".equals(f.getCode()))
                .findFirst().orElseThrow();
        assertEquals(LocalDate.of(2026, 12, 31), exceeds.getCountFromDate());
        assertEquals(LocalDate.of(2027, 3, 15), exceeds.getPaymentDueDate());
        assertEquals(60, exceeds.getMaxPaymentDays());
        assertEquals("EXCEEDS_MAX_PAYMENT_DAYS@2026-12-31>2027-03-15>60",
                exceeds.codeWithDetail());
        assertTrue(exceeds.getMessage().contains("2026-12-31"));
        assertTrue(exceeds.getMessage().contains("2027-03-15"));
        assertTrue(exceeds.getMessage().contains("60日"));
    }

    @Test
    @DisplayName("#1142 取引停止中のBP会社は発注コンプライアンスでERROR")
    void suspendedCompanyIsComplianceError() {
        List<ProcurementComplianceFinding> findings = compliance(company("SUSPENDED"))
                .evaluateContractCompliance(1L,
                        contract(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 1, 31)), null);
        assertTrue(findings.stream().anyMatch(f -> "BP_COMPANY_SUSPENDED".equals(f.getCode())
                && "ERROR".equals(f.getSeverity())));
    }

    @Test
    @DisplayName("#1142 取引停止中のBP会社へ注文書を発行できない（補充版も）")
    void suspendedCompanyCannotIssueOrder() {
        ContractMapper contractMapper = mock(ContractMapper.class);
        Contract contract = contract(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 1, 31));
        contract.setId(10L);
        when(contractMapper.selectById(10L)).thenReturn(contract);
        BpOrderMapper orderMapper = mock(BpOrderMapper.class);
        BpOrder existing = new BpOrder();
        existing.setBpCompanyId(1L);
        existing.setVersionNo(1);
        when(orderMapper.selectList(any())).thenReturn(List.of(existing));
        BpCompanyMapper companyMapper = mock(BpCompanyMapper.class);
        when(companyMapper.selectById(1L)).thenReturn(company("SUSPENDED"));
        BpOrderServiceImpl service = new BpOrderServiceImpl(orderMapper, mock(
                com.ses.mapper.BpOrderNumberSequenceMapper.class), contractMapper, companyMapper,
                mock(com.ses.mapper.EngineerMapper.class),
                mock(com.ses.service.EngineerBpAffiliationService.class),
                mock(com.ses.service.BpComplianceService.class), mock(BpTermsResolver.class),
                mock(com.ses.service.IssuerProfileService.class),
                mock(com.ses.service.DocumentService.class), mock(BpOrderPdfServiceImpl.class),
                new ObjectMapper());
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.issue(10L, null));
        assertEquals("error.bpOrder.bpCompanySuspended", e.getMessageKey());
    }

    @Test
    @DisplayName("#1142 取引停止中のBP所属要員は新規提案できない")
    void suspendedCompanyCannotNewProposal() {
        ProposalServiceImpl service = new ProposalServiceImpl(
                mock(com.ses.mapper.ProposalHistoryMapper.class),
                mock(com.ses.service.EngineerStatusService.class),
                mock(com.ses.service.ContractService.class),
                mock(com.ses.service.NotificationService.class),
                mock(com.ses.mapper.ProjectPositionMapper.class),
                mock(com.ses.service.skillsheet.SkillSheetGenerator.class),
                mock(com.ses.service.FileStorageService.class),
                mock(com.ses.service.ai.ProposalRuleScoreCalculator.class));
        EngineerBpAffiliationMapper affiliationMapper = mock(EngineerBpAffiliationMapper.class);
        EngineerBpAffiliation affiliation = new EngineerBpAffiliation();
        affiliation.setEngineerId(5L);
        affiliation.setBpCompanyId(1L);
        when(affiliationMapper.selectOne(any())).thenReturn(affiliation);
        BpCompanyMapper companyMapper = mock(BpCompanyMapper.class);
        when(companyMapper.selectById(1L)).thenReturn(company("SUSPENDED"));
        ReflectionTestUtils.setField(service, "engineerBpAffiliationMapper", affiliationMapper);
        ReflectionTestUtils.setField(service, "bpCompanyMapper", companyMapper);
        Proposal proposal = new Proposal();
        proposal.setEngineerId(5L);
        BusinessException e = assertThrows(BusinessException.class, () -> service.save(proposal));
        assertEquals("error.proposal.bpCompanySuspended", e.getMessageKey());
    }

    private static MonthlyClosingService closedMonth() {
        MonthlyClosingService closing = mock(MonthlyClosingService.class);
        doThrow(BusinessException.of(400, "error.closing.hardLocked"))
                .when(closing).assertOpenForUpdate(anyString());
        return closing;
    }

    @Test
    @DisplayName("#1143 締め済み月の勤怠追加・削除・提出は標準文言で止まる")
    void attendanceBlockedInClosedMonth() {
        AttendanceServiceImpl service = new AttendanceServiceImpl(
                mock(com.ses.mapper.AttendanceMonthMapper.class),
                mock(com.ses.mapper.EmployeeAttendanceMapper.class),
                mock(com.ses.mapper.EmployeeAttendanceBreakMapper.class),
                mock(com.ses.mapper.EngineerMapper.class),
                mock(com.ses.service.EngineerAccountLinkService.class),
                mock(com.ses.service.security.OrganizationScopeService.class),
                mock(com.ses.service.attendance.AttendanceCalculator.class),
                mock(com.ses.service.attendance.AttendanceScopeResolver.class),
                mock(com.ses.service.approval.ApprovalEngineService.class),
                mock(com.ses.mapper.WorkCalendarDayMapper.class),
                mock(com.ses.service.attendance.overtime.OvertimeComplianceService.class),
                mock(com.ses.service.NotificationService.class),
                java.time.Clock.system(java.time.ZoneId.of("Asia/Tokyo")));
        ReflectionTestUtils.setField(service, "monthlyClosingService", closedMonth());
        AttendanceDayRequest request = new AttendanceDayRequest();
        request.setWorkDate(LocalDate.of(2026, 10, 13));
        assertEquals("error.closing.hardLocked", assertThrows(BusinessException.class,
                () -> service.saveMyDay(request)).getMessageKey());
        assertEquals("error.closing.hardLocked", assertThrows(BusinessException.class,
                () -> service.deleteMyDay("2026-10", "2026-10-13")).getMessageKey());
        assertEquals("error.closing.hardLocked", assertThrows(BusinessException.class,
                () -> service.submitMyMonth("2026-10")).getMessageKey());
    }

    @Test
    @DisplayName("#1143 締め済み月の派遣賃金月次（作成・CSV取込）は標準文言で止まる")
    void dispatchWageBlockedInClosedMonth() {
        DispatchMarginServiceImpl service = Mockito.mock(DispatchMarginServiceImpl.class,
                Mockito.CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service, "monthlyClosingService", closedMonth());
        // 登録は要員行のlockから始まる（#1120）。
        ReflectionTestUtils.setField(service, "engineerMapper", mock(com.ses.mapper.EngineerMapper.class));
        // assertAdminOrHr は実メソッドのまま使うため管理者ロールを立てる。
        org.springframework.security.core.context.SecurityContextHolder.getContext()
                .setAuthentication(new org.springframework.security.authentication
                        .UsernamePasswordAuthenticationToken("1", null,
                        List.of(new org.springframework.security.core.authority
                                .SimpleGrantedAuthority("ROLE_管理者"))));
        try {
            DispatchMarginDtos.WageSaveRequest request = new DispatchMarginDtos.WageSaveRequest();
            request.setEngineerId(1L);
            request.setTargetMonth("2026-10");
            request.setWageAmount(new BigDecimal("300000"));
            request.setLaborHours(new BigDecimal("160"));
            assertEquals("error.closing.hardLocked", assertThrows(BusinessException.class,
                    () -> service.createWage(request)).getMessageKey());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    @DisplayName("#1144 締め済み月・請求書根拠の検収取消は申請時点で止まる")
    void acceptanceCancelPreChecked() {
        AcceptanceMapper mapper = mock(AcceptanceMapper.class);
        Acceptance acceptance = new Acceptance();
        acceptance.setId(1L);
        acceptance.setStatus("検収済");
        acceptance.setWorkMonth("2026-10");
        acceptance.setWorkRecordId(9L);
        acceptance.setVersion(1);
        when(mapper.selectByIdForUpdate(1L)).thenReturn(acceptance);
        AcceptanceApprovalAdapter adapter = new AcceptanceApprovalAdapter(
                mapper, mock(AcceptanceService.class), new ObjectMapper(),
                mock(ApprovalOrganizationResolver.class));
        ReflectionTestUtils.setField(adapter, "monthlyClosingService", closedMonth());
        // 請求書根拠があれば承認時と同じ理由を先に出す。
        when(mapper.countActiveInvoiceItemsByWorkRecordId(9L)).thenReturn(1L);
        assertEquals("error.acceptance.cancelBlockedByInvoice",
                assertThrows(BusinessException.class,
                        () -> adapter.snapshot(1L, Map.of("reason", "訂正"))).getMessageKey());
        // 請求書根拠が無ければ締め済みの標準文言で止める。
        when(mapper.countActiveInvoiceItemsByWorkRecordId(9L)).thenReturn(0L);
        assertEquals("error.closing.hardLocked",
                assertThrows(BusinessException.class,
                        () -> adapter.snapshot(1L, Map.of("reason", "訂正"))).getMessageKey());
    }

    @Test
    @DisplayName("#1144 締め済み月のBP支払状態変更は申請時点で止まる")
    void bpPaymentStatusPreChecked() {
        BpPaymentMapper mapper = mock(BpPaymentMapper.class);
        BpPayment payment = new BpPayment();
        payment.setId(1L);
        payment.setWorkRecordId(9L);
        payment.setStatus("未払");
        payment.setVersion(1);
        when(mapper.selectById(1L)).thenReturn(payment);
        BpPaymentApprovalAdapter adapter = new BpPaymentApprovalAdapter(
                mapper, mock(InvoiceService.class), new ObjectMapper(),
                mock(ApprovalOrganizationResolver.class));
        WorkRecordMapper workRecordMapper = mock(WorkRecordMapper.class);
        WorkRecord workRecord = new WorkRecord();
        workRecord.setWorkMonth("2026-10");
        when(workRecordMapper.selectByIdForTenant(eq(9L), anyString())).thenReturn(workRecord);
        ReflectionTestUtils.setField(adapter, "workRecordMapper", workRecordMapper);
        ReflectionTestUtils.setField(adapter, "monthlyClosingService", closedMonth());
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        try {
            assertEquals("error.closing.hardLocked",
                    assertThrows(BusinessException.class,
                            () -> adapter.snapshot(1L, Map.of("status", "支払済"))).getMessageKey());
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.clear();
        }
    }

    @Test
    @DisplayName("#1146 締め解除は理由必須で、理由がpayloadと差分に残る")
    void closingReopenRequiresReason() {
        // #1848: 申請は適用できる役割だけが出せる
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("manager", null,
                        org.springframework.security.core.authority.AuthorityUtils.createAuthorityList("ROLE_マネージャー")));
        MonthlyClosingService closing = mock(MonthlyClosingService.class);
        when(closing.summary("2026-10")).thenReturn(
                new com.ses.dto.closing.MonthlyClosingSummaryDto());
        MonthlyClosingApprovalAdapter adapter = new MonthlyClosingApprovalAdapter(
                closing, new ObjectMapper(),
                mock(com.ses.mapper.ApprovalActionMapper.class),
                mock(com.ses.mapper.SysUserMapper.class));
        assertEquals("error.closing.reopenReasonRequired",
                assertThrows(BusinessException.class, () -> adapter.snapshot(null,
                        Map.of("operation", "reopen", "month", "2026-10"))).getMessageKey());
        ApprovalSnapshot snapshot = adapter.snapshot(null,
                Map.of("operation", "reopen", "month", "2026-10", "reason", "請求訂正のため"));
        assertEquals("請求訂正のため", snapshot.payload().get("reason"));
        assertTrue(String.valueOf(snapshot.diff()).contains("請求訂正のため"));
        // validateBeforeRequest でも理由なしを止める。
        ApprovalSnapshot noReason = new ApprovalSnapshot(0L, null, null,
                Map.of("operation", "reopen", "month", "2026-10"), Map.of());
        assertEquals("error.closing.reopenReasonRequired",
                assertThrows(BusinessException.class,
                        () -> adapter.validateBeforeRequest(noReason)).getMessageKey());
    }

    @org.junit.jupiter.api.AfterEach
    void clearSecurityContext() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }
}
