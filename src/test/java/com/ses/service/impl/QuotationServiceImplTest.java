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
    @Mock
    private com.ses.mapper.EngineerMapper engineerMapper;
    @Mock
    private com.ses.mapper.QuotationLineMapper quotationLineMapper;
    @Mock
    private com.ses.mapper.CustomerContactMapper customerContactMapper;
    @Mock
    private com.ses.mapper.SysUserMapper sysUserMapper;
    @Mock
    private com.ses.mapper.ContractMapper contractMapper;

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
        q.setVersion(0);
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
    void approvalSnapshot_案件の無い見積の受注申請は申請時点で409になる() {
        // #994: 契約ドラフトの有無によらず、承認時ではなく申請受付時点で止める。
        Quotation q = new Quotation();
        q.setId(5L);
        q.setCustomerId(1L);
        q.setEngineerId(2L);
        q.setStatus("提出済");
        q.setUnitPrice(new BigDecimal("600000"));
        when(quotationMapper.selectByIdForUpdate(5L)).thenReturn(q);
        when(quotationLineMapper.selectByQuotationId(5L)).thenReturn(java.util.List.of());
        when(engineerMapper.selectById(2L)).thenReturn(new com.ses.entity.Engineer());
        QuotationApprovalAdapter adapter = new QuotationApprovalAdapter(quotationMapper, quotationService,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(com.ses.service.approval.ApprovalOrganizationResolver.class));

        for (boolean createDraft : new boolean[]{false, true}) {
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> adapter.snapshot(5L, java.util.Map.of(
                            "operation", "status", "status", "受注", "createDraft", createDraft)));
            assertEquals(409, ex.getCode());
            assertTrue(ex.getMessage().contains("error.quotation.projectRequired"), ex.getMessage());
        }
        // 提出申請は案件なしでも従来どおり受け付ける（下書き・提出時は任意）。
        q.setStatus("下書き");
        assertNotNull(adapter.snapshot(5L, java.util.Map.of("operation", "status", "status", "提出済")));
    }

    @Test
    void validateStatusChange_遷移不可とドラフトのみ申請の前提も申請時点で止める() {
        Quotation q = new Quotation();
        q.setId(6L);
        q.setCustomerId(1L);
        q.setProjectId(9L);
        q.setEngineerId(2L);
        q.setStatus("下書き");
        when(quotationMapper.selectByIdForUpdate(6L)).thenReturn(q);

        // 下書きから受注への直接遷移は承認適用時まで残さない。
        BusinessException transition = assertThrows(BusinessException.class,
                () -> quotationService.validateStatusChange(6L, "受注", false));
        assertTrue(transition.getMessage().contains("error.quotation.statusTransitionInvalid"));

        // 契約ドラフト生成だけの申請は受注済みでなければ受け付けない。
        BusinessException draft = assertThrows(BusinessException.class,
                () -> quotationService.validateStatusChange(6L, "", true));
        assertTrue(draft.getMessage().contains("error.quotation.notAccepted"));

        // 案件・要員がそろった受注申請は通る。
        q.setStatus("提出済");
        when(quotationLineMapper.selectByQuotationId(6L)).thenReturn(java.util.List.of());
        when(engineerMapper.selectById(2L)).thenReturn(new com.ses.entity.Engineer());
        when(projectMapper.selectById(9L)).thenReturn(new Project());
        quotationService.validateStatusChange(6L, "受注", true);
    }

    @Test
    void conflictBeforeApply_案件の無い旧申請は承認待ちに残さず競合で終端する() {
        // #994 以前に受け付けられた申請（案件なし受注）も、承認で409のまま残さない。
        Quotation q = new Quotation();
        q.setId(7L);
        q.setCustomerId(1L);
        q.setEngineerId(2L);
        q.setStatus("提出済");
        when(quotationMapper.selectByIdForUpdate(7L)).thenReturn(q);
        when(quotationLineMapper.selectByQuotationId(7L)).thenReturn(java.util.List.of());
        when(engineerMapper.selectById(2L)).thenReturn(new com.ses.entity.Engineer());
        QuotationApprovalAdapter adapter = new QuotationApprovalAdapter(quotationMapper, quotationService,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(com.ses.service.approval.ApprovalOrganizationResolver.class));
        com.ses.entity.ApprovalRequest request = com.ses.entity.ApprovalRequest.builder()
                .targetId(7L).payloadJson("{\"status\":\"受注\",\"createDraft\":false}").build();

        assertTrue(adapter.conflictBeforeApply(request));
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
        when(engineerMapper.selectById(4L)).thenReturn(new com.ses.entity.Engineer());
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
        edit.setVersion(7);
        quotationService.updateWithBusinessRules(edit);

        org.mockito.ArgumentCaptor<Quotation> cap = org.mockito.ArgumentCaptor.forClass(Quotation.class);
        verify(quotationMapper).updateById(cap.capture());
        assertEquals(7, cap.getValue().getVersion());
    }

    // ===== #825 明細・取引条件 =====

    private com.ses.entity.QuotationLine line(Long engineerId, String unitPrice,
                                              String min, String max) {
        com.ses.entity.QuotationLine line = new com.ses.entity.QuotationLine();
        line.setEngineerId(engineerId);
        line.setUnitPrice(new BigDecimal(unitPrice));
        line.setSettlementMin(min == null ? null : new BigDecimal(min));
        line.setSettlementMax(max == null ? null : new BigDecimal(max));
        return line;
    }

    @Test
    void save_複数明細は親が先頭行の写しで超過控除を自動算出する() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(engineerMapper.selectById(anyLong())).thenReturn(new com.ses.entity.Engineer());
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(null);
        when(quotationMapper.insert(any(Quotation.class))).thenAnswer(inv -> {
            ((Quotation) inv.getArgument(0)).setId(10L);
            return 1;
        });
        Quotation q = valid();
        q.setUnitPrice(null);
        q.setLines(new java.util.ArrayList<>(java.util.List.of(
                line(2L, "900000", "140", "180"),
                line(3L, "800000", "140", "180"))));

        quotationService.saveWithBusinessRules(q);

        assertEquals(2L, q.getEngineerId());
        assertEquals(new BigDecimal("900000"), q.getUnitPrice());
        assertEquals(new BigDecimal("140"), q.getSettlementHoursMin());
        // 超過=単価÷上限・控除=単価÷下限（円未満切捨て。SettlementCalculatorと一致）
        assertEquals(com.ses.service.billing.SettlementCalculator.overUnitPriceYen(
                new BigDecimal("900000"), new BigDecimal("180")), q.getLines().get(0).getOverUnitPrice());
        assertEquals(new BigDecimal("5000"), q.getLines().get(0).getOverUnitPrice());
        assertEquals(new BigDecimal("6428"), q.getLines().get(0).getUnderUnitPrice());
        assertEquals("上下割", q.getSettlementMethod());
        verify(quotationLineMapper).deletePhysicalByQuotationId(10L);
        verify(quotationLineMapper, times(2)).insert(any(com.ses.entity.QuotationLine.class));
    }

    @Test
    void save_明細未送信の旧クライアントは親項目から1行を作る() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(null);
        when(quotationMapper.insert(any(Quotation.class))).thenAnswer(inv -> {
            ((Quotation) inv.getArgument(0)).setId(11L);
            return 1;
        });
        Quotation q = valid();
        q.setSettlementHoursMin(new BigDecimal("140"));
        q.setSettlementHoursMax(new BigDecimal("180"));

        quotationService.saveWithBusinessRules(q);

        assertEquals(1, q.getLines().size());
        assertEquals(new BigDecimal("700000"), q.getLines().get(0).getUnitPrice());
        assertEquals("金融システム開発", q.getLines().get(0).getWorkDescription());
        verify(quotationLineMapper, times(1)).insert(any(com.ses.entity.QuotationLine.class));
    }

    @Test
    void save_明細0件と精算方式他値と精算単位範囲外と期間逆転は400() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());

        Quotation emptyLines = valid();
        emptyLines.setLines(new java.util.ArrayList<>());
        assertTrue(assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(emptyLines))
                .getMessage().contains("error.quotation.lineRequired"));

        Quotation method = valid();
        method.setSettlementMethod("中割");
        BusinessException methodEx = assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(method));
        assertEquals(400, methodEx.getCode());
        assertTrue(methodEx.getMessage().contains("error.quotation.settlementMethodInvalid"));

        Quotation unit = valid();
        unit.setSettlementUnitMinutes(1441);
        assertTrue(assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(unit))
                .getMessage().contains("error.quotation.settlementUnitMinutesInvalid"));

        Quotation period = valid();
        period.setWorkPeriodFrom(LocalDate.of(2027, 4, 1));
        period.setWorkPeriodTo(LocalDate.of(2027, 3, 31));
        assertTrue(assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(period))
                .getMessage().contains("error.quotation.workPeriodInvalid"));

        Quotation linePrice = valid();
        linePrice.setLines(new java.util.ArrayList<>(java.util.List.of(
                line(null, "-1", null, null))));
        assertTrue(assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(linePrice))
                .getMessage().contains("error.quotation.lineUnitPriceInvalid"));
    }

    @Test
    void save_宛名担当者は同一顧客のみ_自社担当と要員は存在必須() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());

        com.ses.entity.CustomerContact other = new com.ses.entity.CustomerContact();
        other.setCustomerId(999L);
        when(customerContactMapper.selectById(5L)).thenReturn(other);
        Quotation contactMismatch = valid();
        contactMismatch.setContactId(5L);
        assertTrue(assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(contactMismatch))
                .getMessage().contains("error.quotation.contactCustomerMismatch"));

        when(sysUserMapper.selectById(6L)).thenReturn(null);
        Quotation salesMissing = valid();
        salesMissing.setSalesUserId(6L);
        assertTrue(assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(salesMissing))
                .getMessage().contains("error.quotation.salesUserNotFound"));

        when(engineerMapper.selectById(7L)).thenReturn(null);
        Quotation engineerMissing = valid();
        engineerMissing.setLines(new java.util.ArrayList<>(java.util.List.of(
                line(7L, "700000", null, null))));
        assertTrue(assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(engineerMissing))
                .getMessage().contains("error.engineer.notFound"));
    }

    @Test
    void update_未送信の取引条件は保持し明示nullは消える_明細は差し替える() {
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("下書き");
        current.setContactId(5L);
        current.setContractType("準委任契約（SES）");
        current.setWorkLocation("東京都千代田区");
        current.setPaymentTerms("月末締め翌月末払い");
        current.setSettlementUnitMinutes(15);
        current.setShowAgeGender(1);
        current.setIssuedDate(LocalDate.of(2026, 12, 20));
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        com.ses.entity.CustomerContact contact = new com.ses.entity.CustomerContact();
        contact.setCustomerId(1L);
        when(customerContactMapper.selectById(5L)).thenReturn(contact);
        when(engineerMapper.selectById(anyLong())).thenReturn(new com.ses.entity.Engineer());
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);

        Quotation edit = valid();
        edit.setId(1L);
        edit.setWorkLocation(null); // 明示クリア
        edit.setLines(new java.util.ArrayList<>(java.util.List.of(
                line(2L, "900000", "140", "180"),
                line(3L, "800000", "140", "180"))));
        // setter経由の出現記録を、未送信項目が残る形に絞る（DTO経由の部分送信相当）。
        edit.resetPresentAlwaysFields(java.util.Set.of("workLocation"));
        quotationService.updateWithBusinessRules(edit);

        org.mockito.ArgumentCaptor<Quotation> cap = org.mockito.ArgumentCaptor.forClass(Quotation.class);
        verify(quotationMapper).updateById(cap.capture());
        Quotation saved = cap.getValue();
        assertEquals(5L, saved.getContactId(), "未送信の宛名担当者は保持");
        assertEquals("準委任契約（SES）", saved.getContractType());
        assertNull(saved.getWorkLocation(), "明示nullはNULL保存");
        assertEquals("月末締め翌月末払い", saved.getPaymentTerms());
        assertEquals(15, saved.getSettlementUnitMinutes());
        assertEquals(1, saved.getShowAgeGender());
        assertEquals(LocalDate.of(2026, 12, 20), saved.getIssuedDate(), "発行日は編集で変わらない");
        verify(quotationLineMapper).deletePhysicalByQuotationId(1L);
        verify(quotationLineMapper, times(2)).insert(any(com.ses.entity.QuotationLine.class));
    }

    @Test
    void update_明細未送信なら既存の複数行を保持する() {
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("下書き");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(engineerMapper.selectById(anyLong())).thenReturn(new com.ses.entity.Engineer());
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);
        when(quotationLineMapper.selectByQuotationId(1L)).thenReturn(new java.util.ArrayList<>(
                java.util.List.of(line(2L, "900000", "140", "180"),
                        line(3L, "800000", "140", "180"))));

        Quotation edit = valid();
        edit.setId(1L);
        edit.setLines(null);
        edit.resetPresentAlwaysFields(java.util.Set.of());
        quotationService.updateWithBusinessRules(edit);

        assertEquals(2, edit.getLines().size(), "明細未送信で2行目が消えない");
        verify(quotationLineMapper, times(2)).insert(any(com.ses.entity.QuotationLine.class));
    }

    @Test
    void changeStatus_提出済で発行日と宛名snapshotを凍結する() {
        Quotation q = new Quotation();
        q.setId(1L);
        q.setCustomerId(1L);
        q.setContactId(5L);
        q.setStatus("下書き");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(q);
        when(quotationMapper.updateById(any(Quotation.class))).thenReturn(1);
        Customer customer = new Customer();
        customer.setId(1L);
        customer.setCompanyName("株式会社テスト商事");
        customer.setAddress("東京都千代田区1-1");
        when(customerMapper.selectById(1L)).thenReturn(customer);
        com.ses.entity.CustomerContact contact = new com.ses.entity.CustomerContact();
        contact.setCustomerId(1L);
        contact.setDepartment("開発部");
        contact.setName("佐藤花子");
        when(customerContactMapper.selectById(5L)).thenReturn(contact);
        when(issuerProfileService.resolve(null, "QUOTATION")).thenReturn(null);

        quotationService.changeStatus(1L, "提出済");

        assertEquals(LocalDate.now(), q.getIssuedDate());
        assertNotNull(q.getCustomerContactSnapshotJson());
        assertTrue(q.getCustomerContactSnapshotJson().contains("佐藤花子"),
                q.getCustomerContactSnapshotJson());
        assertTrue(q.getCustomerContactSnapshotJson().contains("開発部"));
    }

    @Test
    void changeStatus_受注は全明細行の要員が必須() {
        Quotation q = new Quotation();
        q.setId(1L);
        q.setCustomerId(1L);
        q.setProjectId(9L);
        q.setEngineerId(2L);
        q.setStatus("提出済");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(q);
        com.ses.entity.QuotationLine first = line(2L, "900000", null, null);
        com.ses.entity.QuotationLine second = line(null, "800000", null, null);
        when(quotationLineMapper.selectByQuotationId(1L)).thenReturn(java.util.List.of(first, second));
        when(engineerMapper.selectById(2L)).thenReturn(new com.ses.entity.Engineer());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.changeStatus(1L, "受注"));
        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("error.quotation.engineerRequired"));
    }

    @Test
    void approvalSnapshot_金額は明細合計になる() {
        Quotation q = valid();
        q.setId(1L);
        q.setStatus("下書き");
        q.setUnitPrice(new BigDecimal("900000"));
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(q);
        when(quotationLineMapper.selectByQuotationId(1L)).thenReturn(java.util.List.of(
                line(2L, "900000", null, null), line(3L, "800000", null, null)));
        QuotationApprovalAdapter adapter = new QuotationApprovalAdapter(quotationMapper, quotationService,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(com.ses.service.approval.ApprovalOrganizationResolver.class));
        ReflectionTestUtils.setField(adapter, "quotationLineMapper", quotationLineMapper);

        var snapshot = adapter.snapshot(1L, java.util.Map.of("operation", "status", "status", "提出済"));

        assertEquals(new BigDecimal("1700000"), snapshot.amountSnapshot());
    }

    // ===== #858 項目2・13: 精算方式と契約化済み明細 =====

    @Test
    void save_中間割は超過控除とも中間時間で割った単価を保存する() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(null);
        when(quotationMapper.insert(any(Quotation.class))).thenAnswer(inv -> {
            ((Quotation) inv.getArgument(0)).setId(20L);
            return 1;
        });
        Quotation q = valid();
        q.setSettlementMethod("中間割");
        q.setLines(new java.util.ArrayList<>(java.util.List.of(
                line(null, "800000", "140", "180"))));

        quotationService.saveWithBusinessRules(q);

        assertEquals("中間割", q.getSettlementMethod());
        assertEquals(new BigDecimal("5000"), q.getLines().get(0).getOverUnitPrice());
        assertEquals(new BigDecimal("5000"), q.getLines().get(0).getUnderUnitPrice());
    }

    @Test
    void save_単価0円明細は算出単価0を送り返しても再保存できる() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(null);
        when(quotationMapper.insert(any(Quotation.class))).thenAnswer(inv -> {
            ((Quotation) inv.getArgument(0)).setId(22L);
            return 1;
        });
        Quotation q = valid();
        q.setSettlementMethod("上下割");
        com.ses.entity.QuotationLine zero = line(null, "0", "140", "180");
        // 保存済みの算出結果（0）をそのまま送り返す再保存。直接指定以外は無視して算出し直す。
        zero.setOverUnitPrice(BigDecimal.ZERO);
        zero.setUnderUnitPrice(BigDecimal.ZERO);
        q.setLines(new java.util.ArrayList<>(java.util.List.of(zero)));

        quotationService.saveWithBusinessRules(q);

        assertEquals(0, q.getLines().get(0).getOverUnitPrice().signum());
        assertEquals(0, q.getLines().get(0).getUnderUnitPrice().signum());
    }

    @Test
    void save_直接指定は手入力単価をそのまま保存し欠落と非正値は400() {
        when(customerMapper.selectById(1L)).thenReturn(new Customer());
        when(quotationMapper.selectMaxQuotationNoIncludingDeleted(anyString())).thenReturn(null);
        when(quotationMapper.insert(any(Quotation.class))).thenAnswer(inv -> {
            ((Quotation) inv.getArgument(0)).setId(21L);
            return 1;
        });
        Quotation q = valid();
        q.setSettlementMethod("直接指定");
        com.ses.entity.QuotationLine direct = line(null, "800000", "140", "180");
        direct.setOverUnitPrice(new BigDecimal("6000"));
        direct.setUnderUnitPrice(new BigDecimal("4000"));
        q.setLines(new java.util.ArrayList<>(java.util.List.of(direct)));

        quotationService.saveWithBusinessRules(q);

        assertEquals(new BigDecimal("6000"), q.getLines().get(0).getOverUnitPrice());
        assertEquals(new BigDecimal("4000"), q.getLines().get(0).getUnderUnitPrice());

        // 片方欠落は400
        Quotation missing = valid();
        missing.setSettlementMethod("直接指定");
        com.ses.entity.QuotationLine missingLine = line(null, "800000", "140", "180");
        missingLine.setOverUnitPrice(new BigDecimal("6000"));
        missing.setLines(new java.util.ArrayList<>(java.util.List.of(missingLine)));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(missing));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("error.quotation.directUnitPriceRequired"));

        // 0・負値は400
        Quotation zero = valid();
        zero.setSettlementMethod("直接指定");
        com.ses.entity.QuotationLine zeroLine = line(null, "800000", "140", "180");
        zeroLine.setOverUnitPrice(BigDecimal.ZERO);
        zeroLine.setUnderUnitPrice(new BigDecimal("4000"));
        zero.setLines(new java.util.ArrayList<>(java.util.List.of(zeroLine)));
        assertTrue(assertThrows(BusinessException.class,
                () -> quotationService.saveWithBusinessRules(zero))
                .getMessage().contains("error.quotation.directUnitPriceRequired"));
    }

    @Test
    void updateと削除_契約化済み明細がある見積は理由付き409で拒否する() {
        Quotation current = valid();
        current.setId(1L);
        current.setStatus("提出済");
        when(quotationMapper.selectByIdForUpdate(1L)).thenReturn(current);
        when(contractMapper.countByQuotationOrQuotationLine(1L)).thenReturn(1);

        Quotation edit = valid();
        edit.setId(1L);
        edit.setLines(new java.util.ArrayList<>(java.util.List.of(
                line(null, "800000", "140", "180"))));
        BusinessException updateEx = assertThrows(BusinessException.class,
                () -> quotationService.updateWithBusinessRules(edit));
        assertEquals(409, updateEx.getCode());
        assertTrue(updateEx.getMessage().contains("error.quotation.contractedLineImmutable"));
        // 明細差し替え（物理削除）は実行されない
        verify(quotationLineMapper, never()).deletePhysicalByQuotationId(anyLong());

        BusinessException deleteEx = assertThrows(BusinessException.class,
                () -> quotationService.removeById(1L));
        assertEquals(409, deleteEx.getCode());
        assertTrue(deleteEx.getMessage().contains("error.quotation.contractedLineImmutable"));
    }
}
