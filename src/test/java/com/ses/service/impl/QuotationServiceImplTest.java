package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Customer;
import com.ses.entity.Project;
import com.ses.entity.Quotation;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.QuotationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class QuotationServiceImplTest {

    @Mock
    private QuotationMapper quotationMapper;
    @Mock
    private CustomerMapper customerMapper;
    @Mock
    private ProjectMapper projectMapper;
    @Mock
    private com.ses.mapper.ApprovalRequestMapper approvalRequestMapper;
    @Mock
    private com.ses.service.IssuerProfileService issuerProfileService;

    @InjectMocks
    private QuotationServiceImpl quotationService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(quotationService, "baseMapper", quotationMapper);
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    private Quotation valid() {
        Quotation q = new Quotation();
        q.setCustomerId(1L);
        q.setTitle("金融システム開発");
        q.setUnitPrice(new BigDecimal("700000"));
        return q;
    }

    // ===== 採番 =====

    @Test
    void generateQuotationNo_first() {
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(null);
        assertEquals("Q-" + LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM")) + "-0001",
                quotationService.generateQuotationNo(LocalDate.now()));
    }

    @Test
    void generateQuotationNo_sequential() {
        String prefix = "Q-" + LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM")) + "-";
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(prefix + "0007");
        assertEquals(prefix + "0008", quotationService.generateQuotationNo(LocalDate.now()));
    }

    @Test
    void saveWithBusinessRules_retriesOnDuplicate() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(null);
        when(quotationMapper.insert(any(Quotation.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("dup"))
                .thenReturn(1);

        Quotation q = valid();
        quotationService.saveWithBusinessRules(q);
        assertEquals("下書き", q.getStatus());
        verify(quotationMapper, times(2)).insert(any(Quotation.class));
    }

    @Test
    void saveWithBusinessRules_failsAfterMaxRetries() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(null);
        when(quotationMapper.insert(any(Quotation.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("dup"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(valid()));
        assertTrue(ex.getMessage().contains("error.quotation.numberGenerateFailed"));
        verify(quotationMapper, times(3)).insert(any(Quotation.class));
    }

    // ===== 検証 =====

    @Test
    void save_customerNotFound() {
        when(customerMapper.selectById(1L)).thenReturn(null);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(valid()));
        assertTrue(ex.getMessage().contains("error.quotation.customerNotFound"));
    }

    @Test
    void save_projectCustomerMismatch() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        Project p = new Project();
        p.setCustomerId(999L);
        when(projectMapper.selectById(5L)).thenReturn(p);
        Quotation q = valid();
        q.setProjectId(5L);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(q));
        assertTrue(ex.getMessage().contains("error.quotation.projectCustomerMismatch"));
    }

    @Test
    void save_settlementRangeInvalid() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        Quotation q = valid();
        q.setSettlementHoursMin(new BigDecimal("180"));
        q.setSettlementHoursMax(new BigDecimal("140"));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(q));
        assertTrue(ex.getMessage().contains("error.quotation.settlementRangeInvalid"));
    }

    // ===== 状態機械 =====

    @Test
    void changeStatus_allowed() {
        Quotation q = new Quotation();
        q.setId(1L);
        q.setStatus("下書き");
        // R3R-25: 状態遷移は行ロック(selectByIdForUpdate)経由。
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(q);
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);
        quotationService.changeStatus(1L, "提出済");
        verify(quotationMapper).updateById(any(Quotation.class));
    }

    @Test
    void changeStatus_提出時点で発行者snapshotを凍結する() {
        Quotation q = new Quotation();
        q.setId(1L);
        q.setCustomerId(1L);
        q.setStatus("下書き");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(q);
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);
        Customer customer = new Customer();
        customer.setId(1L);
        customer.setLegalEntityId(7L);
        when(customerMapper.selectById(1L)).thenReturn(customer);
        com.ses.dto.form.IssuerSnapshot issuer = new com.ses.dto.form.IssuerSnapshot(
                7L, "株式会社自社", null, null, null, null, null, null, null, "T1",
                null, null, null, null, null, null, null, null, null, null);
        when(issuerProfileService.resolve(7L, "QUOTATION")).thenReturn(issuer);
        when(issuerProfileService.toJson(issuer)).thenReturn("{\"issuer\":true}");

        quotationService.changeStatus(1L, "提出済");

        assertEquals("{\"issuer\":true}", q.getIssuerSnapshotJson());
    }

    @Test
    void changeStatus_invalid() {
        Quotation q = new Quotation();
        q.setId(1L);
        q.setStatus("下書き");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(q);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.changeStatus(1L, "受注"));
        assertTrue(ex.getMessage().contains("error.quotation.statusTransitionInvalid"));
    }

    @Test
    void update_afterClosedRejected() {
        // R3R-24: 受注/失注後は通常updateを拒否する（備考追記は専用APIへ）。
        Quotation current = new Quotation();
        current.setId(1L);
        current.setStatus("受注");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);

        Quotation edit = valid();
        edit.setId(1L);
        edit.setRemarks("追記");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.updateWithBusinessRules(edit));
        assertTrue(ex.getMessage().contains("error.quotation.terminalUpdate"));
        verify(quotationMapper, org.mockito.Mockito.never()).updateById(any(Quotation.class));
    }

    @Test
    void changeStatus_expiredQuotationCannotBeSubmittedOrAccepted() {
        // #634: 期限切れの提出・受注は拒否し、失注と期限当日の提出は許可する。
        Quotation draft = new Quotation();
        draft.setId(1L);
        draft.setStatus("下書き");
        draft.setValidUntil(LocalDate.of(2020, 1, 1));
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(draft);
        BusinessException submit = assertThrows(BusinessException.class,
                () -> quotationService.changeStatus(1L, "提出済"));
        assertEquals(409, submit.getCode());
        assertTrue(submit.getMessage().contains("error.quotation.expired"));

        Quotation submitted = new Quotation();
        submitted.setId(2L);
        submitted.setStatus("提出済");
        submitted.setValidUntil(LocalDate.now().minusDays(1));
        when(quotationMapper.selectByIdForUpdate(2L)).thenReturn(submitted);
        assertThrows(BusinessException.class, () -> quotationService.changeStatus(2L, "受注"));
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);
        quotationService.changeStatus(2L, "失注");
        assertEquals("失注", submitted.getStatus());

        Quotation today = new Quotation();
        today.setId(3L);
        today.setStatus("下書き");
        today.setValidUntil(LocalDate.now());
        when(quotationMapper.selectByIdForUpdate(3L)).thenReturn(today);
        quotationService.changeStatus(3L, "提出済");
        assertEquals("提出済", today.getStatus());
    }

    @Test
    void approvalSnapshot_expiredQuotationRejectedAtRequestTime() {
        // #634: 承認時に初めて失敗させず、申請（snapshot）の時点で止める。
        Quotation q = new Quotation();
        q.setId(4L);
        q.setStatus("提出済");
        q.setValidUntil(LocalDate.of(2020, 1, 1));
        when(quotationMapper.selectByIdForUpdate(4L)).thenReturn(q);
        QuotationApprovalAdapter adapter = new QuotationApprovalAdapter(quotationMapper, quotationService,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(com.ses.service.approval.ApprovalOrganizationResolver.class));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> adapter.snapshot(4L, java.util.Map.of("operation", "status", "status", "受注")));
        assertTrue(ex.getMessage().contains("error.quotation.expired"));
    }

    @Test
    void appendRemark_locksAndAppends() {
        // R3R-24: 行ロック内で最新値へ追記する。
        Quotation current = new Quotation();
        current.setId(1L);
        current.setStatus("受注");
        current.setRemarks("既存");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);

        quotationService.appendRemark(1L, "追記");

        org.mockito.ArgumentCaptor<Quotation> cap = org.mockito.ArgumentCaptor.forClass(Quotation.class);
        verify(quotationMapper).updateById(cap.capture());
        assertEquals("既存\n追記", cap.getValue().getRemarks());
    }

    // ===== #180 任意項目のNULLクリア =====

    @Test
    void 任意項目はupdateStrategyAlwaysで空にしたらNULL保存できる() throws Exception {
        // グローバルの not_null 戦略では null がSET句から外れ旧値が残るため、任意項目はALWAYS必須。
        for (String field : java.util.List.of("projectId", "engineerId", "settlementHoursMin",
                "settlementHoursMax", "validUntil", "remarks")) {
            com.baomidou.mybatisplus.annotation.TableField ann = Quotation.class.getDeclaredField(field)
                    .getAnnotation(com.baomidou.mybatisplus.annotation.TableField.class);
            assertNotNull(ann, field);
            assertEquals(com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS, ann.updateStrategy(), field);
        }
    }

    @Test
    void update_任意項目を空にし顧客を変更しても旧案件が残らない() {
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("下書き");
        current.setProjectId(59L);
        current.setEngineerId(4L);
        current.setSettlementHoursMin(new BigDecimal("140"));
        current.setSettlementHoursMax(new BigDecimal("180"));
        current.setValidUntil(LocalDate.of(2027, 1, 31));
        current.setRemarks("旧備考");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(customerMapper.selectById(2L)).thenReturn(new Customer());
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);

        // 顧客だけ別会社へ変更し、任意項目はすべて明示的に空（null送信）で保存する。
        Quotation edit = valid();
        edit.setId(1L);
        edit.setCustomerId(2L);
        edit.setProjectId(null);
        edit.setEngineerId(null);
        edit.setSettlementHoursMin(null);
        edit.setSettlementHoursMax(null);
        edit.setValidUntil(null);
        edit.setRemarks(null);
        quotationService.updateWithBusinessRules(edit);

        org.mockito.ArgumentCaptor<Quotation> cap = org.mockito.ArgumentCaptor.forClass(Quotation.class);
        verify(quotationMapper).updateById(cap.capture());
        Quotation saved = cap.getValue();
        assertEquals(2L, saved.getCustomerId());
        assertNull(saved.getProjectId(), "別顧客の旧案件IDが残ってはいけない");
        assertNull(saved.getEngineerId());
        assertNull(saved.getSettlementHoursMin());
        assertNull(saved.getSettlementHoursMax());
        assertNull(saved.getValidUntil());
        assertNull(saved.getRemarks());
        // 案件がnullなら顧客一致チェック対象外であり、旧案件との食い違いは発生しない。
        verify(projectMapper, never()).selectById(any());
    }

    @Test
    void update_未送信の任意項目は既存値を保持する() {
        // 部分送信（任意項目キーが無い）では既存値が黙って消えないこと。
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("下書き");
        current.setProjectId(59L);
        current.setEngineerId(4L);
        current.setSettlementHoursMin(new BigDecimal("140"));
        current.setSettlementHoursMax(new BigDecimal("180"));
        current.setValidUntil(LocalDate.of(2027, 1, 31));
        current.setRemarks("旧備考");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        com.ses.entity.Project project = new com.ses.entity.Project();
        project.setCustomerId(1L);
        when(projectMapper.selectById(59L)).thenReturn(project);
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);

        Quotation edit = valid();
        edit.setId(1L);
        edit.setTitle("件名だけ変更");
        quotationService.updateWithBusinessRules(edit);

        org.mockito.ArgumentCaptor<Quotation> cap = org.mockito.ArgumentCaptor.forClass(Quotation.class);
        verify(quotationMapper).updateById(cap.capture());
        Quotation saved = cap.getValue();
        assertEquals(59L, saved.getProjectId());
        assertEquals(4L, saved.getEngineerId());
        assertEquals(new BigDecimal("140"), saved.getSettlementHoursMin());
        assertEquals(new BigDecimal("180"), saved.getSettlementHoursMax());
        assertEquals(LocalDate.of(2027, 1, 31), saved.getValidUntil());
        assertEquals("旧備考", saved.getRemarks());
    }

    @Test
    void appendRemark_備考追記で任意項目をNULL上書きしない() {
        // ALWAYS化後は id+備考だけの部分更新だと他項目がNULL化するため、全行更新であることを担保する。
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("受注");
        current.setProjectId(59L);
        current.setEngineerId(4L);
        current.setSettlementHoursMin(new BigDecimal("140"));
        current.setSettlementHoursMax(new BigDecimal("180"));
        current.setValidUntil(LocalDate.of(2027, 1, 31));
        current.setRemarks("既存");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);

        quotationService.appendRemark(1L, "追記");

        org.mockito.ArgumentCaptor<Quotation> cap = org.mockito.ArgumentCaptor.forClass(Quotation.class);
        verify(quotationMapper).updateById(cap.capture());
        Quotation saved = cap.getValue();
        assertEquals("既存\n追記", saved.getRemarks());
        assertEquals(59L, saved.getProjectId());
        assertEquals(4L, saved.getEngineerId());
        assertEquals(new BigDecimal("140"), saved.getSettlementHoursMin());
        assertEquals(new BigDecimal("180"), saved.getSettlementHoursMax());
        assertEquals(LocalDate.of(2027, 1, 31), saved.getValidUntil());
    }

    @Test
    void removeById_nonDraftRejected() {
        Quotation q = new Quotation();
        q.setId(1L);
        q.setStatus("提出済");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(q);
        BusinessException ex = assertThrows(BusinessException.class, () -> quotationService.removeById(1L));
        assertTrue(ex.getMessage().contains("error.quotation.deleteNonDraft"));
    }

    // ===== #325 承認待ち中の編集禁止 =====

    @Test
    void update_承認待ち申請がある見積は編集できない() {
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("下書き");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(approvalRequestMapper.countPendingByTarget("default", "QUOTATION", 1L)).thenReturn(1);

        Quotation edit = valid();
        edit.setId(1L);
        edit.setUnitPrice(new BigDecimal("810000"));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.updateWithBusinessRules(edit));
        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("error.quotation.approvalPending"));
        verify(quotationMapper, never()).updateById(any(Quotation.class));
    }

    @Test
    void appendRemark_承認待ち申請がある見積は備考追記できない() {
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("下書き");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(approvalRequestMapper.countPendingByTarget("default", "QUOTATION", 1L)).thenReturn(1);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.appendRemark(1L, "追記"));
        assertTrue(ex.getMessage().contains("error.quotation.approvalPending"));
        verify(quotationMapper, never()).updateById(any(Quotation.class));
    }

    @Test
    void removeById_承認待ち申請がある下書きは削除できない() {
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("下書き");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(approvalRequestMapper.countPendingByTarget("default", "QUOTATION", 1L)).thenReturn(1);

        BusinessException ex = assertThrows(BusinessException.class, () -> quotationService.removeById(1L));
        assertTrue(ex.getMessage().contains("error.quotation.approvalPending"));
        verify(quotationMapper, never()).deleteById(any(java.io.Serializable.class));
    }

    @Test
    void update_行ロックで読んだversionを渡して楽観ロックを進める() {
        // version未設定の更新は承認engineの対象version再検証をすり抜けるため（#325）。
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("下書き");
        current.setVersion(7);
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);

        Quotation edit = valid();
        edit.setId(1L);
        quotationService.updateWithBusinessRules(edit);

        org.mockito.ArgumentCaptor<Quotation> cap = org.mockito.ArgumentCaptor.forClass(Quotation.class);
        verify(quotationMapper).updateById(cap.capture());
        assertEquals(7, cap.getValue().getVersion());
    }
}
