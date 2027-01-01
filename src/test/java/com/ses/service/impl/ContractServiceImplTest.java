package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.Project;
import com.ses.entity.Proposal;
import com.ses.entity.SysUser;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EngineerSalesService;
import com.ses.service.EngineerStatusService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.*;

class ContractServiceImplTest {

    private Contract contractFixture() {
        Contract result = new Contract();
        result.setCustomerId(300L);
        result.setProjectId(200L);
        result.setEngineerId(1L);
        result.setVersion(0);
        return result;
    }

    @Mock
    private ContractMapper contractMapper;

    @Mock
    private EngineerStatusService engineerStatusService;

    @Mock
    private EngineerSalesService engineerSalesService;

    @Mock
    private ProjectMapper projectMapper;

    @Mock
    private SysUserMapper sysUserMapper;

    @Mock
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    @Mock
    private com.ses.mapper.ContractPriceHistoryMapper priceHistoryMapper;

    @Mock
    private com.ses.service.compliance.LaborComplianceService laborComplianceService;

    @Mock
    private com.ses.service.AuditLogService auditLogService;

    @Mock
    private com.ses.service.security.ScopeChangeInvalidator scopeChangeInvalidator;

    @Mock
    private com.ses.service.BpComplianceService bpComplianceService;

    @Mock
    private com.ses.service.EngineerBpAffiliationService engineerBpAffiliationService;

    @Mock
    private com.ses.mapper.EngineerMapper engineerMapper;

    @Mock
    private com.ses.mapper.ProjectPositionMapper positionMapper;

    @Mock
    private com.ses.service.staffing.StaffingContractSyncService staffingSync;

    @Mock
    private com.ses.mapper.QuotationLineMapper quotationLineMapper;

    @InjectMocks
    private ContractServiceImpl contractService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("tenant-a");
        org.springframework.test.util.ReflectionTestUtils.setField(contractService, "baseMapper", contractMapper);
        // Mockitoの@InjectMocksはコンストラクタ注入が成功すると、非final(任意注入)フィールドへの
        // フィールド注入を行わない。@Autowired(required=false)のscopeChangeInvalidatorは
        // 明示的に注入する必要がある。
        org.springframework.test.util.ReflectionTestUtils.setField(contractService, "scopeChangeInvalidator", scopeChangeInvalidator);
        when(contractMapper.countOwnedReferencesForTenant(nullable(Long.class), nullable(Long.class),
                nullable(Long.class), eq("tenant-a"))).thenReturn(1L);
        when(contractMapper.selectByIdForUpdateForTenant(anyLong(), eq("tenant-a")))
                .thenAnswer(invocation -> {
                    Contract old = contractMapper.selectByIdForUpdate(invocation.getArgument(0));
                    if (old == null) {
                        old = contractMapper.selectById(invocation.getArgument(0));
                    }
                    if (old != null && old.getVersion() == null) {
                        old.setVersion(0);
                    }
                    return old;
                });
        when(contractMapper.updateById(any(Contract.class))).thenReturn(1);
        // 契約番号の最後の番号は tenant を問わず引く（UNIQUE が DB 全体）ため、各試験は接頭辞だけの
        // selectMaxContractNoIncludingDeleted(prefix) を直接 stub する。
        when(contractMapper.selectByIdForTenant(anyLong(), eq("tenant-a")))
                .thenAnswer(invocation -> {
                    Contract current = contractMapper.selectById(invocation.getArgument(0));
                    if (current == null) {
                        current = new Contract();
                        current.setId(invocation.getArgument(0));
                        current.setVersion(0);
                    }
                    return current;
                });
        when(contractMapper.selectByProposalForTenant(anyLong(), eq("tenant-a")))
                .thenAnswer(invocation -> contractMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Contract>()));
        when(contractMapper.selectByQuotationForTenant(anyLong(), eq("tenant-a")))
                .thenAnswer(invocation -> contractMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Contract>()));
        when(contractMapper.selectByOrderLineForTenant(anyLong(), eq("tenant-a")))
                .thenAnswer(invocation -> contractMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Contract>()));
        when(projectMapper.selectByIdForTenant(anyLong(), eq("tenant-a")))
                .thenAnswer(invocation -> projectMapper.selectById(invocation.getArgument(0)));
        when(positionMapper.selectByIdForTenant(anyLong(), eq("tenant-a")))
                .thenAnswer(invocation -> positionMapper.selectById(invocation.getArgument(0)));
        when(contractMapper.updateByIdForTenant(any(Contract.class), eq("tenant-a"), any()))
                .thenAnswer(invocation -> contractMapper.updateById((Contract) invocation.getArgument(0)));
        when(contractMapper.updateStatusForTenant(anyLong(), eq("tenant-a"), any(), any(), any()))
                .thenReturn(1);
        when(contractMapper.updatePriceOnlyForTenant(anyLong(), eq("tenant-a"), any(), any(), any()))
                .thenReturn(1);
        when(contractMapper.updateRenewalDecisionForTenant(anyLong(), eq("tenant-a"), any(), any()))
                .thenReturn(1);
        when(contractMapper.deleteByIdForTenant(anyLong(), eq("tenant-a"), any()))
                .thenReturn(1);
        when(priceHistoryMapper.selectByContractIdForTenant(anyLong(), eq("tenant-a")))
                .thenAnswer(invocation -> priceHistoryMapper.selectList(
                        new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>()));
        when(workRecordMapper.countConfirmedByContractIdForTenant(anyLong(), anyString(), eq("tenant-a")))
                .thenAnswer(invocation -> workRecordMapper.selectCount(
                        new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>()));
        when(priceHistoryMapper.deleteByContractAndMonthForTenant(anyLong(), anyString(), eq("tenant-a")))
                .thenAnswer(invocation -> priceHistoryMapper.delete(
                        new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>()));
    }

    @AfterEach
    void tearDown() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void generateContractNo_success() {
        LocalDate baseDate = LocalDate.of(2026, 7, 1);
        when(contractMapper.selectMaxContractNoIncludingDeleted("C-202607-")).thenReturn("C-202607-0005");

        String contractNo = contractService.generateContractNo(baseDate);

        assertEquals("C-202607-0006", contractNo);
    }

    @Test
    void saveWithBusinessRules_validateDateError() {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 10));
        contract.setEndDate(LocalDate.of(2026, 7, 5));

        BusinessException exception = assertThrows(BusinessException.class, () -> {
            contractService.saveWithBusinessRules(contract);
        });
        assertEquals("error.contract.endDateInvalid", exception.getMessage());
    }

    @Test
    void saveWithBusinessRules_validateSettlementHoursError() {
        Contract contract = contractFixture();
        contract.setSettlementHoursMin(new BigDecimal("160"));
        contract.setSettlementHoursMax(new BigDecimal("140"));

        BusinessException exception = assertThrows(BusinessException.class, () -> {
            contractService.saveWithBusinessRules(contract);
        });
        assertEquals("error.contract.settlementRangeInvalid", exception.getMessage());
    }

    @Test
    void saveWithBusinessRules_精算方式の検証_未知値は400で直接指定は両単価必須() {
        Contract unknown = contractFixture();
        unknown.setSettlementMethod("固定");
        BusinessException unknownEx = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(unknown));
        assertEquals(400, unknownEx.getCode());
        assertEquals("error.contract.settlementMethodInvalid", unknownEx.getMessage());

        Contract missing = contractFixture();
        missing.setSettlementMethod("直接指定");
        missing.setOverUnitPrice(new BigDecimal("6000"));
        BusinessException missingEx = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(missing));
        assertEquals("error.contract.directUnitPriceRequired", missingEx.getMessage());

        // 原価側は両方指定か両方未設定（片側だけは400）
        Contract costPair = contractFixture();
        costPair.setSettlementMethod("直接指定");
        costPair.setOverUnitPrice(new BigDecimal("6000"));
        costPair.setUnderUnitPrice(new BigDecimal("4000"));
        costPair.setCostOverUnitPrice(new BigDecimal("5000"));
        BusinessException pairEx = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(costPair));
        assertEquals("error.contract.costDirectUnitPricePair", pairEx.getMessage());
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    @Test
    void saveWithBusinessRules_直接指定は単価を保持し上下割では単価を落とす() {
        Contract direct = contractFixture();
        direct.setContractNo("MANUAL-DIRECT");
        direct.setSettlementMethod("直接指定");
        direct.setOverUnitPrice(new BigDecimal("6000"));
        direct.setUnderUnitPrice(new BigDecimal("4000"));
        when(contractMapper.insert(direct)).thenReturn(1);
        contractService.saveWithBusinessRules(direct);
        assertEquals("直接指定", direct.getSettlementMethod());
        assertEquals(new BigDecimal("6000"), direct.getOverUnitPrice());
        assertEquals(new BigDecimal("4000"), direct.getUnderUnitPrice());

        // 中間割・上下割では直接指定単価を保持しない（方式を戻した時に古い単価が残らない）
        Contract midpoint = contractFixture();
        midpoint.setContractNo("MANUAL-MID");
        midpoint.setSettlementMethod("中間割");
        midpoint.setOverUnitPrice(new BigDecimal("6000"));
        midpoint.setUnderUnitPrice(new BigDecimal("4000"));
        when(contractMapper.insert(midpoint)).thenReturn(1);
        contractService.saveWithBusinessRules(midpoint);
        assertEquals("中間割", midpoint.getSettlementMethod());
        assertNull(midpoint.getOverUnitPrice());
        assertNull(midpoint.getUnderUnitPrice());
    }

    @Test
    void saveWithBusinessRules_上下割中間割でも原価側の直接指定単価は保持し片側だけは400() {
        // #993: 売上は上下割・原価は直接指定（超過3000・控除3500）で保存できる。
        for (String method : new String[]{"上下割", "中間割"}) {
            Contract contract = contractFixture();
            contract.setContractNo("MANUAL-COST-" + method);
            contract.setSettlementMethod(method);
            contract.setOverUnitPrice(new BigDecimal("6000"));
            contract.setUnderUnitPrice(new BigDecimal("4000"));
            contract.setCostOverUnitPrice(new BigDecimal("3000"));
            contract.setCostUnderUnitPrice(new BigDecimal("3500"));
            when(contractMapper.insert(contract)).thenReturn(1);

            contractService.saveWithBusinessRules(contract);

            assertEquals(method, contract.getSettlementMethod());
            // 売単価側の直接指定単価は方式どおり保持しないが、原価側は捨てない。
            assertNull(contract.getOverUnitPrice());
            assertNull(contract.getUnderUnitPrice());
            assertEquals(new BigDecimal("3000"), contract.getCostOverUnitPrice());
            assertEquals(new BigDecimal("3500"), contract.getCostUnderUnitPrice());
        }

        // 片側だけ入力したら警告なしで捨てず、両方入力か両方空の検証で止める。
        Contract pair = contractFixture();
        pair.setSettlementMethod("上下割");
        pair.setCostOverUnitPrice(new BigDecimal("3000"));
        BusinessException pairEx = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(pair));
        assertEquals(400, pairEx.getCode());
        assertEquals("error.contract.costDirectUnitPricePair", pairEx.getMessage());

        // 負値・片側0も黙って捨てない。
        Contract invalid = contractFixture();
        invalid.setSettlementMethod("中間割");
        invalid.setCostOverUnitPrice(new BigDecimal("3000"));
        invalid.setCostUnderUnitPrice(BigDecimal.ZERO);
        BusinessException invalidEx = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(invalid));
        assertEquals("error.contract.directUnitPriceInvalid", invalidEx.getMessage());
    }

    @Test
    void saveWithBusinessRules_単価0円明細由来の超過控除0は直接指定以外では無視して落とす() {
        Contract contract = contractFixture();
        contract.setContractNo("MANUAL-ZERO");
        contract.setSettlementMethod("上下割");
        // 単価0円の見積・注文明細から契約化すると算出結果0が渡る。再保存でも拒否しない。
        contract.setOverUnitPrice(BigDecimal.ZERO);
        contract.setUnderUnitPrice(BigDecimal.ZERO);
        contract.setCostOverUnitPrice(BigDecimal.ZERO);
        contract.setCostUnderUnitPrice(BigDecimal.ZERO);
        when(contractMapper.insert(contract)).thenReturn(1);

        contractService.saveWithBusinessRules(contract);

        assertNull(contract.getOverUnitPrice());
        assertNull(contract.getUnderUnitPrice());
        assertNull(contract.getCostOverUnitPrice());
        assertNull(contract.getCostUnderUnitPrice());
    }

    @Test
    void saveWithBusinessRules_successWithAutoNumbering() {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        // 呼び出し側が稼動中を指定しても、新規作成は常に準備中で開始する（状態機械の入口を一本化）。
        contract.setStatus("稼動中");
        contract.setEngineerId(100L);

        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(contract)).thenReturn(1);

        contractService.saveWithBusinessRules(contract);

        assertEquals("C-202607-0001", contract.getContractNo());
        // 新規契約は必ず準備中で作成される。
        assertEquals("準備中", contract.getStatus());
        verify(contractMapper, times(1)).insert(contract);
        // 準備中で作成されるため、作成時点では要員を稼動中にしない（稼動中への遷移は状態変更API経由）。
        verify(engineerStatusService, never()).onContractActive(any());
    }

    @Test
    void saveWithBusinessRules_defaultsBlankContractTypeToQuasiMandate() {
        Contract contract = contractFixture();
        contract.setContractNo("MANUAL-001");
        contract.setContractType(" ");
        when(contractMapper.insert(contract)).thenReturn(1);

        contractService.saveWithBusinessRules(contract);

        assertEquals("準委任", contract.getContractType());
        verify(contractMapper, times(1)).insert(contract);
    }

    @Test
    void saveWithBusinessRules_retryOnDuplicateKeyException() {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString()))
            .thenReturn("C-202607-0001")
            .thenReturn("C-202607-0002");
        when(contractMapper.insert(contract))
            .thenThrow(new DuplicateKeyException("Duplicate"))
            .thenReturn(1);

        contractService.saveWithBusinessRules(contract);

        assertEquals("C-202607-0003", contract.getContractNo());
        verify(contractMapper, times(2)).insert(contract);
    }

    // ===== 一意の制約ごとの扱い（ENT-CONTRACT-NO）: 再試行するのは契約番号の衝突だけ =====

    /** Spring の翻訳と同じく、driver の一意制約違反（{@link java.sql.SQLIntegrityConstraintViolationException}）を原因に持つ例外。 */
    private static DuplicateKeyException mysqlDuplicate(String key) {
        return new DuplicateKeyException("### SQL: INSERT INTO t_contract (contract_no, proposal_id, order_line_id, "
                + "renewed_from_contract_id) VALUES (?, ?, ?, ?)",
                new java.sql.SQLIntegrityConstraintViolationException(
                        "Duplicate entry '1' for key '" + key + "'", "23000", 1062));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.CsvSource({
            "t_contract.uk_contract_active_proposal, error.contract.proposalAlreadyContracted",
            "t_contract.uk_contract_active_renewal_source, error.contract.renewalAlreadyCreated",
            "t_contract.uk_contract_order_line, error.contract.orderLineAlreadyContracted",
            "uk_contract_active_proposal, error.contract.proposalAlreadyContracted"
    })
    void saveWithBusinessRules_契約番号以外の一意の制約に当たったら再試行せず原因ごとのエラーにする(String key, String messageKey) {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        contract.setProposalId(10L);
        contract.setRenewedFromContractId(20L);
        contract.setOrderLineId(30L);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn("C-202607-0001");
        when(contractMapper.insert(contract)).thenThrow(mysqlDuplicate(key));
        // 注文明細の一意に当たっても、勝者の契約が見えなければ（論理削除した契約など）返す物は無い
        when(contractMapper.selectByOrderLineForUpdateForTenant(30L, "tenant-a")).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(contract));

        assertEquals(messageKey, ex.getMessage());
        assertEquals(409, ex.getCode());
        verify(contractMapper, times(1)).insert(contract);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"t_contract.contract_no", "contract_no", "PRIMARY"})
    void saveWithBusinessRules_契約番号の衝突と取り出せない制約は新しい番号で再試行する(String key) {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        contract.setProposalId(10L);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString()))
                .thenReturn("C-202607-0001")
                .thenReturn("C-202607-0002");
        when(contractMapper.insert(contract))
                .thenThrow(mysqlDuplicate(key))
                .thenReturn(1);

        contractService.saveWithBusinessRules(contract);

        assertEquals("C-202607-0003", contract.getContractNo());
        verify(contractMapper, times(2)).insert(contract);
    }

    @Test
    void saveWithBusinessRules_注文明細の一意に当たり勝者が見えれば以前の通り投げ直して呼出元が勝者を返す() {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        contract.setOrderLineId(30L);
        Contract winner = new Contract();
        winner.setId(900L);
        DuplicateKeyException duplicate = mysqlDuplicate("t_contract.uk_contract_order_line");
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(contract)).thenThrow(duplicate);
        when(contractMapper.selectByOrderLineForUpdateForTenant(30L, "tenant-a")).thenReturn(winner);

        DuplicateKeyException thrown = assertThrows(DuplicateKeyException.class,
                () -> contractService.saveWithBusinessRules(contract));

        assertSame(duplicate, thrown);
        verify(contractMapper, times(1)).insert(contract);
    }

    @Test
    void saveWithBusinessRules_手で入れた番号が既にあれば番号の重複のエラーにする() {
        Contract contract = contractFixture();
        contract.setContractNo("MANUAL-001");
        when(contractMapper.insert(contract)).thenThrow(mysqlDuplicate("t_contract.contract_no"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(contract));

        assertEquals("error.contract.numberDuplicate", ex.getMessage());
        assertEquals(409, ex.getCode());
        verify(contractMapper, times(1)).insert(contract);
    }

    @Test
    void saveWithBusinessRules_手で入れた番号の保存で提案の一意に当たれば提案のエラーにし取り出せなければそのまま投げる() {
        Contract withProposal = contractFixture();
        withProposal.setContractNo("MANUAL-002");
        withProposal.setProposalId(10L);
        when(contractMapper.insert(withProposal)).thenThrow(mysqlDuplicate("t_contract.uk_contract_active_proposal"));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(withProposal));
        assertEquals("error.contract.proposalAlreadyContracted", ex.getMessage());

        Contract unknown = contractFixture();
        unknown.setContractNo("MANUAL-003");
        DuplicateKeyException duplicate = new DuplicateKeyException("Duplicate");
        when(contractMapper.insert(unknown)).thenThrow(duplicate);
        assertSame(duplicate, assertThrows(DuplicateKeyException.class,
                () -> contractService.saveWithBusinessRules(unknown)));
    }

    // ===== review（50dfaca0）F1・F5: 同時の採番の衝突 =====

    @Test
    void createDraftFromSalesOrderLine_契約番号の一意が報告されても注文明細の勝者が見えれば勝者を返す() {
        // 同じ注文明細を2つの tx が同時に契約化すると、両方が同じ snapshot から同じ番号を作り、MySQL は先に確かめる
        // contract_no の一意を報告する（uk_contract_order_line ではない）。直す前（50dfaca0）は勝者を探さず、同じ番号で
        // 3回再試行して numberGenerateFailed になった（ConcurrentContractizationTest が MySQL で落ちた）。
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(700L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        line.setUnitPrice(new BigDecimal("650000"));
        line.setLineNo(1);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(70L);
        order.setOrderNo("O-70");
        order.setCustomerId(4L);
        Project project = new Project();
        project.setCustomerId(4L);
        Contract winner = new Contract();
        winner.setId(900L);
        winner.setOrderLineId(700L);
        when(contractMapper.selectByOrderLineForTenant(700L, "tenant-a")).thenReturn(null);
        when(contractMapper.selectByOrderLineForUpdateForTenant(700L, "tenant-a")).thenReturn(winner);
        when(projectMapper.selectById(9L)).thenReturn(project);
        when(engineerSalesService.findPrimarySalesUserId(2L)).thenReturn(null);
        // snapshot の最後の番号は勝者の番号を含まない
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenThrow(mysqlDuplicate("t_contract.contract_no"));
        clearInvocations(contractMapper);

        Contract result = contractService.createDraftFromSalesOrderLine(line, order);

        assertEquals(900L, result.getId());
        verify(contractMapper, times(1)).insert(any(Contract.class));
    }

    @Test
    void saveWithBusinessRules_契約番号の一意と注文明細の勝者が見えれば再試行せず投げ直す() {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        contract.setOrderLineId(30L);
        Contract winner = new Contract();
        winner.setId(900L);
        DuplicateKeyException duplicate = mysqlDuplicate("t_contract.contract_no");
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(contract)).thenThrow(duplicate);
        when(contractMapper.selectByOrderLineForUpdateForTenant(30L, "tenant-a")).thenReturn(winner);

        assertSame(duplicate, assertThrows(DuplicateKeyException.class,
                () -> contractService.saveWithBusinessRules(contract)));
        verify(contractMapper, times(1)).insert(contract);
    }

    @Test
    void saveWithBusinessRules_最後の番号がsnapshotで変わらなくても当たった番号の次で再試行する() {
        // REPEATABLE READ の snapshot では、他の tx が後から確定した番号が最後の番号に見えない（毎回同じ値を返す）
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        java.util.Set<String> committedByOthers = java.util.Set.of("C-202607-0002", "C-202607-0003");
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn("C-202607-0001");
        java.util.List<String> tried = new java.util.ArrayList<>();
        when(contractMapper.insert(contract)).thenAnswer(invocation -> {
            String no = ((Contract) invocation.getArgument(0)).getContractNo();
            tried.add(no);
            if (committedByOthers.contains(no)) {
                throw mysqlDuplicate("t_contract.contract_no");
            }
            return 1;
        });

        contractService.saveWithBusinessRules(contract);

        assertEquals(java.util.List.of("C-202607-0002", "C-202607-0003", "C-202607-0004"), tried);
        assertEquals("C-202607-0004", contract.getContractNo());
    }

    @Test
    void nextContractNoForAttempt_読んだ番号が当たった番号より大きくなければ当たった番号の次にする() {
        assertEquals("C-202607-0002", ContractServiceImpl.nextContractNoForAttempt("C-202607-0002", null));
        assertEquals("C-202607-0003", ContractServiceImpl.nextContractNoForAttempt("C-202607-0002", "C-202607-0002"));
        assertEquals("C-202607-0006", ContractServiceImpl.nextContractNoForAttempt("C-202607-0002", "C-202607-0005"));
        // 最後の番号が新しく読めた（別の tx で読んだ等）なら、その次を使う
        assertEquals("C-202607-0009", ContractServiceImpl.nextContractNoForAttempt("C-202607-0009", "C-202607-0005"));
    }

    // ===== review（50dfaca0）F2・F4: 手で入れた番号 =====

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
            "C-202607-０００５|C-202607-0005",
            "　Ｃ－２０２６０７－０００６ |C-202607-0006",
            "MANUAL-001 |MANUAL-001",
            "ＣＴＲ－１００|CTR-100"
    })
    void saveWithBusinessRules_手で入れた番号は全角と前後の空白を正規化して保存する(String input, String stored) {
        Contract contract = contractFixture();
        contract.setContractNo(input);
        when(contractMapper.insert(contract)).thenReturn(1);

        contractService.saveWithBusinessRules(contract);

        assertEquals(stored, contract.getContractNo());
        verify(contractMapper, never()).selectMaxContractNoIncludingDeleted(anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "C-2026-001", "c-202607-0005", "C-202607-0005\u200B", "C-202607-00051", "C-202607-ABCD", "C-20260-70005"})
    void saveWithBusinessRules_C_で始まるのに採番の形でない番号は400で拒む(String raw) {
        Contract contract = contractFixture();
        // 3 \u3064\u76EE\u306E\u5024\u306E\u672B\u5C3E\u306F\u3001Java \u306E\u5B57\u53E5\u306E\u6BB5\u968E\u3067\u5E45\u306E\u7121\u3044\u7A7A\u767D\uFF08U+200B\u3002\u7167\u5408\u9806\u5E8F\u3067\u306F\u7121\u8996\u3055\u308C\u3046\u308B\u6587\u5B57\uFF09\u306B\u306A\u308B
        contract.setContractNo(raw);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(contract));

        assertEquals("error.contract.numberFormatInvalid", ex.getMessage());
        assertEquals(400, ex.getCode());
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    @Test
    void saveWithBusinessRules_空白だけの番号は採番に任せる() {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        contract.setContractNo(" 　");
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(contract)).thenReturn(1);

        contractService.saveWithBusinessRules(contract);

        assertEquals("C-202607-0001", contract.getContractNo());
    }

    private Contract lockedOldContract(String contractNo) {
        Contract old = contractFixture();
        old.setId(1L);
        old.setVersion(2);
        old.setStatus("準備中");
        old.setContractNo(contractNo);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        return old;
    }

    private Contract updateRequest(String contractNo) {
        Contract update = contractFixture();
        update.setId(1L);
        update.setVersion(2);
        update.setContractNo(contractNo);
        return update;
    }

    @Test
    void updateWithBusinessRules_手で入れた番号を正規化し形の違う新しい番号は拒み今の番号のままなら受ける() {
        lockedOldContract("C-2026-001");
        Contract normalized = updateRequest("C-202607-０００９");
        when(contractMapper.updateById(normalized)).thenReturn(1);
        contractService.updateWithBusinessRules(normalized);
        assertEquals("C-202607-0009", normalized.getContractNo());

        Contract malformed = updateRequest("C-2026-002");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.updateWithBusinessRules(malformed));
        assertEquals("error.contract.numberFormatInvalid", ex.getMessage());
        verify(contractMapper, never()).updateById(malformed);

        // 形の違う古い番号のままの更新は、番号を変えないので確かめない
        Contract unchanged = updateRequest(" C-2026-001 ");
        when(contractMapper.updateById(unchanged)).thenReturn(1);
        contractService.updateWithBusinessRules(unchanged);
        assertEquals("C-2026-001", unchanged.getContractNo());

        // 番号を送らなければ今の番号を保つ
        Contract absent = updateRequest(null);
        when(contractMapper.updateById(absent)).thenReturn(1);
        contractService.updateWithBusinessRules(absent);
        assertEquals("C-2026-001", absent.getContractNo());
    }

    @Test
    void updateWithBusinessRules_別の契約の番号に変えると409にし取り出せない一意はそのまま投げる() {
        lockedOldContract("C-202607-0001");
        Contract duplicateNo = updateRequest("C-202607-0002");
        when(contractMapper.updateById(duplicateNo)).thenThrow(mysqlDuplicate("t_contract.contract_no"));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.updateWithBusinessRules(duplicateNo));
        assertEquals("error.contract.numberDuplicate", ex.getMessage());
        assertEquals(409, ex.getCode());

        Contract proposal = updateRequest(null);
        proposal.setProposalId(10L);
        when(contractMapper.updateById(proposal)).thenThrow(mysqlDuplicate("t_contract.uk_contract_active_proposal"));
        assertEquals("error.contract.proposalAlreadyContracted", assertThrows(BusinessException.class,
                () -> contractService.updateWithBusinessRules(proposal)).getMessage());

        Contract unknown = updateRequest(null);
        DuplicateKeyException duplicate = new DuplicateKeyException("Duplicate");
        when(contractMapper.updateById(unknown)).thenThrow(duplicate);
        assertSame(duplicate, assertThrows(DuplicateKeyException.class,
                () -> contractService.updateWithBusinessRules(unknown)));
    }

    @Test
    void createDraft_見えない契約が提案_見積_注文明細を使っていれば作らずに原因ごとのエラーにする() {
        when(contractMapper.selectByProposalForTenant(11L, "tenant-a")).thenReturn(null);
        when(contractMapper.countActiveByProposalIncludingHidden(11L)).thenReturn(1);
        Proposal proposal = new Proposal();
        proposal.setId(11L);
        proposal.setProjectId(12L);
        BusinessException byProposal = assertThrows(BusinessException.class,
                () -> contractService.createDraftFromProposal(proposal));
        assertEquals("error.contract.proposalAlreadyContracted", byProposal.getMessage());
        assertEquals(409, byProposal.getCode());

        when(contractMapper.selectByQuotationForTenant(21L, "tenant-a")).thenReturn(null);
        when(contractMapper.countActiveByQuotationIncludingHidden(21L)).thenReturn(1);
        BusinessException byQuotation = assertThrows(BusinessException.class,
                () -> contractService.createDraftFromQuotation(quotation(21L, 2L, 9L, 4L, new BigDecimal("650000"))));
        assertEquals("error.contract.quotationAlreadyContracted", byQuotation.getMessage());

        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(31L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setCustomerId(4L);
        when(contractMapper.selectByOrderLineForTenant(31L, "tenant-a")).thenReturn(null);
        when(contractMapper.countByOrderLineIncludingHidden(31L)).thenReturn(1);
        BusinessException byOrderLine = assertThrows(BusinessException.class,
                () -> contractService.createDraftFromSalesOrderLine(line, order));
        assertEquals("error.contract.orderLineAlreadyContracted", byOrderLine.getMessage());

        verify(contractMapper, never()).insert(any(Contract.class));
    }

    @Test
    void saveWithBusinessRules_rejectsProjectCustomerMismatch() {
        Contract contract = contractFixture();
        contract.setProjectId(10L);
        contract.setCustomerId(20L);
        Project project = new Project();
        project.setCustomerId(21L);
        when(projectMapper.selectById(10L)).thenReturn(project);
        when(contractMapper.countOwnedReferencesForTenant(20L, 10L, 1L, "tenant-a")).thenReturn(0L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(contract));

        assertEquals("error.contract.projectCustomerMismatch", ex.getMessage());
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    @Test
    void saveWithBusinessRules_rejectsInactiveSalesUser() {
        Contract contract = contractFixture();
        contract.setSalesUserId(30L);
        SysUser salesUser = new SysUser();
        salesUser.setRole("営業");
        salesUser.setStatus(0);
        when(sysUserMapper.selectById(30L)).thenReturn(salesUser);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(contract));

        assertEquals("error.contract.salesUserInvalid", ex.getMessage());
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    @Test
    void generateContractNo_successAfterLogicalDelete() {
        // (a) C-YYYYMM-0002 を論理削除後の新規作成が一発成功し 0003 が振られる
        LocalDate baseDate = LocalDate.of(2026, 7, 1);
        when(contractMapper.selectMaxContractNoIncludingDeleted("C-202607-")).thenReturn("C-202607-0002");

        String contractNo = contractService.generateContractNo(baseDate);
        assertEquals("C-202607-0003", contractNo);
    }

    @Test
    void generateContractNo_successAfter4LogicalDeletes() {
        // (b) 同月4件削除後でも新規作成が成功する
        LocalDate baseDate = LocalDate.of(2026, 7, 1);
        when(contractMapper.selectMaxContractNoIncludingDeleted("C-202607-")).thenReturn("C-202607-0004");

        String contractNo = contractService.generateContractNo(baseDate);
        assertEquals("C-202607-0005", contractNo);
    }

    @Test
    void generateContractNo_successWhenZeroContracts() {
        // (c) 当月契約ゼロなら 0001
        LocalDate baseDate = LocalDate.of(2026, 7, 1);
        when(contractMapper.selectMaxContractNoIncludingDeleted("C-202607-")).thenReturn(null);

        String contractNo = contractService.generateContractNo(baseDate);
        assertEquals("C-202607-0001", contractNo);
    }

    @Test
    void updateWithBusinessRules_releaseIfIdleWhenStatusEnds() {
        Contract oldContract = new Contract();
        oldContract.setId(1L);
        oldContract.setStatus("稼動中");
        oldContract.setEngineerId(200L);

        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(oldContract);

        contractService.changeStatus(1L, "終了", null);

        verify(engineerStatusService, times(1)).releaseIfIdle(200L);
    }

    @Test
    void updateWithBusinessRules_activeContractEngineerChangeRecalculatesBothEngineers() {
        Contract oldContract = new Contract();
        oldContract.setId(1L);
        oldContract.setStatus("稼動中");
        oldContract.setEngineerId(100L);

        Contract newContract = contractFixture();
        newContract.setVersion(0);
        newContract.setId(1L);
        newContract.setStatus("稼動中");
        newContract.setEngineerId(200L);

        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(oldContract);
        when(contractMapper.updateById(newContract)).thenReturn(1);

        contractService.updateWithBusinessRules(newContract);

        verify(engineerStatusService).releaseIfIdle(100L);
        verify(engineerStatusService).onContractActive(200L);
    }

    @Test
    void updateWithBusinessRules_engineerChangeAndEndReleasesOldEngineerOnly() {
        Contract oldContract = new Contract();
        oldContract.setId(1L);
        oldContract.setStatus("稼動中");
        oldContract.setEngineerId(100L);

        Contract newContract = contractFixture();
        newContract.setVersion(0);
        newContract.setId(1L);
        newContract.setStatus("終了");
        newContract.setEngineerId(200L);

        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(oldContract);
        when(contractMapper.updateById(newContract)).thenReturn(1);

        contractService.updateWithBusinessRules(newContract);

        verify(engineerStatusService).releaseIfIdle(100L);
        verify(engineerStatusService, never()).releaseIfIdle(200L);
        verify(engineerStatusService).onContractActive(200L);
    }

    @Test
    void updateWithBusinessRules_activatesEngineerWhenStatusBecomesActive() {
        Contract oldContract = new Contract();
        oldContract.setId(1L);
        oldContract.setStatus("準備中");
        oldContract.setEngineerId(300L);

        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(oldContract);

        contractService.changeStatus(1L, "稼動中", null);

        // 更新経由の 準備中→稼動中 でも要員を稼動中に連動させること
        verify(engineerStatusService, times(1)).onContractActive(300L);
    }

    @Test
    void updateWithBusinessRules_退職済み担当のまま更新できる() {
        // 既存契約の担当営業(退職済み)を変更しない更新は、在職チェックを免除して通す。
        Contract old = contractFixture();
        old.setId(1L);
        old.setStatus("稼動中");
        old.setEngineerId(100L);
        old.setSalesUserId(99L);

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(1L);
        update.setStatus("稼動中");
        update.setEngineerId(100L);
        update.setSalesUserId(99L); // 同一(退職済みだが変更なし)

        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        when(contractMapper.updateById(update)).thenReturn(1);

        contractService.updateWithBusinessRules(update);

        // 在職チェック(sysUserMapper参照)は行われない
        verify(sysUserMapper, never()).selectById(any());
        verify(contractMapper, times(1)).updateById(update);
    }

    @Test
    void updateWithBusinessRules_退職済み担当への変更は拒否される() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setStatus("稼動中");
        old.setSalesUserId(null); // 元は未設定

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(1L);
        update.setStatus("稼動中");
        update.setSalesUserId(99L); // 退職済み営業へ変更

        SysUser inactive = new SysUser();
        inactive.setRole("営業");
        inactive.setStatus(0); // 退職(無効)
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        when(sysUserMapper.selectById(99L)).thenReturn(inactive);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.updateWithBusinessRules(update));
        assertEquals("error.contract.salesUserInvalid", ex.getMessage());
        verify(contractMapper, never()).updateById(any(Contract.class));
    }

    @Test
    void updateWithBusinessRules_notFoundThrowsBusinessException() {
        Contract newContract = contractFixture();
        newContract.setVersion(0);
        newContract.setId(999L);
        newContract.setStatus("稼動中");

        when(contractMapper.selectByIdForUpdate(999L)).thenReturn(null);

        org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> contractService.updateWithBusinessRules(newContract));
    }

    @Test
    void updateWithBusinessRules_version不一致は409で更新しない() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setVersion(2);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);

        Contract update = contractFixture();
        update.setId(1L);
        update.setVersion(1);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.updateWithBusinessRules(update));

        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessage());
        verify(contractMapper, never()).updateById(any(Contract.class));
    }

    @Test
    void updateWithBusinessRules_version付き更新の更新件数0は409() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setVersion(2);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(1L);
        update.setVersion(2);
        when(contractMapper.updateById(update)).thenReturn(0);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.updateWithBusinessRules(update));

        assertEquals(409, ex.getCode());
        verify(contractMapper).updateById(update);
    }

    // ===== R2: 解約日つき状態遷移 =====

    private Contract activeContract(Long id, LocalDate startDate, LocalDate endDate) {
        Contract c = new Contract();
        c.setId(id);
        c.setStatus("稼動中");
        c.setStartDate(startDate);
        c.setEndDate(endDate);
        c.setEngineerId(500L);
        return c;
    }

    @Test
    void changeStatus_cancelRequiresCancelDate() {
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), null);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.changeStatus(1L, "解約", null));
        assertEquals("error.contract.cancelDateRequired", ex.getMessage());
        verify(contractMapper, never()).updateById(any(Contract.class));
    }

    @Test
    void changeStatus_cancelDateBeforeStartRejected() {
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), null);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.changeStatus(1L, "解約", LocalDate.of(2026, 3, 31)));
        assertEquals("error.contract.cancelDateInvalid", ex.getMessage());
        verify(contractMapper, never()).updateById(any(Contract.class));
    }

    @Test
    void changeStatus_準備中の契約は開始日より前の解約日で取りやめできる() {
        // #1084: 始まる前に取りやめた契約は、1日派遣した扱いにしない。
        Contract c = activeContract(1L, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 11, 30));
        c.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        contractService.changeStatus(1L, "解約", LocalDate.of(2026, 7, 31));

        assertEquals("解約", c.getStatus());
        assertEquals(LocalDate.of(2026, 7, 31), c.getEndDate());
        assertTrue(c.getEndDate().isBefore(c.getStartDate()));
    }

    @Test
    void saveWithBusinessRules_BP要員の派遣契約は登録できない() {
        // #1081: 派遣の雇用条件登録と同じ文言で断る。
        Contract contract = contractFixture();
        contract.setContractType("派遣");
        com.ses.entity.Engineer bp = new com.ses.entity.Engineer();
        bp.setId(1L);
        bp.setEmploymentType("BP");
        when(engineerMapper.selectById(1L)).thenReturn(bp);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.saveWithBusinessRules(contract));
        assertEquals(400, ex.getCode());
        assertEquals("dispatchEmployment.error.bpNotAllowed", ex.getMessage());
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    @Test
    void changeStatus_cancelOverwritesEndDate() {
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 12, 31));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        when(contractMapper.updateById(any(Contract.class))).thenReturn(1);

        contractService.changeStatus(1L, "解約", LocalDate.of(2026, 7, 15));

        assertEquals(LocalDate.of(2026, 7, 15), c.getEndDate());
        assertEquals("解約", c.getStatus());
        verify(engineerStatusService, times(1)).releaseIfIdle(500L);
    }

    @Test
    void changeStatus_cancelDateAfterExistingEndDateRejected() {
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 8, 31));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.changeStatus(1L, "解約", LocalDate.of(2026, 9, 30)));
        assertEquals("error.contract.cancelDateAfterEnd", ex.getMessage());
        verify(contractMapper, never()).updateById(any(Contract.class));
    }

    @Test
    void changeStatus_解約日より後に確定済みの月があれば解約できない() {
        // #630: 2027-02・03が確定／請求済みのまま2027-01-31解約が通っていた。
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        when(workRecordMapper.selectSettledMonthsAfterForTenant(1L, "2027-01", "tenant-a"))
                .thenReturn(java.util.List.of("2027-02", "2027-03"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.changeStatus(1L, "解約", LocalDate.of(2027, 1, 31)));
        assertEquals("error.contract.cancelHasSettledMonths", ex.getMessage());
        assertEquals("2027-02, 2027-03", ex.getArgs()[0]);
        verify(contractMapper, never()).updateStatusForTenant(anyLong(), any(), any(), any(), any());
        assertEquals("稼動中", c.getStatus());
    }

    @Test
    void validateStatusChange_解約日なしと開始日前と確定済み月を申請時に弾く() {
        // #631/#630: 承認時ではなく申請受付時に同じ検査で弾く。
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        assertEquals("error.contract.cancelDateRequired", assertThrows(BusinessException.class,
                () -> contractService.validateStatusChange(1L, "解約", null)).getMessage());
        assertEquals("error.contract.cancelDateInvalid", assertThrows(BusinessException.class,
                () -> contractService.validateStatusChange(1L, "解約", LocalDate.of(2026, 3, 31))).getMessage());

        when(workRecordMapper.selectSettledMonthsAfterForTenant(1L, "2027-01", "tenant-a"))
                .thenReturn(java.util.List.of("2027-02"));
        assertEquals("error.contract.cancelHasSettledMonths", assertThrows(BusinessException.class,
                () -> contractService.validateStatusChange(1L, "解約", LocalDate.of(2027, 1, 31))).getMessage());
    }

    @Test
    void validatePriceRevision_適用開始月なしと負の単価を申請時に弾く() {
        // #631: どちらも申請は200で、承認時に初めて400になっていた。
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), null);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        assertEquals("error.contract.priceRevision.invalidMonth", assertThrows(BusinessException.class,
                () -> contractService.validatePriceRevision(1L, null,
                        new BigDecimal("850000"), new BigDecimal("620000"))).getMessage());
        assertEquals("error.contract.priceRevision.invalidAmount", assertThrows(BusinessException.class,
                () -> contractService.validatePriceRevision(1L, "2026-08",
                        new BigDecimal("-1"), new BigDecimal("620000"))).getMessage());
        assertEquals("error.contract.priceRevision.beforeStart", assertThrows(BusinessException.class,
                () -> contractService.validatePriceRevision(1L, "2026-03",
                        new BigDecimal("850000"), new BigDecimal("620000"))).getMessage());
        // 条件を満たす改定は通る（書き込みはしない）。
        contractService.validatePriceRevision(1L, "2026-08",
                new BigDecimal("850000"), new BigDecimal("620000"));
        verify(priceHistoryMapper, never()).insert(any(com.ses.entity.ContractPriceHistory.class));
    }

    @Test
    void changeStatus_終了で明示した実終了日へend_dateを寄せる() {
        // #768: 終了日より前に終えた契約が将来の end_date を残すと、終了後の月が
        // 稼働に数えられる。明示日があればそれを実終了日として書く。
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 12, 31));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        contractService.changeStatus(1L, "終了", LocalDate.of(2026, 7, 15));

        assertEquals(LocalDate.of(2026, 7, 15), c.getEndDate());
        assertEquals("終了", c.getStatus());
        verify(contractMapper).updateStatusForTenant(1L, "tenant-a", 0, "終了",
                LocalDate.of(2026, 7, 15));
    }

    @Test
    void changeStatus_終了日より前の終了は承認日へend_dateを寄せる() {
        // #768 の再現形: 終了日が将来の契約を日付未指定で「終了」にすると、
        // end_date は承認日（業務日）になり、翌月以降は稼働に数えない。
        LocalDate today = LocalDate.now();
        Contract c = activeContract(1L, today.minusMonths(6), today.plusMonths(2));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        contractService.changeStatus(1L, "終了", null);

        assertTrue(c.getEndDate().equals(today) || c.getEndDate().equals(LocalDate.now()),
                "end_date は承認日であること: " + c.getEndDate());
        assertEquals("終了", c.getStatus());
    }

    @Test
    void changeStatus_同月内の終了は日付未指定なら元の終了日を残す() {
        // #768 review: 月末前に事務処理しただけで end_date が業務日へ前倒し
        // されると、その月の残りの日の日次入力が期間外で拒否される。
        // 未指定かつ業務日と元の終了日が同月なら元の終了日を残す。
        LocalDate today = LocalDate.now();
        LocalDate endDate = java.time.YearMonth.from(today).atEndOfMonth();
        Contract c = activeContract(1L, endDate.minusMonths(6), endDate);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        contractService.changeStatus(1L, "終了", null);

        assertEquals(endDate, c.getEndDate());
        assertEquals("終了", c.getStatus());
        // 短縮していないため確定済み月の検査は走らない。
        verify(workRecordMapper, never()).selectSettledMonthsAfterForTenant(anyLong(), any(), any());
    }

    @Test
    void changeStatus_跨月の終了は日付未指定なら業務日へ短縮する() {
        // #768: 終了月より前の月に終えた契約は、未指定でも業務日へ寄せて
        // 翌月以降を稼働・売上に数えない（同月防御で跨月まで止めない）。
        LocalDate today = LocalDate.now();
        Contract c = activeContract(1L, today.minusMonths(6),
                today.plusMonths(2).withDayOfMonth(15));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        contractService.changeStatus(1L, "終了", null);

        assertTrue(c.getEndDate().equals(today) || c.getEndDate().equals(LocalDate.now()),
                "end_date は業務日であること: " + c.getEndDate());
        assertEquals("終了", c.getStatus());
    }

    @Test
    void changeStatus_同月内でも明示した実終了日は尊重する() {
        // #768 review: 画面で実終了日を明示した場合は同月内でもその日へ
        // 短縮する（防御は未指定経路だけに効かせる）。
        LocalDate endDate = java.time.YearMonth.now().atEndOfMonth();
        LocalDate explicit = endDate.minusDays(1);
        Contract c = activeContract(1L, endDate.minusMonths(6), endDate);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        contractService.changeStatus(1L, "終了", explicit);

        assertEquals(explicit, c.getEndDate());
        assertEquals("終了", c.getStatus());
        verify(contractMapper).updateStatusForTenant(1L, "tenant-a", 0, "終了", explicit);
    }

    @Test
    void changeStatus_満了後の終了は元の終了日を残す() {
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 12, 31));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        // 承認日が終了日より後（満了後の後付け終了）でも終了日は延ばさない。
        // 実行日が2026-12-31以前の間は明示日で同じ形を作る。
        contractService.changeStatus(1L, "終了", LocalDate.of(2026, 12, 31));

        assertEquals(LocalDate.of(2026, 12, 31), c.getEndDate());
        // 短縮していないため確定済み月の検査は走らない。
        verify(workRecordMapper, never()).selectSettledMonthsAfterForTenant(anyLong(), any(), any());
    }

    @Test
    void changeStatus_実終了日より後に確定済みの月があれば終了できない() {
        // #768: 短縮で請求書だけが契約期間外に残る形は解約（#630）と同じく止める。
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        when(workRecordMapper.selectSettledMonthsAfterForTenant(1L, "2027-01", "tenant-a"))
                .thenReturn(java.util.List.of("2027-02"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.changeStatus(1L, "終了", LocalDate.of(2027, 1, 31)));
        assertEquals("error.contract.endHasSettledMonths", ex.getMessage());
        assertEquals("2027-02", ex.getArgs()[0]);
        verify(contractMapper, never()).updateStatusForTenant(anyLong(), any(), any(), any(), any());
        assertEquals("稼動中", c.getStatus());
        assertEquals(LocalDate.of(2027, 3, 31), c.getEndDate());
    }

    @Test
    void validateStatusChange_終了の実終了日が期間外なら申請時に弾く() {
        Contract c = activeContract(1L, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 12, 31));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);

        assertEquals("error.contract.endEffectiveDateInvalid",
                assertThrows(BusinessException.class,
                        () -> contractService.validateStatusChange(1L, "終了",
                                LocalDate.of(2026, 3, 31))).getMessage());
        assertEquals("error.contract.endEffectiveDateAfterEnd",
                assertThrows(BusinessException.class,
                        () -> contractService.validateStatusChange(1L, "終了",
                                LocalDate.of(2027, 1, 31))).getMessage());
    }

    // ===== WS-G: 成約→契約ドラフト自動生成 =====

    private Proposal proposal(Long id, Long engineerId, Long projectId, BigDecimal unitPrice) {
        Proposal p = new Proposal();
        p.setId(id);
        p.setEngineerId(engineerId);
        p.setProjectId(projectId);
        p.setProposedUnitPrice(unitPrice);
        return p;
    }

    @Test
    void createDraftFromProposal_generatesDraftInPreparingStatus() {
        Proposal p = proposal(50L, 2L, 9L, new BigDecimal("650000"));
        when(contractMapper.selectOne(any())).thenReturn(null);
        Project prj = new Project();
        prj.setId(9L);
        prj.setCustomerId(4L);
        when(projectMapper.selectById(9L)).thenReturn(prj);
        when(engineerSalesService.findPrimarySalesUserId(2L)).thenReturn(null);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenReturn(1);

        Contract draft = contractService.createDraftFromProposal(p);

        assertEquals(50L, draft.getProposalId());
        assertEquals(2L, draft.getEngineerId());
        assertEquals(9L, draft.getProjectId());
        assertEquals(4L, draft.getCustomerId());
        assertEquals("準備中", draft.getStatus());
        assertEquals(0, new BigDecimal("650000").compareTo(draft.getSellingPrice()));
        assertNotNull(draft.getContractNo());
        // 準備中のため要員ステータス連動は発火しない
        verify(engineerStatusService, never()).onContractActive(any());
    }

    @Test
    void createDraftFromProposal_isIdempotent() {
        Proposal p = proposal(50L, 2L, 9L, null);
        Contract existing = contractFixture();
        existing.setId(77L);
        existing.setProposalId(50L);
        when(contractMapper.selectOne(any())).thenReturn(existing);

        Contract result = contractService.createDraftFromProposal(p);

        assertEquals(77L, result.getId());
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    @Test
    void createDraftFromProposal_projectMissingThrows() {
        Proposal p = proposal(50L, 2L, 9L, null);
        when(contractMapper.selectOne(any())).thenReturn(null);
        when(projectMapper.selectById(9L)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.createDraftFromProposal(p));
        assertTrue(ex.getMessage().contains("error.contract.proposalProjectNotFound"));
    }

    @Test
    void createDraftFromProposal_nullUnitPriceDefaultsToZero() {
        Proposal p = proposal(50L, 2L, 9L, null);
        when(contractMapper.selectOne(any())).thenReturn(null);
        Project prj = new Project();
        prj.setCustomerId(4L);
        when(projectMapper.selectById(9L)).thenReturn(prj);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenReturn(1);
        when(engineerSalesService.findPrimarySalesUserId(2L)).thenReturn(null);

        Contract draft = contractService.createDraftFromProposal(p);

        assertEquals(0, BigDecimal.ZERO.compareTo(draft.getSellingPrice()));
        assertEquals(0, BigDecimal.ZERO.compareTo(draft.getCostPrice()));
        assertNull(draft.getSalesUserId());
    }

    @Test
    void createDraftFromProposal_setsPrimarySalesUserIdIfPresent() {
        Proposal p = proposal(51L, 3L, 10L, new BigDecimal("700000"));
        when(contractMapper.selectOne(any())).thenReturn(null);
        Project prj = new Project();
        prj.setCustomerId(5L);
        when(projectMapper.selectById(10L)).thenReturn(prj);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenReturn(1);
        when(engineerSalesService.findPrimarySalesUserId(3L)).thenReturn(99L);
        when(engineerSalesService.isActiveSalesUser(99L)).thenReturn(true);

        Contract draft = contractService.createDraftFromProposal(p);

        assertEquals(99L, draft.getSalesUserId());
    }

    @Test
    void createDraftFromProposal_退職主担当なら未帰属でドラフト生成する() {
        // S1-1: 主担当が退職済み(isActiveSalesUser=false)なら sales_user_id=NULL でドラフト生成し、
        // validate に落として成約ごとロールバックさせない。
        Proposal p = proposal(52L, 7L, 11L, new BigDecimal("650000"));
        when(contractMapper.selectOne(any())).thenReturn(null);
        Project prj = new Project();
        prj.setCustomerId(6L);
        when(projectMapper.selectById(11L)).thenReturn(prj);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenReturn(1);
        when(engineerSalesService.findPrimarySalesUserId(7L)).thenReturn(88L);
        when(engineerSalesService.isActiveSalesUser(88L)).thenReturn(false); // 退職済み

        Contract draft = contractService.createDraftFromProposal(p);

        assertNull(draft.getSalesUserId(), "退職主担当は引き継がず未帰属になること");
        assertEquals("準備中", draft.getStatus());
    }

    @Test
    void createDraftFromSalesOrderLine_unique競合後はcurrentReadで勝者契約を返す() {
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(700L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        line.setUnitPrice(new BigDecimal("650000"));
        line.setLineNo(1);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(70L);
        order.setOrderNo("O-70");
        order.setCustomerId(4L);
        Project project = new Project();
        project.setCustomerId(4L);
        Contract winner = new Contract();
        winner.setId(900L);
        winner.setOrderLineId(700L);

        when(contractMapper.selectByOrderLineForTenant(700L, "tenant-a")).thenReturn(null);
        when(contractMapper.selectByOrderLineForUpdateForTenant(700L, "tenant-a")).thenReturn(winner);
        when(projectMapper.selectById(9L)).thenReturn(project);
        when(engineerSalesService.findPrimarySalesUserId(2L)).thenReturn(null);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class)))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate order_line_id"));
        clearInvocations(contractMapper);

        Contract result = contractService.createDraftFromSalesOrderLine(line, order);

        assertEquals(900L, result.getId());
        verify(contractMapper).selectByOrderLineForTenant(700L, "tenant-a");
        verify(contractMapper, atLeastOnce()).selectByOrderLineForUpdateForTenant(700L, "tenant-a");
    }

    // #285: 注文の期間（開始・終了）を契約ドラフトへ引き継ぐ
    @Test
    void createDraftFromSalesOrderLine_注文期間を引き継ぐ() {
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(701L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        line.setUnitPrice(new BigDecimal("650000"));
        line.setLineNo(1);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(71L);
        order.setOrderNo("O-71");
        order.setCustomerId(4L);
        order.setStartDate(LocalDate.of(2027, 1, 1));
        order.setEndDate(LocalDate.of(2027, 6, 30));
        Project project = new Project();
        project.setCustomerId(4L);
        when(contractMapper.selectOne(any())).thenReturn(null);
        when(projectMapper.selectById(9L)).thenReturn(project);
        when(engineerSalesService.findPrimarySalesUserId(2L)).thenReturn(null);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenReturn(1);

        Contract draft = contractService.createDraftFromSalesOrderLine(line, order);

        assertEquals(LocalDate.of(2027, 1, 1), draft.getStartDate());
        assertEquals(LocalDate.of(2027, 6, 30), draft.getEndDate());
    }

    @Test
    void createDraftFromSalesOrderLine_注文期間が無ければ従来の既定値() {
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(702L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        line.setUnitPrice(new BigDecimal("650000"));
        line.setLineNo(1);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(72L);
        order.setOrderNo("O-72");
        order.setCustomerId(4L);
        Project project = new Project();
        project.setCustomerId(4L);
        when(contractMapper.selectOne(any())).thenReturn(null);
        when(projectMapper.selectById(9L)).thenReturn(project);
        when(engineerSalesService.findPrimarySalesUserId(2L)).thenReturn(null);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenReturn(1);

        Contract draft = contractService.createDraftFromSalesOrderLine(line, order);

        // 開始=翌月1日（業務日基準）、終了=未設定
        assertEquals(1, draft.getStartDate().getDayOfMonth());
        assertNull(draft.getEndDate());
    }

    // #865: 注文書の精算単位（settlement_unit_minutes）を契約ドラフトへ引き継ぐ（見積経路と揃える）
    @Test
    void createDraftFromSalesOrderLine_精算単位を引き継ぐ() {
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(703L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        line.setUnitPrice(new BigDecimal("650000"));
        line.setLineNo(1);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(73L);
        order.setOrderNo("O-73");
        order.setCustomerId(4L);
        order.setSettlementUnitMinutes(15);
        Project project = new Project();
        project.setCustomerId(4L);
        when(projectMapper.selectById(9L)).thenReturn(project);
        when(engineerSalesService.findPrimarySalesUserId(2L)).thenReturn(null);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenReturn(1);

        Contract draft = contractService.createDraftFromSalesOrderLine(line, order);

        assertEquals(15, draft.getSettlementUnitMinutes());
    }

    // #865 同型: 見積由来ドラフトの再利用（準備中）でも精算単位は注文を正として同期する
    @Test
    void createDraftFromSalesOrderLine_再利用時は精算単位を注文へ同期する() {
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(704L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        line.setUnitPrice(new BigDecimal("650000"));
        line.setLineNo(1);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(74L);
        order.setOrderNo("O-74");
        order.setCustomerId(4L);
        order.setQuotationId(40L);
        order.setSettlementUnitMinutes(15);
        Contract candidate = new Contract();
        candidate.setId(910L);
        candidate.setContractNo("C-202701-0001");
        candidate.setEngineerId(2L);
        candidate.setProjectId(9L);
        candidate.setCustomerId(4L);
        candidate.setQuotationId(40L);
        candidate.setStatus("準備中");
        candidate.setSellingPrice(new BigDecimal("650000"));
        candidate.setSettlementUnitMinutes(30);
        candidate.setVersion(0);
        when(contractMapper.selectUnlinkedByQuotationForUpdateForTenant(40L, "tenant-a"))
                .thenReturn(java.util.List.of(candidate));
        when(contractMapper.updateByIdForTenant(any(Contract.class), eq("tenant-a"), eq(0)))
                .thenReturn(1);

        Contract result = contractService.createDraftFromSalesOrderLine(line, order);

        assertEquals(910L, result.getId());
        assertEquals(15, result.getSettlementUnitMinutes());
        assertEquals(704L, result.getOrderLineId());
    }

    // #865 同型: 稼動中契約は精算単位が注文と違うだけでも書き換えずに結び付けを拒否する
    @Test
    void createDraftFromSalesOrderLine_稼動中で精算単位が違えば拒否する() {
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(705L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        line.setUnitPrice(new BigDecimal("650000"));
        line.setLineNo(1);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(75L);
        order.setOrderNo("O-75");
        order.setCustomerId(4L);
        order.setQuotationId(41L);
        order.setSettlementUnitMinutes(15);
        Contract candidate = new Contract();
        candidate.setId(911L);
        candidate.setContractNo("C-202701-0002");
        candidate.setEngineerId(2L);
        candidate.setProjectId(9L);
        candidate.setCustomerId(4L);
        candidate.setQuotationId(41L);
        candidate.setStatus("稼動中");
        candidate.setSellingPrice(new BigDecimal("650000"));
        candidate.setSettlementUnitMinutes(30);
        candidate.setVersion(0);
        when(contractMapper.selectUnlinkedByQuotationForUpdateForTenant(41L, "tenant-a"))
                .thenReturn(java.util.List.of(candidate));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.createDraftFromSalesOrderLine(line, order));
        assertEquals(409, ex.getCode());
        assertEquals(30, candidate.getSettlementUnitMinutes());
        assertNull(candidate.getOrderLineId());
    }

    // 低1: 稼動中契約の精算単位NULL（未設定）は拒否せず、注文の単位を引き継いで結び付ける
    @Test
    void createDraftFromSalesOrderLine_稼動中で精算単位NULLなら引き継いで結び付ける() {
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(706L);
        line.setEngineerId(2L);
        line.setProjectId(9L);
        line.setUnitPrice(new BigDecimal("650000"));
        line.setLineNo(1);
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(76L);
        order.setOrderNo("O-76");
        order.setCustomerId(4L);
        order.setQuotationId(42L);
        order.setSettlementUnitMinutes(15);
        Contract candidate = new Contract();
        candidate.setId(912L);
        candidate.setContractNo("C-202701-0003");
        candidate.setEngineerId(2L);
        candidate.setProjectId(9L);
        candidate.setCustomerId(4L);
        candidate.setQuotationId(42L);
        candidate.setStatus("稼動中");
        candidate.setSellingPrice(new BigDecimal("650000"));
        candidate.setSettlementUnitMinutes(null);
        candidate.setVersion(0);
        when(contractMapper.selectUnlinkedByQuotationForUpdateForTenant(42L, "tenant-a"))
                .thenReturn(java.util.List.of(candidate));
        when(contractMapper.updateByIdForTenant(any(Contract.class), eq("tenant-a"), eq(0)))
                .thenReturn(1);

        Contract result = contractService.createDraftFromSalesOrderLine(line, order);

        assertEquals(912L, result.getId());
        assertEquals(15, result.getSettlementUnitMinutes());
        assertEquals(706L, result.getOrderLineId());
    }

    // ===== 見積からのドラフト生成（quotation-management / P4） =====

    private com.ses.entity.Quotation quotation(Long id, Long engineerId, Long projectId, Long customerId,
                                               BigDecimal unitPrice) {
        com.ses.entity.Quotation q = new com.ses.entity.Quotation();
        q.setId(id);
        q.setQuotationNo("Q-202607-0001");
        q.setEngineerId(engineerId);
        q.setProjectId(projectId);
        q.setCustomerId(customerId);
        q.setUnitPrice(unitPrice);
        q.setStatus("受注");
        return q;
    }

    @Test
    void createDraftFromQuotation_引継ぎ値でドラフト生成() {
        com.ses.entity.Quotation q = quotation(30L, 2L, 9L, 4L, new BigDecimal("700000"));
        q.setSettlementHoursMin(new BigDecimal("140"));
        q.setSettlementHoursMax(new BigDecimal("180"));
        when(contractMapper.selectOne(any())).thenReturn(null);
        Project prj = new Project();
        prj.setCustomerId(4L);
        when(projectMapper.selectById(9L)).thenReturn(prj);
        when(engineerSalesService.findPrimarySalesUserId(2L)).thenReturn(null);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(any(Contract.class))).thenReturn(1);

        Contract draft = contractService.createDraftFromQuotation(q);

        assertEquals(30L, draft.getQuotationId());
        assertEquals(2L, draft.getEngineerId());
        assertEquals("準備中", draft.getStatus());
        assertEquals(0, new BigDecimal("700000").compareTo(draft.getSellingPrice()));
        assertEquals(0, BigDecimal.ZERO.compareTo(draft.getCostPrice()));
        assertEquals(0, new BigDecimal("140").compareTo(draft.getSettlementHoursMin()));
        assertEquals(0, new BigDecimal("180").compareTo(draft.getSettlementHoursMax()));
    }

    @Test
    void createDraftFromQuotation_冪等() {
        com.ses.entity.Quotation q = quotation(30L, 2L, 9L, 4L, new BigDecimal("700000"));
        Contract existing = contractFixture();
        existing.setId(88L);
        when(contractMapper.selectOne(any())).thenReturn(existing);

        Contract result = contractService.createDraftFromQuotation(q);

        assertEquals(88L, result.getId());
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    @Test
    void createDraftFromQuotation_要員なしは拒否() {
        com.ses.entity.Quotation q = quotation(30L, null, 9L, 4L, new BigDecimal("700000"));
        when(contractMapper.selectOne(any())).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.createDraftFromQuotation(q));
        assertTrue(ex.getMessage().contains("error.quotation.engineerRequired"));
        verify(contractMapper, never()).insert(any(Contract.class));
    }

    // ===== 単価改定履歴（contract-price-history / P6） =====

    private Contract contractWithPrice(Long id, java.time.LocalDate start, String selling, String cost) {
        Contract c = new Contract();
        c.setId(id);
        c.setStartDate(start);
        c.setSellingPrice(new BigDecimal(selling));
        c.setCostPrice(new BigDecimal(cost));
        return c;
    }

    @Test
    void revisePrice_初回改定で初期履歴自動補完() {
        Contract c = contractWithPrice(1L, java.time.LocalDate.of(2026, 4, 1), "800000", "600000");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        // 初回ロード=空、その後の再ロード=初期+新履歴
        com.ses.entity.ContractPriceHistory initial = new com.ses.entity.ContractPriceHistory();
        initial.setApplyFromMonth("2026-04");
        initial.setSellingPrice(new BigDecimal("800000"));
        initial.setCostPrice(new BigDecimal("600000"));
        com.ses.entity.ContractPriceHistory rev = new com.ses.entity.ContractPriceHistory();
        rev.setApplyFromMonth("2999-08");
        rev.setSellingPrice(new BigDecimal("850000"));
        rev.setCostPrice(new BigDecimal("620000"));
        when(priceHistoryMapper.selectList(any()))
                .thenReturn(new java.util.ArrayList<>())
                .thenReturn(new java.util.ArrayList<>(java.util.List.of(initial, rev)));
        when(priceHistoryMapper.insert(any(com.ses.entity.ContractPriceHistory.class))).thenReturn(1);
        when(contractMapper.updateById(any(Contract.class))).thenReturn(1);

        boolean warning = contractService.revisePrice(1L, "2999-08", new BigDecimal("850000"),
                new BigDecimal("620000"), "改定");

        assertFalse(warning, "将来予約は警告なし");
        verify(priceHistoryMapper, times(2)).insert(any(com.ses.entity.ContractPriceHistory.class)); // 初期補完 + 新規改定
    }

    @Test
    void revisePrice_開始月前は拒否() {
        Contract c = contractWithPrice(1L, java.time.LocalDate.of(2026, 4, 1), "800000", "600000");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.revisePrice(1L, "2026-03", new BigDecimal("850000"), new BigDecimal("620000"), "x"));
        assertTrue(ex.getMessage().contains("error.contract.priceRevision.beforeStart"));
    }

    @Test
    void revisePrice_不正な月は拒否() {
        Contract c = contractWithPrice(1L, java.time.LocalDate.of(2026, 4, 1), "800000", "600000");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.revisePrice(1L, "2026/03", new BigDecimal("850000"), new BigDecimal("620000"), "x"));
        assertTrue(ex.getMessage().contains("error.contract.priceRevision.invalidMonth"));
    }

    @Test
    void revisePrice_過去遡及かつ確定実績で警告() {
        Contract c = contractWithPrice(1L, java.time.LocalDate.of(2000, 1, 1), "800000", "600000");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        when(priceHistoryMapper.selectList(any()))
                .thenReturn(new java.util.ArrayList<>())
                .thenReturn(new java.util.ArrayList<>());
        when(priceHistoryMapper.insert(any(com.ses.entity.ContractPriceHistory.class))).thenReturn(1);
        when(contractMapper.updateById(any(Contract.class))).thenReturn(1);
        when(workRecordMapper.selectCount(any())).thenReturn(1L);

        boolean warning = contractService.revisePrice(1L, "2000-06", new BigDecimal("850000"),
                new BigDecimal("620000"), "遡及");
        assertTrue(warning, "過去遡及＋確定実績ありは警告");
    }

    @Test
    void deleteFuturePriceRevision_過去はロック() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.deleteFuturePriceRevision(1L, "2000-01"));
        assertTrue(ex.getMessage().contains("error.contract.priceRevision.pastLocked"));
    }

    @Test
    void deleteFuturePriceRevision_将来は削除可() {
        contractService.deleteFuturePriceRevision(1L, "2999-12");
        verify(priceHistoryMapper).deleteByContractAndMonthForTenant(1L, "2999-12", "tenant-a");
    }

    // ===== labor-compliance-check (FR-10) 呼び出し・記録連携 =====

    @Test
    void saveWithBusinessRules_findingが無ければ監査ログに記録しない() {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        when(contractMapper.insert(contract)).thenReturn(1);
        when(laborComplianceService.check(contract)).thenReturn(java.util.List.of());

        java.util.List<com.ses.dto.compliance.ComplianceFinding> findings = contractService.saveWithBusinessRules(contract);

        assertTrue(findings.isEmpty());
        verify(auditLogService, never()).record(any(), any(), any(), anyInt(), any(), anyBoolean());
    }

    @Test
    void saveWithBusinessRules_findingがあれば監査ログに記録し返り値に含む() {
        Contract contract = contractFixture();
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        when(contractMapper.insert(contract)).thenAnswer(inv -> { contract.setId(99L); return 1; });
        com.ses.dto.compliance.ComplianceFinding finding =
                new com.ses.dto.compliance.ComplianceFinding("TIER_EXCEEDED", "warning", "段数超過", 99L);
        when(laborComplianceService.check(contract)).thenReturn(java.util.List.of(finding));

        java.util.List<com.ses.dto.compliance.ComplianceFinding> findings = contractService.saveWithBusinessRules(contract);

        assertEquals(1, findings.size());
        verify(auditLogService).record(any(), eq("POST"), eq("/api/contracts/99"), eq(200),
                eq("compliance:TIER_EXCEEDED"), eq(false));
    }

    @Test
    void updateWithBusinessRules_findingがあれば監査ログに記録する() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        when(priceHistoryMapper.selectList(any())).thenReturn(new java.util.ArrayList<>());

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(1L);
        com.ses.dto.compliance.ComplianceFinding finding =
                new com.ses.dto.compliance.ComplianceFinding("DOUBLE_DISPATCH", "warning", "二重派遣兆候", 1L);
        when(laborComplianceService.check(update)).thenReturn(java.util.List.of(finding));

        java.util.List<com.ses.dto.compliance.ComplianceFinding> findings = contractService.updateWithBusinessRules(update);

        assertEquals(1, findings.size());
        verify(auditLogService).record(any(), eq("PUT"), eq("/api/contracts/1"), eq(200),
                eq("compliance:DOUBLE_DISPATCH"), eq(false));
    }

    // ===== CON-01: ALWAYS フィールドの未出現時の補完 =====

    /**
     * 契約画面 DTO は positionId / renewalDecision を運ばない。updateById は ALWAYS のため
     * null のまま渡すと列を NULL 上書きし、staffing の actual 配賦や更新判断が消える。
     * 画面保存相当（SAVE_PAYLOAD_ALWAYS_FIELDS）では当該列を old から補完すること。
     */
    @Test
    void updateWithBusinessRules_DTOに無いALWAYS項目はoldから補完される() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setStatus("準備中");
        old.setPositionId(55L);
        old.setRenewalDecision("CONTINUE");
        old.setSalesUserId(10L);
        old.setCommissionBaseType("粗利");
        old.setCommissionRate(new BigDecimal("5"));
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        when(priceHistoryMapper.selectList(any())).thenReturn(new java.util.ArrayList<>());
        when(laborComplianceService.check(any())).thenReturn(java.util.List.of());
        // 補完後の positionId 検証を通す
        com.ses.entity.ProjectPosition position = new com.ses.entity.ProjectPosition();
        position.setId(55L);
        position.setProjectId(200L);
        when(positionMapper.selectById(55L)).thenReturn(position);
        Project project = new Project();
        project.setId(200L);
        project.setCustomerId(300L);
        when(projectMapper.selectById(200L)).thenReturn(project);

        // 画面保存相当: DTO が運ぶ列だけセット。positionId / renewalDecision は未設定(null)
        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(1L);
        update.setEngineerId(100L);
        update.setProjectId(200L);
        update.setCustomerId(300L);
        update.setStartDate(LocalDate.of(2026, 7, 1));
        update.setSellingPrice(new BigDecimal("600000"));
        update.setCostPrice(new BigDecimal("400000"));
        update.setSalesUserId(10L);
        update.setCommissionBaseType("粗利");
        update.setCommissionRate(new BigDecimal("5"));

        org.mockito.ArgumentCaptor<Contract> captor = org.mockito.ArgumentCaptor.forClass(Contract.class);
        when(contractMapper.updateById(captor.capture())).thenReturn(1);

        contractService.updateWithBusinessRules(update);

        Contract saved = captor.getValue();
        assertEquals(55L, saved.getPositionId(), "positionId は DTO に無いため old を維持");
        assertEquals("CONTINUE", saved.getRenewalDecision(), "renewalDecision は DTO に無いため old を維持");
        assertEquals(10L, saved.getSalesUserId(), "salesUserId は payload 値を維持");
    }

    /**
     * payload に含まれない salesUserId は明示クリアではなく未出現。old の担当営業を残す。
     */
    @Test
    void updateWithBusinessRules_payloadに無い担当営業は維持される() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setStatus("準備中");
        old.setSalesUserId(10L);
        old.setPositionId(55L);
        old.setRenewalDecision("END");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        when(priceHistoryMapper.selectList(any())).thenReturn(new java.util.ArrayList<>());
        when(laborComplianceService.check(any())).thenReturn(java.util.List.of());
        com.ses.entity.ProjectPosition position = new com.ses.entity.ProjectPosition();
        position.setId(55L);
        position.setProjectId(200L);
        when(positionMapper.selectById(55L)).thenReturn(position);

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(1L);
        update.setStartDate(LocalDate.of(2026, 7, 1));
        update.setSellingPrice(new BigDecimal("600000"));
        update.setCostPrice(new BigDecimal("400000"));
        // salesUserId / positionId / renewalDecision いずれも未設定

        org.mockito.ArgumentCaptor<Contract> captor = org.mockito.ArgumentCaptor.forClass(Contract.class);
        when(contractMapper.updateById(captor.capture())).thenReturn(1);

        // どの ALWAYS 列も payload 未出現
        contractService.updateWithBusinessRules(update, java.util.Set.of());

        Contract saved = captor.getValue();
        assertEquals(10L, saved.getSalesUserId());
        assertEquals(55L, saved.getPositionId());
        assertEquals("END", saved.getRenewalDecision());
    }

    /**
     * フォームが運ぶ ALWAYS 列は明示 null でクリアできる（「既定に戻す」）。
     * positionId / renewalDecision は DTO 外のため、同時に old から補完されたまま残る。
     */
    @Test
    void updateWithBusinessRules_payloadで明示nullの担当営業はクリアできる() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setStatus("準備中");
        old.setSalesUserId(10L);
        old.setPositionId(55L);
        old.setRenewalDecision("CONTINUE");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        when(priceHistoryMapper.selectList(any())).thenReturn(new java.util.ArrayList<>());
        when(laborComplianceService.check(any())).thenReturn(java.util.List.of());
        com.ses.entity.ProjectPosition position = new com.ses.entity.ProjectPosition();
        position.setId(55L);
        position.setProjectId(200L);
        when(positionMapper.selectById(55L)).thenReturn(position);

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(1L);
        update.setStartDate(LocalDate.of(2026, 7, 1));
        update.setSellingPrice(new BigDecimal("600000"));
        update.setCostPrice(new BigDecimal("400000"));
        update.setSalesUserId(null); // 明示クリア

        org.mockito.ArgumentCaptor<Contract> captor = org.mockito.ArgumentCaptor.forClass(Contract.class);
        when(contractMapper.updateById(captor.capture())).thenReturn(1);

        contractService.updateWithBusinessRules(update); // SAVE_PAYLOAD_ALWAYS_FIELDS

        Contract saved = captor.getValue();
        assertNull(saved.getSalesUserId(), "DTO が運ぶ salesUserId の明示 null はクリアされる");
        assertEquals(55L, saved.getPositionId(), "DTO 外の positionId は維持");
        assertEquals("CONTINUE", saved.getRenewalDecision(), "DTO 外の renewalDecision は維持");
    }

    /**
     * commission* / endDate を present に含めない場合は old を維持。明示 null の列だけクリア。
     */
    @Test
    void updateWithBusinessRules_省略キーは維持し明示nullだけクリア() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setStatus("準備中");
        old.setSalesUserId(10L);
        old.setCommissionBaseType("粗利");
        old.setCommissionRate(new BigDecimal("5"));
        old.setEndDate(LocalDate.of(2026, 12, 31));
        old.setPositionId(55L);
        old.setRenewalDecision("CONTINUE");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        when(priceHistoryMapper.selectList(any())).thenReturn(new java.util.ArrayList<>());
        when(laborComplianceService.check(any())).thenReturn(java.util.List.of());
        com.ses.entity.ProjectPosition position = new com.ses.entity.ProjectPosition();
        position.setId(55L);
        position.setProjectId(200L);
        when(positionMapper.selectById(55L)).thenReturn(position);

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(1L);
        update.setStartDate(LocalDate.of(2026, 7, 1));
        update.setSellingPrice(new BigDecimal("600000"));
        update.setCostPrice(new BigDecimal("400000"));
        update.setSalesUserId(null); // 明示クリア
        // commission* / endDate / positionId / renewalDecision は未設定（省略相当）

        org.mockito.ArgumentCaptor<Contract> captor = org.mockito.ArgumentCaptor.forClass(Contract.class);
        when(contractMapper.updateById(captor.capture())).thenReturn(1);

        contractService.updateWithBusinessRules(update, java.util.Set.of("salesUserId"));

        Contract saved = captor.getValue();
        assertNull(saved.getSalesUserId(), "明示 null の salesUserId はクリア");
        assertEquals("粗利", saved.getCommissionBaseType(), "省略した commissionBaseType は old 維持");
        assertEquals(0, new BigDecimal("5").compareTo(saved.getCommissionRate()), "省略した commissionRate は old 維持");
        assertEquals(LocalDate.of(2026, 12, 31), saved.getEndDate(), "省略した endDate は old 維持");
        assertEquals(55L, saved.getPositionId());
        assertEquals("CONTINUE", saved.getRenewalDecision());
    }

    // ===== contract-renewal-calendar (FR-06) 更新判断の部分更新 =====

    /**
     * 更新判断の設定は renewal_decision だけを更新しなければならない。
     * Contract は salesUserId / commissionBaseType / commissionRate を
     * {@code @TableField(updateStrategy = ALWAYS)} で定義しているため、空のエンティティを
     * updateById に渡すとそれらまで SET 句に載って NULL 上書きされ、担当営業とインセンティブ
     * 個別設定が消える（＝インセンティブ集計から契約が欠落する）。
     */
    @Test
    void updateRenewalDecision_renewalDecision以外のカラムを更新しない() {
        Contract existing = contractFixture();
        existing.setId(1L);
        when(contractMapper.selectById(1L)).thenReturn(existing);

        contractService.updateRenewalDecision(1L, "CONTINUE");
        verify(contractMapper).updateRenewalDecisionForTenant(1L, "tenant-a", 0, "CONTINUE");
    }

    @Test
    void updateRenewalDecision_不正な値は400() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.updateRenewalDecision(1L, "UNKNOWN"));
        assertEquals(400, ex.getCode());
        verify(contractMapper, never()).update(any(), any());
    }

    // ===== DataScope invalidation（第十四次Review P1-3） =====

    /**
     * 担当営業(salesUserId)の変更はDataScope（担当契約/担当顧客の母集団）を変える。
     * 変更しない更新でinvalidateすると無駄な再計算コストがかかるため、変更時だけ呼ぶことも固定する。
     */
    @Test
    void updateWithBusinessRules_担当営業変更時のみscope世代を進める() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setStatus("準備中");
        old.setSalesUserId(10L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);
        when(priceHistoryMapper.selectList(any())).thenReturn(new java.util.ArrayList<>());

        Contract sameSalesUser = new Contract();
        sameSalesUser.setVersion(0);
        sameSalesUser.setId(1L);
        sameSalesUser.setSalesUserId(10L);
        contractService.updateWithBusinessRules(sameSalesUser);
        verify(scopeChangeInvalidator, never()).invalidate();

        Contract changedSalesUser = new Contract();
        changedSalesUser.setVersion(0);
        changedSalesUser.setId(1L);
        changedSalesUser.setSalesUserId(20L);
        when(engineerSalesService.isActiveSalesUser(20L)).thenReturn(true);
        contractService.updateWithBusinessRules(changedSalesUser);
        verify(scopeChangeInvalidator, times(1)).invalidate();
    }

    @Test
    void saveWithBusinessRules_新規契約の担当営業もscope世代を進める() {
        Contract contract = contractFixture();
        contract.setCustomerId(1L);
        contract.setProjectId(1L);
        contract.setEngineerId(1L);
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        contract.setSalesUserId(30L);
        when(engineerSalesService.isActiveSalesUser(30L)).thenReturn(true);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        when(contractMapper.insert(contract)).thenReturn(1);

        contractService.saveWithBusinessRules(contract);

        verify(scopeChangeInvalidator, times(1)).invalidate();
    }

    @Test
    void updateWithBusinessRules_customerContract_activatesSuccessfullyWithoutBpCompliance() {
        Contract old = contractFixture();
        old.setId(1L);
        old.setEngineerId(10L);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(old);

        old.setEngineerId(10L);

        // 要員はBP所属なし
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(10L), any(LocalDate.class))).thenReturn(null);

        contractService.changeStatus(1L, "稼動中", null);

        verify(engineerStatusService).onContractActive(10L);
        verifyNoInteractions(bpComplianceService);
    }

    @Test
    void validateStatusChange_所属BPの無いBP要員は素通りさせない() {
        Contract old = contractFixture();
        old.setId(2L);
        old.setEngineerId(20L);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(2L)).thenReturn(old);
        com.ses.entity.Engineer bpEngineer = new com.ses.entity.Engineer();
        bpEngineer.setId(20L);
        bpEngineer.setEmploymentType("BP");
        when(engineerMapper.selectById(20L)).thenReturn(bpEngineer);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(20L), any(LocalDate.class))).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.validateStatusChange(2L, "稼動中", null));
        assertEquals("error.contract.bpComplianceFailed", ex.getMessageKey());
        assertEquals("MISSING_BP_AFFILIATION", ex.getArgs()[0]);
        org.junit.jupiter.api.Assertions.assertTrue(contractService.isBpAffiliationMissing(old));
    }

    @Test
    void validateStatusChange_所属開始日が判定日より後なら未設定と言わない() {
        // #1659 横掃: 所属はあるが判定日を覆っていない場合は期間確認を案内する code。
        Contract old = contractFixture();
        old.setId(3L);
        old.setEngineerId(21L);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(3L)).thenReturn(old);
        com.ses.entity.Engineer bpEngineer = new com.ses.entity.Engineer();
        bpEngineer.setId(21L);
        bpEngineer.setEmploymentType("BP");
        when(engineerMapper.selectById(21L)).thenReturn(bpEngineer);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(21L), any(LocalDate.class))).thenReturn(null);
        com.ses.entity.EngineerBpAffiliation future = new com.ses.entity.EngineerBpAffiliation();
        future.setBpCompanyId(7L);
        future.setValidFrom(LocalDate.now().plusMonths(1));
        when(engineerBpAffiliationService.getAffiliationHistory(21L)).thenReturn(java.util.List.of(future));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.validateStatusChange(3L, "稼動中", null));
        assertEquals("error.contract.bpComplianceFailed", ex.getMessageKey());
        assertEquals("BP_AFFILIATION_NOT_EFFECTIVE", ex.getArgs()[0]);
        org.junit.jupiter.api.Assertions.assertTrue(contractService.isBpAffiliationMissing(old));
    }

    // ===== #723 BP発注コンプライアンス: 検査は稼働開始へ、稼働中編集は無関係項目を止めない =====

    private com.ses.entity.EngineerBpAffiliation bpAffiliation(long bpCompanyId) {
        com.ses.entity.EngineerBpAffiliation affiliation = new com.ses.entity.EngineerBpAffiliation();
        affiliation.setBpCompanyId(bpCompanyId);
        return affiliation;
    }

    private com.ses.dto.compliance.ProcurementComplianceFinding bpError(String code) {
        return new com.ses.dto.compliance.ProcurementComplianceFinding(
                code, "ERROR", code + " message", null, null, null, null, null);
    }

    @Test
    void validateStatusChange_bp所属で必須明示事項が欠けると申請時に止まり不足項目が分かる() {
        Contract old = contractFixture();
        old.setId(2L);
        old.setEngineerId(20L);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(2L)).thenReturn(old);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(20L), any(LocalDate.class)))
                .thenReturn(bpAffiliation(500L));
        when(bpComplianceService.evaluateContractCompliance(eq(500L), any(Contract.class), any()))
                .thenReturn(java.util.List.of(
                        bpError("MISSING_CONTRACT_DATE"), bpError("MISSING_JOB_DESCRIPTION"),
                        new com.ses.dto.compliance.ProcurementComplianceFinding(
                                "UNCHECKED_COMPLIANCE_APPLICABILITY", "WARNING", "warn", null, null, null, null, null)));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.validateStatusChange(2L, "稼動中", null));
        assertEquals("error.contract.bpComplianceFailed", ex.getMessageKey());
        // 不足項目は finding code で渡り、表示側が言語別の項目名へ解決する
        assertEquals("MISSING_CONTRACT_DATE,MISSING_JOB_DESCRIPTION", ex.getArgs()[0]);
    }

    @Test
    void changeStatus_bp所属で必須明示事項が欠けると適用時にも止まる() {
        Contract old = contractFixture();
        old.setId(2L);
        old.setEngineerId(20L);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(2L)).thenReturn(old);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(20L), any(LocalDate.class)))
                .thenReturn(bpAffiliation(500L));
        when(bpComplianceService.evaluateContractCompliance(eq(500L), any(Contract.class), any()))
                .thenReturn(java.util.List.of(bpError("MISSING_PAYMENT_METHOD")));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.changeStatus(2L, "稼動中", null));
        assertEquals("error.contract.bpComplianceFailed", ex.getMessageKey());
        assertEquals("準備中", old.getStatus());
        verify(engineerStatusService, never()).onContractActive(anyLong());
    }

    @Test
    void changeStatus_bp所属でも必須明示事項が揃えば稼働開始できる() {
        Contract old = contractFixture();
        old.setId(2L);
        old.setEngineerId(20L);
        old.setStatus("準備中");
        when(contractMapper.selectByIdForUpdate(2L)).thenReturn(old);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(20L), any(LocalDate.class)))
                .thenReturn(bpAffiliation(500L));
        // WARNING（法適用区分未確認）だけでは止めない
        when(bpComplianceService.evaluateContractCompliance(eq(500L), any(Contract.class), any()))
                .thenReturn(java.util.List.of(new com.ses.dto.compliance.ProcurementComplianceFinding(
                        "UNCHECKED_COMPLIANCE_APPLICABILITY", "WARNING", "warn", null, null, null, null, null)));

        contractService.changeStatus(2L, "稼動中", null);

        verify(engineerStatusService).onContractActive(20L);
    }

    @Test
    void updateWithBusinessRules_稼働中のbp契約で備考だけの編集は不足があっても止まらない() {
        Contract old = contractFixture();
        old.setId(2L);
        old.setEngineerId(20L);
        old.setStatus("稼動中");
        old.setRemarks("旧備考");
        when(contractMapper.selectByIdForUpdate(2L)).thenReturn(old);

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(2L);
        update.setEngineerId(20L);
        update.setRemarks("新備考");

        contractService.updateWithBusinessRules(update);

        // 必須明示事項に関わる項目が変わっていないため検査自体を実行しない
        verifyNoInteractions(bpComplianceService);
        verify(contractMapper, times(1)).updateById(update);
    }

    @Test
    void updateWithBusinessRules_稼働中のbp契約で不足を部分的に埋める編集は止まらない() {
        Contract old = contractFixture();
        old.setId(2L);
        old.setEngineerId(20L);
        old.setStatus("稼動中");
        when(contractMapper.selectByIdForUpdate(2L)).thenReturn(old);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(20L), any(LocalDate.class)))
                .thenReturn(bpAffiliation(500L));
        // 役務内容が入ればその不足だけが解消し、委託日の不足は残る
        when(bpComplianceService.evaluateContractCompliance(eq(500L), any(Contract.class), any()))
                .thenAnswer(invocation -> {
                    Contract target = invocation.getArgument(1);
                    return target.getJobDescription() == null
                            ? java.util.List.of(bpError("MISSING_CONTRACT_DATE"), bpError("MISSING_JOB_DESCRIPTION"))
                            : java.util.List.of(bpError("MISSING_CONTRACT_DATE"));
                });

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(2L);
        update.setEngineerId(20L);
        update.setJobDescription("システム開発");

        contractService.updateWithBusinessRules(update);

        verify(contractMapper, times(1)).updateById(update);
    }

    @Test
    void updateWithBusinessRules_稼働中のbp契約で必須項目を消す編集は止まる() {
        Contract old = contractFixture();
        old.setId(2L);
        old.setEngineerId(20L);
        old.setStatus("稼動中");
        old.setJobDescription("システム開発");
        when(contractMapper.selectByIdForUpdate(2L)).thenReturn(old);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(20L), any(LocalDate.class)))
                .thenReturn(bpAffiliation(500L));
        when(bpComplianceService.evaluateContractCompliance(eq(500L), any(Contract.class), any()))
                .thenAnswer(invocation -> {
                    Contract target = invocation.getArgument(1);
                    return target.getJobDescription() == null || target.getJobDescription().isBlank()
                            ? java.util.List.of(bpError("MISSING_JOB_DESCRIPTION"))
                            : java.util.List.of();
                });

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(2L);
        update.setEngineerId(20L);
        update.setJobDescription("");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.updateWithBusinessRules(update));
        assertEquals("error.contract.bpComplianceEditFailed", ex.getMessageKey());
        assertEquals("MISSING_JOB_DESCRIPTION", ex.getArgs()[0]);
        verify(contractMapper, never()).updateById(any(Contract.class));
    }

    @Test
    void updateWithBusinessRules_稼働中契約の要員を不足のあるbp要員へ替える編集は止まる() {
        Contract old = contractFixture();
        old.setId(2L);
        old.setEngineerId(10L);
        old.setStatus("稼動中");
        when(contractMapper.selectByIdForUpdate(2L)).thenReturn(old);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(10L), any(LocalDate.class)))
                .thenReturn(null);
        when(engineerBpAffiliationService.getActiveAffiliationAsOf(eq(20L), any(LocalDate.class)))
                .thenReturn(bpAffiliation(500L));
        when(bpComplianceService.evaluateContractCompliance(eq(500L), any(Contract.class), any()))
                .thenReturn(java.util.List.of(bpError("MISSING_CONTRACT_DATE")));

        Contract update = contractFixture();
        update.setVersion(0);
        update.setId(2L);
        update.setEngineerId(20L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> contractService.updateWithBusinessRules(update));
        assertEquals("error.contract.bpComplianceEditFailed", ex.getMessageKey());
        verify(contractMapper, never()).updateById(any(Contract.class));
    }

    @Test
    void createDraftFromQuotation_明細行ごとに生成し再実行は冪等() {
        org.springframework.test.util.ReflectionTestUtils.setField(
                contractService, "quotationLineMapper", quotationLineMapper);
        com.ses.entity.Quotation q = quotation(30L, 2L, 9L, 4L, new BigDecimal("900000"));
        q.setWorkPeriodFrom(LocalDate.of(2027, 1, 1));
        q.setWorkPeriodTo(LocalDate.of(2027, 3, 31));
        com.ses.entity.QuotationLine first = new com.ses.entity.QuotationLine();
        first.setId(101L); first.setLineNo(1); first.setEngineerId(2L);
        first.setUnitPrice(new BigDecimal("900000"));
        first.setSettlementMin(new BigDecimal("140")); first.setSettlementMax(new BigDecimal("180"));
        com.ses.entity.QuotationLine second = new com.ses.entity.QuotationLine();
        second.setId(102L); second.setLineNo(2); second.setEngineerId(3L);
        second.setUnitPrice(new BigDecimal("800000"));
        second.setSettlementMin(new BigDecimal("140")); second.setSettlementMax(new BigDecimal("180"));
        when(quotationLineMapper.selectByQuotationId(30L)).thenReturn(java.util.List.of(first, second));
        when(contractMapper.selectByQuotationForTenant(30L, "tenant-a")).thenReturn(null);
        Project prj = new Project();
        prj.setCustomerId(4L);
        when(projectMapper.selectById(9L)).thenReturn(prj);
        when(contractMapper.selectMaxContractNoIncludingDeleted(anyString())).thenReturn(null);
        java.util.List<Contract> inserted = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicLong ids = new java.util.concurrent.atomic.AtomicLong(500);
        when(contractMapper.insert(any(Contract.class))).thenAnswer(inv -> {
            Contract contract = inv.getArgument(0);
            contract.setId(ids.getAndIncrement());
            inserted.add(contract);
            return 1;
        });

        Contract draft = contractService.createDraftFromQuotation(q);

        assertEquals(2, inserted.size(), "明細2行で契約2件");
        assertEquals(101L, inserted.get(0).getQuotationLineId());
        assertEquals(102L, inserted.get(1).getQuotationLineId());
        assertEquals(2L, inserted.get(0).getEngineerId());
        assertEquals(3L, inserted.get(1).getEngineerId());
        assertEquals(new BigDecimal("800000"), inserted.get(1).getSellingPrice());
        assertEquals(LocalDate.of(2027, 1, 1), inserted.get(0).getStartDate());
        assertEquals(LocalDate.of(2027, 3, 31), inserted.get(0).getEndDate());
        assertEquals(inserted.get(0).getId(), draft.getId(), "戻り値は先頭行の契約");

        // 再実行: 既存契約がある行は再利用し、新規作成しない。
        when(contractMapper.selectByQuotationLine(101L, "tenant-a")).thenReturn(inserted.get(0));
        when(contractMapper.selectByQuotationLine(102L, "tenant-a")).thenReturn(inserted.get(1));
        Contract again = contractService.createDraftFromQuotation(q);
        assertEquals(draft.getId(), again.getId());
        verify(contractMapper, times(2)).insert(any(Contract.class));
    }
}
