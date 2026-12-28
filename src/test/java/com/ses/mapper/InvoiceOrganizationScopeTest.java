package com.ses.mapper;

import com.ses.BaseIntegrationTest;
import com.ses.dto.invoice.UnbilledWorkRecordDto;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 混在組織の請求書を一覧・詳細・PDFの共通ID scopeで遮断するSQL回帰。 */
class InvoiceOrganizationScopeTest extends BaseIntegrationTest {

    @Autowired
    private InvoiceMapper invoiceMapper;

    @Autowired
    private BpPaymentMapper bpPaymentMapper;

    @Autowired
    private WorkRecordMapper workRecordMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @org.junit.jupiter.api.AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        insertCustomer();
        insertOrganization(100L);
        insertOrganization(200L);
        insertEngineer(9001L, 100L);
        insertEngineer(9002L, 200L);
        insertEngineer(9003L, 100L);
        insertEngineer(9004L, 100L);
        insertEngineer(9005L, 200L);
        insertProject(9001L);
        insertProject(9002L);
        insertProject(9003L);
        insertProject(9004L);
        insertProject(9005L);
        insertContract(9001L, 9001L, 9001L);
        insertContract(9002L, 9002L, 9002L);
        insertContract(9003L, 9003L, 9003L);
        insertContract(9004L, 9004L, 9004L);
        insertContract(9005L, 9005L, 9005L);
        // order-acceptance-workflow R3.3: 未検収契約は請求対象外のため、
        // 組織scopeの未請求実績検証に使う契約9004だけを明示的に検収不要契約にする。
        jdbcTemplate.update("UPDATE t_contract SET acceptance_required = 0, acceptance_exemption_reason = '検収不要特約' WHERE id = 9004");
        insertWorkRecord(9001L, 9001L, 100L, 1);
        insertWorkRecord(9002L, 9002L, 200L, 1);
        insertWorkRecord(9003L, 9003L, 100L, 1);
        insertWorkRecord(9004L, 9004L, 100L, 0);
        insertWorkRecord(9005L, 9005L, 200L, 1);

        insertInvoice(9001L, "SCOPE-MIXED");
        insertInvoiceItem(9001L, 9001L);
        insertInvoiceItem(9001L, 9002L);
        insertInvoice(9002L, "SCOPE-OWN");
        insertInvoiceItem(9002L, 9003L);
        insertInvoice(9003L, "SCOPE-FROZEN");
        insertInvoiceItem(9003L, 9005L);
        insertBpPayment(9201L, 9002L);
        insertBpPayment(9401L, 9004L);
    }

    private void insertOrganization(long id) {
        jdbcTemplate.update("INSERT INTO m_organization_unit (id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, ?, ?, 'DEPARTMENT', '2026-01-01', '有効', 0)",
                id, "scope-org-" + id, "scope-org-" + id);
    }

    private void insertCustomer() {
        jdbcTemplate.update("INSERT INTO m_customer (id, company_name, tenant_id, deleted_flag) VALUES (99, 'scope-customer', 'default', 0)");
    }

    @Test
    void 混在組織請求書は一部明細が可視でも一覧詳細PDF共通IDから除外する() {
        List<Long> visible = invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(100L), List.of(), LocalDate.of(2026, 7, 1));

        assertTrue(visible.contains(9002L));
        assertTrue(!visible.contains(9001L), "組織200の明細を含む請求書を組織100へ返さない");
    }

    @Test
    void 請求書生成SQLは組織内の未請求実績だけを返す() {
        List<UnbilledWorkRecordDto> rows = invoiceMapper.selectUnbilledWorkRecordsScoped(
                99L, "2026-07", LocalDate.of(2026, 7, 1), List.of(100L), List.of());

        assertEquals(List.of(9004L), rows.stream().map(UnbilledWorkRecordDto::getWorkRecordId).toList());
    }

    @Test
    void 凍結済み実績は異動後も過去請求と通知宛先を凍結組織へ帰属する() {
        jdbcTemplate.update("UPDATE t_engineer SET organization_id = 100 WHERE id = 9005");

        List<Long> organizationAInvoices = invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(100L), List.of(), LocalDate.of(2026, 7, 1));
        List<Long> organizationBInvoices = invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(200L), List.of(), LocalDate.of(2026, 7, 1));

        assertTrue(!organizationAInvoices.contains(9003L), "異動後の組織Aへ凍結済み組織Bの請求書を返さない");
        assertTrue(organizationBInvoices.contains(9003L), "凍結済み組織Bへ請求書を返す");
        assertEquals(List.of(200L), invoiceMapper.selectOrganizationIdsByInvoiceId(
                9003L, LocalDate.of(2026, 7, 1)));

        jdbcTemplate.update("UPDATE t_work_record SET organization_id = NULL, accounting_dimension_frozen = 1 WHERE id = 9004");
        insertInvoice(9004L, "SCOPE-FROZEN-NULL");
        insertInvoiceItem(9004L, 9004L);
        assertTrue(!invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(100L), List.of(), LocalDate.of(2026, 7, 1)).contains(9004L),
                "凍結済みNULLは現在の直属組織へフォールバックせず不可視");
    }

    @Test
    void BP一覧は凍結組織を優先し直属組織でaccountLinkなしも許可する() {
        jdbcTemplate.update("UPDATE t_engineer SET organization_id = 100 WHERE id = 9002");

        List<Long> organizationB = bpPaymentMapper.selectListWithDetailsScoped(
                "2026-07", null, null, List.of(200L), List.of(), LocalDate.of(2026, 7, 1))
                .stream().map(row -> row.getId()).toList();
        List<Long> organizationA = bpPaymentMapper.selectListWithDetailsScoped(
                "2026-07", null, null, List.of(100L), List.of(), LocalDate.of(2026, 7, 1))
                .stream().map(row -> row.getId()).toList();

        assertTrue(organizationB.contains(9201L), "凍結済みBPは凍結組織Bで可視");
        assertTrue(!organizationA.contains(9201L), "凍結済みBPは異動後の組織Aへ漏えいしない");
        assertTrue(organizationA.contains(9401L), "直属組織Aでaccount-linkなしのBPを可視");
        assertNull(workRecordMapper.selectByIdScoped(9004L, LocalDate.of(2026, 7, 1), false,
                List.of(200L), List.of(), null), "直属組織Aの勤怠は組織Bから不可視");
        assertTrue(workRecordMapper.selectByIdScoped(9004L, LocalDate.of(2026, 7, 1), false,
                List.of(100L), List.of(), null) != null, "直属組織Aの勤怠はaccount-linkなしでも可視");
    }

    @Test
    void 凍結NULLは対象月の要員履歴の帰属だけで可視になりUNKNOWNや履歴なしは不可視() {
        // #681: 履歴を見ずにNULLで凍結された既存行。要員9004の対象月履歴は組織100
        // （現在の所属を200へ変えても、履歴の100だけが帰属になる）。
        jdbcTemplate.update("UPDATE t_work_record SET organization_id = NULL, accounting_dimension_frozen = 1 WHERE id = 9004");
        jdbcTemplate.update("UPDATE t_engineer SET organization_id = 200 WHERE id = 9004");
        jdbcTemplate.update("INSERT INTO t_engineer_accounting_history "
                + "(engineer_id, organization_id, organization_history_status, valid_from, valid_to, deleted_flag) "
                + "VALUES (9004, 100, 'KNOWN', '2026-01-01', NULL, 0)");
        insertInvoice(9004L, "SCOPE-FROZEN-NULL-HISTORY");
        insertInvoiceItem(9004L, 9004L);

        assertTrue(invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(100L), List.of(), LocalDate.of(2026, 7, 1)).contains(9004L),
                "履歴組織100の請求書が可視");
        assertTrue(!invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(200L), List.of(), LocalDate.of(2026, 7, 1)).contains(9004L),
                "現在の所属200へは漏えいしない");
        assertEquals(List.of(100L), invoiceMapper.selectOrganizationIdsByInvoiceId(
                9004L, LocalDate.of(2026, 7, 1)));
        assertTrue(bpPaymentMapper.selectListWithDetailsScoped(
                "2026-07", null, null, List.of(100L), List.of(), LocalDate.of(2026, 7, 1))
                .stream().anyMatch(row -> row.getId() == 9401L), "BP支払も履歴組織で可視");
        assertTrue(workRecordMapper.selectByIdScoped(9004L, LocalDate.of(2026, 7, 1), false,
                List.of(100L), List.of(), null) != null, "勤怠詳細も履歴組織で可視");
        assertTrue(workRecordMapper.selectMonthlyGridScoped("2026-07", "2026-07-31",
                LocalDate.of(2026, 7, 1), false, List.of(100L), List.of(), null)
                .stream().anyMatch(row -> row.getContractId() == 9004L), "過去月グリッドも履歴組織で可視");
        assertNull(workRecordMapper.selectByIdScoped(9004L, LocalDate.of(2026, 7, 1), false,
                List.of(200L), List.of(), null), "他組織からは不可視");

        // UNKNOWN履歴は証明できる帰属ではない
        jdbcTemplate.update("UPDATE t_engineer_accounting_history SET organization_history_status = 'UNKNOWN' "
                + "WHERE engineer_id = 9004");
        assertTrue(!invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(100L), List.of(), LocalDate.of(2026, 7, 1)).contains(9004L),
                "UNKNOWN履歴の凍結NULLは不可視");
        assertNull(workRecordMapper.selectByIdScoped(9004L, LocalDate.of(2026, 7, 1), false,
                List.of(100L), List.of(), null));
    }

    @Test
    void 凍結NULLは初期履歴が対象月より後でも初期履歴の組織で可視になりUNKNOWN初期履歴は不可視() {
        // #731/#732: 要員9004の初期履歴は登録日2026-12-09開始（対象月2026-07より後）。
        // 現在の所属は200、初期履歴の組織は100、その後の異動先も200。
        jdbcTemplate.update("UPDATE t_work_record SET organization_id = NULL, accounting_dimension_frozen = 1 WHERE id = 9004");
        jdbcTemplate.update("UPDATE t_engineer SET organization_id = 200 WHERE id = 9004");
        jdbcTemplate.update("INSERT INTO t_engineer_accounting_history "
                + "(engineer_id, organization_id, organization_history_status, valid_from, valid_to, deleted_flag) "
                + "VALUES (9004, 100, 'KNOWN', '2026-12-09', '2026-12-31', 0)");
        jdbcTemplate.update("INSERT INTO t_engineer_accounting_history "
                + "(engineer_id, organization_id, organization_history_status, valid_from, valid_to, deleted_flag) "
                + "VALUES (9004, 200, 'KNOWN', '2027-01-01', NULL, 0)");
        insertInvoice(9004L, "SCOPE-FROZEN-NULL-INITIAL");
        insertInvoiceItem(9004L, 9004L);

        assertTrue(invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(100L), List.of(), LocalDate.of(2026, 7, 1)).contains(9004L),
                "初期履歴組織100の請求書が可視");
        assertTrue(!invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(200L), List.of(), LocalDate.of(2026, 7, 1)).contains(9004L),
                "現在の所属・異動先200へは漏えいしない");
        assertEquals(List.of(100L), invoiceMapper.selectOrganizationIdsByInvoiceId(
                9004L, LocalDate.of(2026, 7, 1)));
        assertTrue(bpPaymentMapper.selectListWithDetailsScoped(
                "2026-07", null, null, List.of(100L), List.of(), LocalDate.of(2026, 7, 1))
                .stream().anyMatch(row -> row.getId() == 9401L), "BP支払も初期履歴組織で可視");
        assertTrue(workRecordMapper.selectByIdScoped(9004L, LocalDate.of(2026, 7, 1), false,
                List.of(100L), List.of(), null) != null, "勤怠詳細も初期履歴組織で可視");
        assertTrue(workRecordMapper.selectMonthlyGridScoped("2026-07", "2026-07-31",
                LocalDate.of(2026, 7, 1), false, List.of(100L), List.of(), null)
                .stream().anyMatch(row -> row.getContractId() == 9004L), "過去月グリッドも初期履歴組織で可視");
        assertNull(workRecordMapper.selectByIdScoped(9004L, LocalDate.of(2026, 7, 1), false,
                List.of(200L), List.of(), null), "他組織からは不可視");

        // 初期履歴がUNKNOWNなら、後のKNOWN履歴があっても遮断を維持する
        jdbcTemplate.update("UPDATE t_engineer_accounting_history "
                + "SET organization_history_status = 'UNKNOWN', organization_id = NULL "
                + "WHERE engineer_id = 9004 AND valid_from = '2026-12-09'");
        assertTrue(!invoiceMapper.selectInvoiceIdsByOrganizationScope(
                List.of(100L), List.of(), LocalDate.of(2026, 7, 1)).contains(9004L),
                "UNKNOWN初期履歴の凍結NULLは不可視");
        assertNull(workRecordMapper.selectByIdScoped(9004L, LocalDate.of(2026, 7, 1), false,
                List.of(100L), List.of(), null));
    }

    @Test
    void 督促残高SQLは返還と旧入金済の境界でも負残高や満額残高を返さない() {
        // #1512 review 中2・低1: selectReminderBalances を実SQLで実行する。
        // 9101 部分入金 / 9102 入金行0件の旧入金済 / 9103 入金あり全額返還済 /
        // 9104 部分返還 / 9105 他tenant顧客 / 9106 scope外
        insertReminderInvoice(9101L, "RB-PARTIAL", 99L, "一部入金", 100000);
        insertPayment(9101L, 40000);
        insertReminderInvoice(9102L, "RB-LEGACY-PAID", 99L, "入金済", 50000);
        insertReminderInvoice(9103L, "RB-RETURNED", 99L, "返還済", 100000);
        insertPayment(9103L, 100000);
        insertReturnInvoice(9203L, 9103L, -100000);
        insertReminderInvoice(9104L, "RB-PART-RETURN", 99L, "一部返還", 100000);
        insertPayment(9104L, 30000);
        insertReturnInvoice(9204L, 9104L, -20000);
        jdbcTemplate.update("INSERT INTO m_customer (id, company_name, tenant_id, deleted_flag) "
                + "VALUES (98, 'other-tenant-customer', 'other', 0)");
        insertReminderInvoice(9105L, "RB-OTHER-TENANT", 98L, "送付済", 70000);
        insertReminderInvoice(9106L, "RB-OUT-OF-SCOPE", 99L, "送付済", 80000);

        var rows = invoiceMapper.selectReminderBalances("default", null,
                List.of(9101L, 9102L, 9103L, 9104L, 9105L, 9106L, 9203L),
                List.of(9101L, 9102L, 9103L, 9104L, 9105L),
                List.of(99L));
        var byId = new java.util.HashMap<Long, com.ses.dto.invoice.InvoiceBalanceDto>();
        rows.forEach(r -> byId.put(r.getInvoiceId(), r));

        // 他tenant・scope外・RETURN行自体は返らない
        assertEquals(java.util.Set.of(9101L, 9102L, 9103L, 9104L), byId.keySet());
        assertAmount(byId.get(9101L), 100000, 40000, 60000);
        // 旧入金済は満額残高にせず、入金済み=実効請求額・残高0
        assertAmount(byId.get(9102L), 50000, 50000, 0);
        // 全額返還済は負残高にせず残高0（合計を相殺しない）
        assertAmount(byId.get(9103L), 0, 0, 0);
        // 部分返還は実効請求額を表示し、請求額−入金済み=残高が追える
        assertAmount(byId.get(9104L), 80000, 30000, 50000);
    }

    @Test
    void 残高SQLは他法人の請求書を返さない() {
        // #1537: 法人が2種類ある時、一覧・エイジング・督促だけ他法人の
        // 請求額・残高が見え、詳細だけ403になっていた。残高SQLは
        // 請求書・顧客の両方が対象法人と一致する行だけを返す。
        jdbcTemplate.update("UPDATE m_customer SET legal_entity_id = 1 WHERE id = 99");
        jdbcTemplate.update("INSERT INTO m_customer (id, company_name, tenant_id, legal_entity_id, deleted_flag) "
                + "VALUES (97, 'legal2-customer', 'default', 2, 0)");
        insertLegalInvoice(9301L, "LEGAL-1", 99L, 1L);
        insertLegalInvoice(9302L, "LEGAL-2", 97L, 2L);
        // 請求書法人と顧客法人が食い違う行は詳細と同じくどちらにも出さない
        insertLegalInvoice(9303L, "LEGAL-MISMATCH", 99L, 2L);

        var reminderForLegal2 = invoiceMapper.selectReminderBalances("default", 2L,
                List.of(9301L, 9302L, 9303L), null, null);
        assertEquals(List.of(9302L),
                reminderForLegal2.stream().map(r -> r.getInvoiceId()).toList(),
                "督促残高は自法人だけ");
        var agingForLegal1 = invoiceMapper.selectOutstandingBalancesForTenant("default", 1L);
        assertTrue(agingForLegal1.stream().anyMatch(r -> r.getInvoiceId() == 9301L));
        assertTrue(agingForLegal1.stream().noneMatch(r -> r.getInvoiceId() == 9302L
                || r.getInvoiceId() == 9303L), "エイジングは他法人・法人不一致を返さない");
        var scopedForLegal2 = invoiceMapper.selectOutstandingBalancesScoped(
                "default", 2L, List.of(9301L, 9302L, 9303L), null);
        assertEquals(List.of(9302L),
                scopedForLegal2.stream().map(r -> r.getInvoiceId()).toList(),
                "組織scope付き残高も自法人だけ");
    }

    @Test
    void 横断検索は他法人と顧客法人不一致と削除済と他tenant顧客を返さない() {
        // #1537 review 中1・低3・低4: InvoiceSearchProvider の実SQL境界と法人未確定時の空返却。
        jdbcTemplate.update("UPDATE m_customer SET legal_entity_id = 1 WHERE id = 99");
        jdbcTemplate.update("INSERT INTO m_customer (id, company_name, tenant_id, legal_entity_id, deleted_flag) "
                + "VALUES (94, 'legal2-customer', 'default', 2, 0)");
        jdbcTemplate.update("INSERT INTO m_customer (id, company_name, tenant_id, legal_entity_id, deleted_flag) "
                + "VALUES (96, 'deleted-customer', 'default', 1, 1)");
        jdbcTemplate.update("INSERT INTO m_customer (id, company_name, tenant_id, legal_entity_id, deleted_flag) "
                + "VALUES (95, 'other-tenant-customer', 'other-tenant', 1, 0)");
        insertLegalInvoice(9401L, "SRCH-LEGAL-1", 99L, 1L);
        insertLegalInvoice(9402L, "SRCH-LEGAL-2", 94L, 2L);
        insertLegalInvoice(9403L, "SRCH-MISMATCH", 99L, 2L);
        insertLegalInvoice(9404L, "SRCH-DELETED-CUST", 96L, 1L);
        insertLegalInvoice(9405L, "SRCH-OTHER-TENANT", 95L, 1L);

        var provider = new com.ses.service.search.provider.InvoiceSearchProvider();
        var dataScope = org.mockito.Mockito.mock(com.ses.service.security.DataScopeService.class);
        var legalEntity = org.mockito.Mockito.mock(com.ses.service.security.LegalEntityContextService.class);
        org.mockito.Mockito.when(dataScope.isScoped()).thenReturn(false);
        org.mockito.Mockito.when(legalEntity.resolveLegalEntityIdForRead()).thenReturn(1L);
        org.springframework.test.util.ReflectionTestUtils.setField(provider, "invoiceMapper", invoiceMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(provider, "dataScopeService", dataScope);
        org.springframework.test.util.ReflectionTestUtils.setField(provider, "legalEntityContextService", legalEntity);
        var organizationScope = org.mockito.Mockito.mock(
                com.ses.service.security.OrganizationScopeService.class);
        org.mockito.Mockito.when(organizationScope.hasFullAccess()).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(
                provider, "organizationScopeService", organizationScope);

        var hitsFor1 = provider.search("SRCH-", 20);
        assertEquals(List.of(9401L), hitsFor1.stream().map(r -> r.getId()).toList());

        org.mockito.Mockito.when(legalEntity.resolveLegalEntityIdForRead()).thenReturn(2L);
        var hitsFor2 = provider.search("SRCH-", 20);
        assertEquals(List.of(9402L), hitsFor2.stream().map(r -> r.getId()).toList());

        org.mockito.Mockito.when(legalEntity.resolveLegalEntityIdForRead())
                .thenThrow(com.ses.common.exception.BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED"));
        assertTrue(provider.search("SRCH-", 20).isEmpty(), "法人未確定時は例外を投げず0件にする");

        org.springframework.test.util.ReflectionTestUtils.setField(provider, "legalEntityContextService", null);
        assertTrue(provider.search("SRCH-", 20).isEmpty(), "未配線時はfail-closedで0件にする");
    }

    @Test
    void 横断検索は同じ更新日時の請求書をページ間で漏らさず範囲内だけ返す() {
        // #1542: 実SQLのページングで、範囲外が1ページ（50件）を超えて並んでも範囲内の行へ届くこと。
        jdbcTemplate.update("UPDATE m_customer SET legal_entity_id = 1 WHERE id = 99");
        for (long id = 9500L; id < 9620L; id++) {
            insertLegalInvoice(id, "PAGE-" + id, 99L, 1L);
        }
        jdbcTemplate.update("UPDATE t_invoice SET updated_at = '2026-07-01 00:00:00' WHERE invoice_no LIKE 'PAGE-%'");
        var provider = new com.ses.service.search.provider.InvoiceSearchProvider();
        var dataScope = org.mockito.Mockito.mock(com.ses.service.security.DataScopeService.class);
        var legalEntity = org.mockito.Mockito.mock(com.ses.service.security.LegalEntityContextService.class);
        var organizationScope = org.mockito.Mockito.mock(com.ses.service.security.OrganizationScopeService.class);
        org.mockito.Mockito.when(legalEntity.resolveLegalEntityIdForRead()).thenReturn(1L);
        // 今日の顧客範囲が空でも、請求書ごとの範囲だけで決まる（一覧・詳細と同じ）。
        org.mockito.Mockito.when(dataScope.isScoped()).thenReturn(true);
        org.mockito.Mockito.when(dataScope.allowedCustomerIds()).thenReturn(java.util.Set.of());
        org.mockito.Mockito.when(organizationScope.allowedInvoiceIds(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.Set.of(9500L, 9560L, 9619L));
        org.springframework.test.util.ReflectionTestUtils.setField(provider, "invoiceMapper", invoiceMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(provider, "dataScopeService", dataScope);
        org.springframework.test.util.ReflectionTestUtils.setField(provider, "legalEntityContextService", legalEntity);
        org.springframework.test.util.ReflectionTestUtils.setField(provider, "organizationScopeService", organizationScope);

        assertEquals(List.of(9619L, 9560L, 9500L),
                provider.search("PAGE-", 10).stream().map(r -> r.getId()).toList());
    }

    private void insertLegalInvoice(long id, String invoiceNo, long customerId, long legalEntityId) {
        jdbcTemplate.update("INSERT INTO t_invoice (id, invoice_no, customer_id, legal_entity_id, "
                        + "billing_month, subtotal, tax, total, status, due_date, deleted_flag) "
                        + "VALUES (?, ?, ?, ?, '2026-07', 100000, 0, 100000, '送付済', '2026-08-31', 0)",
                id, invoiceNo, customerId, legalEntityId);
    }

    private void assertAmount(com.ses.dto.invoice.InvoiceBalanceDto row,
                              long total, long paidTotal, long balance) {
        assertEquals(0, java.math.BigDecimal.valueOf(total).compareTo(row.getTotal()),
                "total invoiceId=" + row.getInvoiceId());
        assertEquals(0, java.math.BigDecimal.valueOf(paidTotal).compareTo(row.getPaidTotal()),
                "paidTotal invoiceId=" + row.getInvoiceId());
        assertEquals(0, java.math.BigDecimal.valueOf(balance).compareTo(row.getBalance()),
                "balance invoiceId=" + row.getInvoiceId());
    }

    private void insertReminderInvoice(long id, String invoiceNo, long customerId,
                                       String status, long total) {
        jdbcTemplate.update("INSERT INTO t_invoice (id, invoice_no, customer_id, billing_month, "
                        + "subtotal, tax, total, status, deleted_flag) "
                        + "VALUES (?, ?, ?, '2026-07', ?, 0, ?, ?, 0)",
                id, invoiceNo, customerId, total, total, status);
    }

    private void insertPayment(long invoiceId, long amount) {
        jdbcTemplate.update("INSERT INTO t_invoice_payment (invoice_id, paid_date, amount, fee) "
                + "VALUES (?, '2026-07-20', ?, 0)", invoiceId, amount);
    }

    private void insertReturnInvoice(long id, long originalInvoiceId, long total) {
        jdbcTemplate.update("INSERT INTO t_invoice (id, invoice_no, customer_id, billing_month, "
                        + "subtotal, tax, total, status, invoice_type, original_invoice_id, deleted_flag) "
                        + "VALUES (?, ?, 99, '2026-07', ?, 0, ?, '返還済', 'RETURN', ?, 0)",
                id, "RB-RETURN-" + id, total, total, originalInvoiceId);
    }

    private void insertEngineer(long id, long organizationId) {
        jdbcTemplate.update("INSERT INTO t_engineer (id, full_name, employment_type, organization_id, tenant_id, deleted_flag) VALUES (?, ?, '正社員', ?, 'default', 0)",
                id, "scope-engineer-" + id, organizationId);
    }

    private void insertProject(long id) {
        jdbcTemplate.update("INSERT INTO t_project (id, project_name, customer_id, status, deleted_flag) VALUES (?, ?, 99, '募集中', 0)",
                id, "scope-project-" + id);
    }

    private void insertContract(long id, long engineerId, long projectId) {
        jdbcTemplate.update("INSERT INTO t_contract (id, contract_no, engineer_id, project_id, customer_id, tenant_id, start_date, selling_price, cost_price, status, deleted_flag) "
                        + "VALUES (?, ?, ?, ?, 99, 'default', '2026-01-01', 100000, 50000, '稼動中', 0)",
                id, "scope-contract-" + id, engineerId, projectId);
    }

    private void insertWorkRecord(long id, long contractId, long organizationId, int frozen) {
        jdbcTemplate.update("INSERT INTO t_work_record (id, contract_id, work_month, actual_hours, billing_amount, "
                        + "organization_id, accounting_dimension_frozen, status) "
                        + "VALUES (?, ?, '2026-07', 160, 100000, ?, ?, '確定')",
                id, contractId, organizationId, frozen);
    }

    private void insertInvoice(long id, String invoiceNo) {
        jdbcTemplate.update("INSERT INTO t_invoice (id, invoice_no, customer_id, billing_month, subtotal, tax, total, deleted_flag) "
                        + "VALUES (?, ?, 99, '2026-07', 100000, 10000, 110000, 0)",
                id, invoiceNo);
    }

    private void insertInvoiceItem(long invoiceId, long workRecordId) {
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, description, amount) VALUES (?, ?, 'scope', 100000)",
                invoiceId, workRecordId);
    }

    private void insertBpPayment(long id, long workRecordId) {
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, layer_order, amount, status, deleted_flag) "
                        + "VALUES (?, ?, 1, 50000, '未払', 0)", id, workRecordId);
    }
}
