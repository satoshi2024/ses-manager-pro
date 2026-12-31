package com.ses.order;

import com.ses.common.exception.BusinessException;
import com.ses.dto.order.SalesOrderDetailDto;
import com.ses.dto.order.SalesOrderSaveRequest;
import com.ses.entity.Contract;
import com.ses.entity.Quotation;
import com.ses.entity.SalesOrder;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.service.SalesOrderService;
import com.ses.test.DisableDefaultLegalEntityTestFixture;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T055対象限定テスト: 見積→注文→契約（L2〜L3）。
 * 条件引継ぎ・差分検出・契約化2回で1件・取消と契約化の競合。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
// Contractエンティティの全カラムSELECTに耐える完全スキーマを用意する
// （共有replayスキーマはrenewed_from_contract_id等が無いため、既存testと同じ@Sql方式を使う）。
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@DisableDefaultLegalEntityTestFixture
@com.ses.test.EnableDefaultTenantTestContext
class SalesOrderQuotationContractIntegrationTest {

    @Autowired private SalesOrderService orderService;
    @Autowired private com.ses.service.ContractService contractService;
    @Autowired private com.ses.service.QuotationService quotationService;
    @Autowired private QuotationMapper quotationMapper;
    @Autowired private ContractMapper contractMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private long customerId;
    private long engineerId;
    private long engineerId2;
    private long projectId;
    private final long legalEntityId = 7001L;

    @BeforeEach
    void setUp() {
        String suffix = "-" + System.nanoTime();
        TenantTestSecurity.ensureLegalEntity(jdbcTemplate, legalEntityId);
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name, trust_level, deleted_flag) VALUES ('default', ?, ?, 'B', 0)", legalEntityId, "F2顧客" + suffix);
        customerId = jdbcTemplate.queryForObject("SELECT id FROM m_customer WHERE company_name = ?", Long.class, "F2顧客" + suffix);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type, status) VALUES ('default', ?, ?, '正社員', 'Bench')", legalEntityId, "F2要員A" + suffix);
        engineerId = jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "F2要員A" + suffix);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type, status) VALUES ('default', ?, ?, '正社員', 'Bench')", legalEntityId, "F2要員B" + suffix);
        engineerId2 = jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "F2要員B" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (legal_entity_id, project_name, customer_id, status) VALUES (?, ?, ?, '募集中')", legalEntityId, "F2案件" + suffix, customerId);
        projectId = jdbcTemplate.queryForObject("SELECT id FROM t_project WHERE project_name = ?", Long.class, "F2案件" + suffix);
    }

    private Quotation newQuotation(String title, BigDecimal unitPrice, BigDecimal settlementMin, BigDecimal settlementMax) {
        Quotation q = new Quotation();
        q.setQuotationNo("Q-F2-" + System.nanoTime());
        q.setCustomerId(customerId);
        q.setProjectId(projectId);
        q.setEngineerId(engineerId);
        q.setTitle(title);
        q.setUnitPrice(unitPrice);
        q.setSettlementHoursMin(settlementMin);
        q.setSettlementHoursMax(settlementMax);
        q.setStatus("受注");
        quotationMapper.insert(q);
        return q;
    }

    @Test
    @DisplayName("見積→注文draft: 顧客・要員・案件・単価・精算幅を引き継ぎ、2回呼んでも1件")
    void quotationToOrderDraft() {
        Quotation q = newQuotation("F2見積", new BigDecimal("600000"), new BigDecimal("150.0"), new BigDecimal("180.0"));

        SalesOrder first = orderService.createDraftFromQuotation(q.getId());
        SalesOrder second = orderService.createDraftFromQuotation(q.getId());

        assertEquals(first.getId(), second.getId(), "同一見積からの注文は冪等（1件）");
        assertEquals(customerId, first.getCustomerId());
        assertEquals(q.getId(), first.getQuotationId());
        assertEquals("下書き", first.getStatus());

        SalesOrderDetailDto detail = orderService.detail(first.getId());
        assertEquals(1, detail.getLines().size());
        assertEquals(engineerId, detail.getLines().get(0).getEngineerId());
        assertEquals(projectId, detail.getLines().get(0).getProjectId());
        assertEquals(0, new BigDecimal("600000").compareTo(detail.getLines().get(0).getUnitPrice()));
        assertEquals(0, new BigDecimal("150.0").compareTo(detail.getLines().get(0).getSettlementMin()));
        assertEquals(0, new BigDecimal("180.0").compareTo(detail.getLines().get(0).getSettlementMax()));
    }

    @Test
    @DisplayName("条件差分: 見積と注文単価が異なると差分が表示され、承認なしでは契約化できない")
    void conditionDiffBlocksContracting() {
        Quotation q = newQuotation("F2差分見積", new BigDecimal("600000"), new BigDecimal("150.0"), new BigDecimal("180.0"));
        SalesOrder order = orderService.createDraftFromQuotation(q.getId());

        // 注文単価を引き下げて条件差分を作る
        SalesOrderSaveRequest req = new SalesOrderSaveRequest();
        req.setLegalEntityId(legalEntityId);
        req.setCustomerId(customerId);
        req.setVersion(0);
        req.setOrderDate(LocalDate.now());
        SalesOrderSaveRequest.Line line = new SalesOrderSaveRequest.Line();
        line.setEngineerId(engineerId);
        line.setProjectId(projectId);
        line.setUnitPrice(new BigDecimal("550000"));
        line.setSettlementMin(new BigDecimal("140.0"));
        line.setSettlementMax(new BigDecimal("180.0"));
        req.setLines(List.of(line));
        orderService.updateFromRequest(order.getId(), req);

        SalesOrderDetailDto detail = orderService.detail(order.getId());
        assertFalse(detail.getDiffs().isEmpty(), "単価・精算下限の差分が検出されるはず");

        orderService.changeStatus(order.getId(), "受領確認");
        orderService.changeStatus(order.getId(), "注文請提出");
        assertThrows(BusinessException.class, () -> orderService.createContractDrafts(order.getId()),
                "条件差分が承認されていない注文は契約化できない");
    }

    @Test
    @DisplayName("契約化: 2明細→2契約、2回実行しても1明細1契約（冪等）")
    void contractDraftIdempotentPerLine() {
        Quotation q = newQuotation("F2複数明細", new BigDecimal("600000"), null, null);

        // 注文を更新して2明細にする（要員A・要員B）
        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        SalesOrderSaveRequest req = new SalesOrderSaveRequest();
        req.setLegalEntityId(legalEntityId);
        req.setCustomerId(customerId);
        req.setVersion(0);
        req.setOrderDate(LocalDate.now());
        SalesOrderSaveRequest.Line l1 = new SalesOrderSaveRequest.Line();
        l1.setEngineerId(engineerId);
        l1.setProjectId(projectId);
        l1.setUnitPrice(new BigDecimal("600000"));
        // 見積単価と同じ単価に揃える（見積由来の明細が差分にならないようにする）
        SalesOrderSaveRequest.Line l2 = new SalesOrderSaveRequest.Line();
        l2.setEngineerId(engineerId2);
        l2.setProjectId(projectId);
        l2.setUnitPrice(new BigDecimal("600000"));
        req.setLines(List.of(l1, l2));
        orderService.updateFromRequest(order.getId(), req);

        orderService.changeStatus(order.getId(), "受領確認");
        orderService.changeStatus(order.getId(), "注文請提出");

        List<Contract> firstRun = orderService.createContractDrafts(order.getId());
        List<Contract> secondRun = orderService.createContractDrafts(order.getId());

        assertEquals(2, firstRun.size(), "2明細から2契約が生成される");
        assertEquals(2, secondRun.size(), "2回目の契約化も明細ごとに1件ずつ（冪等）");
        assertEquals(firstRun.get(0).getId(), secondRun.get(0).getId(),
                "同一明細から2件目の契約が作られない（order_line_id UNIQUE）");
        assertEquals(firstRun.get(1).getId(), secondRun.get(1).getId(),
                "同一明細から2件目の契約が作られない（order_line_id UNIQUE）");

        SalesOrder after = orderService.getById(order.getId());
        assertEquals("契約化", after.getStatus(), "全明細の契約化後に注文は契約化へ遷移する");
    }

    @Test
    @DisplayName("競合: 注文を取消すると契約化できない")
    void cancelledOrderCannotContract() {
        Quotation q = newQuotation("F2取消", new BigDecimal("600000"), null, null);
        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        orderService.changeStatus(order.getId(), "取消");

        assertThrows(BusinessException.class, () -> orderService.createContractDrafts(order.getId()));
    }

    @Test
    @DisplayName("案件未設定の注文は契約化できず明確なエラーを返す（t_contract.project_id NOT NULL）")
    void contractWithoutProjectRejected() {
        Quotation q = newQuotation("F2案件なし", new BigDecimal("600000"), null, null);
        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        // 見積・注文明細とも案件を外す（案件未設定の注文）
        jdbcTemplate.update("UPDATE t_quotation SET project_id = NULL WHERE id = ?", q.getId());
        jdbcTemplate.update("UPDATE t_sales_order_line SET project_id = NULL WHERE order_id = ?", order.getId());
        orderService.changeStatus(order.getId(), "受領確認");
        orderService.changeStatus(order.getId(), "注文請提出");

        // 見積に案件が無い → 注文明細の案件も無い → 契約化はエラー（SQLのNOT NULL違反ではなく明確なメッセージ）
        BusinessException ex = assertThrows(BusinessException.class,
                () -> orderService.createContractDrafts(order.getId()));
        assertTrue(ex.getMessage().contains("error.order.projectRequired"), ex.getMessage());
    }

    @Test
    @DisplayName("注文明細の案件未設定でも生成元見積の案件を引き継いで契約化できる")
    void contractFallsBackToQuotationProject() {
        Quotation q = newQuotation("F2見積案件引継ぎ", new BigDecimal("600000"), null, null);
        // 見積に案件を設定
        jdbcTemplate.update("UPDATE t_quotation SET project_id = ? WHERE id = ?", projectId, q.getId());

        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        // 明細の案件を意図的にnullへ戻す（fallback対象を作る）
        jdbcTemplate.update("UPDATE t_sales_order_line SET project_id = NULL WHERE order_id = ?", order.getId());

        orderService.changeStatus(order.getId(), "受領確認");
        orderService.changeStatus(order.getId(), "注文請提出");
        List<Contract> contracts = orderService.createContractDrafts(order.getId());
        assertEquals(1, contracts.size());
        assertEquals(projectId, contracts.get(0).getProjectId(), "生成元見積の案件を引き継ぐ");
    }

    @Test
    @DisplayName("承認適用からの取消: 契約化済み注文を applyCancellation で取消できる")
    void applyCancellationFromApproval() {
        Quotation q = newQuotation("F2承認取消", new BigDecimal("600000"), null, null);
        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        orderService.changeStatus(order.getId(), "受領確認");
        orderService.changeStatus(order.getId(), "注文請提出");
        orderService.createContractDrafts(order.getId());

        assertEquals("契約化", orderService.getById(order.getId()).getStatus());
        orderService.applyCancellation(order.getId());
        assertEquals("取消", orderService.getById(order.getId()).getStatus());
    }

    @Test
    @DisplayName("#762 見積受注の契約ドラフトがある注文は契約化で新規作成せず既存ドラフトを結び付けて再利用する")
    void contractizationReusesQuotationDraft() {
        Quotation q = newQuotation("F2ドラフト再利用", new BigDecimal("700000"),
                new BigDecimal("140.0"), new BigDecimal("180.0"));
        // 見積受注時に契約ドラフトを生成し、原価だけ編集しておく（再利用で保持されること）。
        Contract draft = contractService.createDraftFromQuotation(q);
        jdbcTemplate.update("UPDATE t_contract SET cost_price = 500000 WHERE id = ?", draft.getId());

        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        // 注文期間はドラフト既定（翌月1日開始）と違う条件にする。単価・精算は見積と同じ（差分承認なし）。
        SalesOrderSaveRequest req = new SalesOrderSaveRequest();
        req.setLegalEntityId(legalEntityId);
        req.setCustomerId(customerId);
        req.setVersion(0);
        req.setOrderDate(LocalDate.now());
        req.setStartDate(LocalDate.now().plusDays(10));
        req.setEndDate(LocalDate.now().plusMonths(6));
        SalesOrderSaveRequest.Line line = new SalesOrderSaveRequest.Line();
        line.setEngineerId(engineerId);
        line.setProjectId(projectId);
        line.setUnitPrice(new BigDecimal("700000"));
        line.setSettlementMin(new BigDecimal("140.0"));
        line.setSettlementMax(new BigDecimal("180.0"));
        req.setLines(List.of(line));
        orderService.updateFromRequest(order.getId(), req);
        orderService.changeStatus(order.getId(), "受領確認");
        orderService.changeStatus(order.getId(), "注文請提出");

        List<Contract> contracts = orderService.createContractDrafts(order.getId());

        assertEquals(1, contracts.size());
        assertEquals(draft.getId(), contracts.get(0).getId(), "新規契約を作らず既存ドラフトを再利用する");
        assertNotNull(contracts.get(0).getOrderLineId(), "既存ドラフトが注文明細へ結び付く");
        assertEquals(LocalDate.now().plusDays(10), contracts.get(0).getStartDate(), "期間は注文条件へ同期する");
        assertEquals(LocalDate.now().plusMonths(6), contracts.get(0).getEndDate());
        assertEquals(0, new BigDecimal("700000").compareTo(contracts.get(0).getSellingPrice()));
        assertEquals(0, new BigDecimal("500000").compareTo(contracts.get(0).getCostPrice()),
                "ドラフト側で編集した原価は保持する");
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract WHERE quotation_id = ? AND deleted_flag = 0",
                Integer.class, q.getId()), "同じ見積の契約は1件だけ");
        // 見積一覧の「契約ドラフト生成を申請」ボタン非表示判定（#762）。
        assertTrue(quotationService.quotationIdsWithContract(List.of(q.getId())).contains(q.getId()));
    }

    @Test
    @DisplayName("#762 条件の違う稼動中契約が見積由来である注文は、重複契約を作らず理由を示して契約化を拒否する")
    void contractizationRejectsNonReusableActiveQuotationContract() {
        Quotation q = newQuotation("F2再利用不可", new BigDecimal("700000"), null, null);
        Contract draft = contractService.createDraftFromQuotation(q);
        // ドラフトが既に稼動中になり、単価も注文（見積単価）と違う状態。
        jdbcTemplate.update("UPDATE t_contract SET status = '稼動中', selling_price = 650000 WHERE id = ?",
                draft.getId());

        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        orderService.changeStatus(order.getId(), "受領確認");
        orderService.changeStatus(order.getId(), "注文請提出");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> orderService.createContractDrafts(order.getId()));
        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("error.contract.quotationDraftNotReusable"), ex.getMessage());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract WHERE quotation_id = ? AND deleted_flag = 0",
                Integer.class, q.getId()), "拒否時に2件目を作らない");
    }

    @Test
    @DisplayName("#762 要員が違う明細は見積ドラフトを奪わず新規作成し、ドラフトは未結付のまま残る")
    void contractizationForOtherEngineerDoesNotStealQuotationDraft() {
        Quotation q = newQuotation("F2要員違い", new BigDecimal("700000"), null, null);
        Contract draft = contractService.createDraftFromQuotation(q);

        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        // 注文明細の要員だけ差し替える（単価は見積と同じ）。
        jdbcTemplate.update("UPDATE t_sales_order_line SET engineer_id = ? WHERE order_id = ?",
                engineerId2, order.getId());
        orderService.changeStatus(order.getId(), "受領確認");
        orderService.changeStatus(order.getId(), "注文請提出");

        List<Contract> contracts = orderService.createContractDrafts(order.getId());
        assertEquals(1, contracts.size());
        assertNotEquals(draft.getId(), contracts.get(0).getId());
        assertEquals(engineerId2, contracts.get(0).getEngineerId());
        assertNull(jdbcTemplate.queryForObject(
                "SELECT order_line_id FROM t_contract WHERE id = ?", Long.class, draft.getId()),
                "要員Aのドラフトは結び付けられない");
    }

    private SalesOrderSaveRequest orderRequest(long customer, Long quotationId) {
        SalesOrderSaveRequest req = new SalesOrderSaveRequest();
        req.setLegalEntityId(legalEntityId);
        req.setCustomerId(customer);
        req.setVersion(0);
        req.setQuotationId(quotationId);
        req.setOrderDate(LocalDate.now());
        SalesOrderSaveRequest.Line line = new SalesOrderSaveRequest.Line();
        line.setEngineerId(engineerId);
        line.setProjectId(projectId);
        line.setUnitPrice(new BigDecimal("600000"));
        req.setLines(List.of(line));
        return req;
    }

    private long anotherCustomer() {
        String name = "F2別顧客-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name, trust_level, deleted_flag) VALUES ('default', ?, ?, 'B', 0)", legalEntityId, name);
        return jdbcTemplate.queryForObject("SELECT id FROM m_customer WHERE company_name = ?", Long.class, name);
    }

    @Test
    @DisplayName("#632 使用中の見積は409、注文を削除した見積は作り直せる")
    void deletedOrderQuotationCanBeReused() {
        Quotation q = newQuotation("F2作り直し", new BigDecimal("600000"), null, null);
        SalesOrder first = orderService.createFromRequest(orderRequest(customerId, q.getId()));

        BusinessException duplicate = assertThrows(BusinessException.class,
                () -> orderService.createFromRequest(orderRequest(customerId, q.getId())));
        assertEquals(409, duplicate.getCode());
        assertTrue(duplicate.getMessage().contains("error.order.quotationAlreadyUsed"), duplicate.getMessage());

        orderService.deleteOrder(first.getId());
        SalesOrder recreated = orderService.createFromRequest(orderRequest(customerId, q.getId()));
        assertNotEquals(first.getId(), recreated.getId());
        assertEquals(q.getId(), recreated.getQuotationId());

        // 見積→注文draft経路でも、削除後は同じ見積から作り直せる
        orderService.deleteOrder(recreated.getId());
        assertEquals(q.getId(), orderService.createDraftFromQuotation(q.getId()).getQuotationId());
    }

    @Test
    @DisplayName("#633 別の顧客の見積を指定した注文の作成・更新を拒否する")
    void quotationOfAnotherCustomerRejected() {
        Quotation q = newQuotation("F2別顧客見積", new BigDecimal("600000"), null, null);
        long other = anotherCustomer();

        BusinessException create = assertThrows(BusinessException.class,
                () -> orderService.createFromRequest(orderRequest(other, q.getId())));
        assertTrue(create.getMessage().contains("error.order.quotationCustomerMismatch"), create.getMessage());

        // 見積なしで作った別顧客の注文へ、更新で付け替えることもできない
        SalesOrder order = orderService.createFromRequest(orderRequest(other, null));
        BusinessException update = assertThrows(BusinessException.class,
                () -> orderService.updateFromRequest(order.getId(), orderRequest(other, q.getId())));
        assertTrue(update.getMessage().contains("error.order.quotationCustomerMismatch"), update.getMessage());

        // 見積紐付けを保持したまま顧客だけ差し替える更新も拒否する（quotationId未送信）
        SalesOrder own = orderService.createFromRequest(orderRequest(customerId, q.getId()));
        BusinessException swap = assertThrows(BusinessException.class,
                () -> orderService.updateFromRequest(own.getId(), orderRequest(other, null)));
        assertTrue(swap.getMessage().contains("error.order.quotationCustomerMismatch"), swap.getMessage());
    }

    @Test
    @DisplayName("#670 下書き・提出済・失注・期限切れの見積は注文に紐付けできず、保持中の注文編集は止めない")
    void unusableQuotationRejected() {
        for (String status : List.of("下書き", "提出済", "失注")) {
            Quotation q = newQuotation("F2" + status, new BigDecimal("600000"), null, null);
            jdbcTemplate.update("UPDATE t_quotation SET status = ? WHERE id = ?", status, q.getId());
            BusinessException e = assertThrows(BusinessException.class,
                    () -> orderService.createFromRequest(orderRequest(customerId, q.getId())), status);
            assertEquals(409, e.getCode());
            assertTrue(e.getMessage().contains("error.order.quotationNotAccepted"), e.getMessage());
            assertThrows(BusinessException.class, () -> orderService.createDraftFromQuotation(q.getId()), status);
        }
        Quotation expired = newQuotation("F2期限切れ", new BigDecimal("600000"), null, null);
        jdbcTemplate.update("UPDATE t_quotation SET valid_until = ? WHERE id = ?",
                LocalDate.now().minusDays(1), expired.getId());
        BusinessException e = assertThrows(BusinessException.class,
                () -> orderService.createFromRequest(orderRequest(customerId, expired.getId())));
        assertTrue(e.getMessage().contains("error.order.quotationExpired"), e.getMessage());
        // 更新で期限切れ見積へ付け替えることもできない
        SalesOrder plain = orderService.createFromRequest(orderRequest(customerId, null));
        assertThrows(BusinessException.class,
                () -> orderService.updateFromRequest(plain.getId(), orderRequest(customerId, expired.getId())));

        // 有効な受注見積で作った注文は、後から期限が過ぎても見積を変えない編集は通る
        Quotation ok = newQuotation("F2有効", new BigDecimal("600000"), null, null);
        jdbcTemplate.update("UPDATE t_quotation SET valid_until = ? WHERE id = ?",
                LocalDate.now().plusMonths(1), ok.getId());
        SalesOrder order = orderService.createFromRequest(orderRequest(customerId, ok.getId()));
        jdbcTemplate.update("UPDATE t_quotation SET valid_until = ? WHERE id = ?",
                LocalDate.now().minusDays(1), ok.getId());
        assertEquals(ok.getId(),
                orderService.updateFromRequest(order.getId(), orderRequest(customerId, null)).getQuotationId());
        // 冪等な見積→注文draftも既存注文を返す
        assertEquals(order.getId(), orderService.createDraftFromQuotation(ok.getId()).getId());
    }

    @Test
    @DisplayName("#826 複数行見積→注文: 行ごとの単価・精算・over/underと取引条件を引き継ぎ、受領確認で請書日固定")
    void quotationLinesToOrderLinesAndAcknowledgement() {
        Quotation q = newQuotation("F2複数行見積", new BigDecimal("900000"),
                new BigDecimal("140.0"), new BigDecimal("180.0"));
        jdbcTemplate.update("UPDATE t_quotation SET work_period_from = ?, work_period_to = ?, "
                        + "work_location = ?, contract_type = ?, settlement_unit_minutes = 15, "
                        + "settlement_method = '上下割', payment_terms = ? WHERE id = ?",
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31),
                "東京都千代田区", "準委任契約", "月末締め 翌月末払い", q.getId());
        jdbcTemplate.update("INSERT INTO t_quotation_line (quotation_id, line_no, engineer_id, "
                        + "work_description, unit_price, settlement_min, settlement_max, "
                        + "over_unit_price, under_unit_price, deleted_flag) VALUES (?, 1, ?, ?, 900000, 140, 180, 5000, 6428, 0)",
                q.getId(), engineerId, "詳細設計");
        jdbcTemplate.update("INSERT INTO t_quotation_line (quotation_id, line_no, engineer_id, "
                        + "work_description, unit_price, settlement_min, settlement_max, "
                        + "over_unit_price, under_unit_price, deleted_flag) VALUES (?, 2, ?, ?, 700000, 140, 180, 3888, 5000, 0)",
                q.getId(), engineerId2, "テスト");

        SalesOrder order = orderService.createDraftFromQuotation(q.getId());
        SalesOrderDetailDto detail = orderService.detail(order.getId());

        assertEquals(LocalDate.of(2027, 1, 1), detail.getStartDate());
        assertEquals(LocalDate.of(2027, 3, 31), detail.getEndDate());
        assertEquals("東京都千代田区", detail.getWorkLocation());
        assertEquals("準委任契約", detail.getContractType());
        assertEquals(15, detail.getSettlementUnitMinutes());
        assertEquals("上下割", detail.getSettlementMethod());
        assertEquals("月末締め 翌月末払い", detail.getPaymentTermsSnapshot());
        assertEquals(2, detail.getLines().size());
        assertEquals("詳細設計", detail.getLines().get(0).getWorkDescription());
        assertEquals(LocalDate.of(2027, 1, 1), detail.getLines().get(0).getPeriodFrom());
        assertEquals(LocalDate.of(2027, 3, 31), detail.getLines().get(0).getPeriodTo());
        assertEquals(0, new BigDecimal("900000").compareTo(detail.getLines().get(0).getUnitPrice()));
        assertEquals(0, new BigDecimal("5000").compareTo(detail.getLines().get(0).getOverUnitPrice()));
        assertEquals(0, new BigDecimal("6428").compareTo(detail.getLines().get(0).getUnderUnitPrice()));
        assertEquals(engineerId2, detail.getLines().get(1).getEngineerId());
        assertEquals(0, new BigDecimal("700000").compareTo(detail.getLines().get(1).getUnitPrice()));
        assertEquals(0, new BigDecimal("3888").compareTo(detail.getLines().get(1).getOverUnitPrice()));
        assertTrue(detail.getDiffs().isEmpty(), "見積行と一致するので差分なし: " + detail.getDiffs());

        orderService.changeStatus(order.getId(), "受領確認");
        SalesOrder after = orderService.getById(order.getId());
        assertEquals(LocalDate.now(), after.getAcknowledgedDate(), "請書日は受領確認で当日固定");
        assertNotNull(after.getCustomerContactSnapshotJson(), "宛名snapshotが凍結される");
        assertEquals(0, new BigDecimal("1600000").compareTo(after.getTotalAmountSnapshot()),
                "totalAmountSnapshotは税抜月額合計のまま");
    }

    // ===== #1691 同時編集の版確認 =====

    private Quotation draftQuotationWithLine() {
        Quotation q = new Quotation();
        q.setCustomerId(customerId);
        q.setProjectId(projectId);
        q.setTitle("同時編集見積");
        q.setRemarks("初期備考");
        com.ses.entity.QuotationLine line = new com.ses.entity.QuotationLine();
        line.setEngineerId(engineerId);
        line.setUnitPrice(new BigDecimal("600000"));
        q.setLines(new java.util.ArrayList<>(List.of(line)));
        quotationService.saveWithBusinessRules(q);
        return quotationMapper.selectById(q.getId());
    }

    private Quotation quotationEdit(Long id, Integer version, String remarks, int lineCount) {
        Quotation edit = new Quotation();
        edit.setId(id);
        edit.setCustomerId(customerId);
        edit.setProjectId(projectId);
        edit.setTitle("同時編集見積");
        edit.setRemarks(remarks);
        edit.setVersion(version);
        java.util.List<com.ses.entity.QuotationLine> lines = new java.util.ArrayList<>();
        for (int i = 0; i < lineCount; i++) {
            com.ses.entity.QuotationLine line = new com.ses.entity.QuotationLine();
            line.setEngineerId(i == 0 ? engineerId : engineerId2);
            line.setUnitPrice(new BigDecimal("600000"));
            lines.add(line);
        }
        edit.setLines(lines);
        return edit;
    }

    @Test
    @DisplayName("#1691 見積: 古い版・版なしの保存は409/400で明細と見出しが先の保存のまま残る")
    void quotationStaleVersionRejected() {
        Quotation created = draftQuotationWithLine();
        Integer openedVersion = created.getVersion();

        // Aが明細を1行足して保存する。
        quotationService.updateWithBusinessRules(
                quotationEdit(created.getId(), openedVersion, "Aの備考", 2));

        // Bは開いたままの古い版で備考だけ変えて保存する。
        BusinessException stale = assertThrows(BusinessException.class, () ->
                quotationService.updateWithBusinessRules(
                        quotationEdit(created.getId(), openedVersion, "Bの備考", 1)));
        assertEquals(409, stale.getCode());
        assertTrue(stale.getMessage().contains("error.common.optimisticLock"), stale.getMessage());

        BusinessException missing = assertThrows(BusinessException.class, () ->
                quotationService.updateWithBusinessRules(
                        quotationEdit(created.getId(), null, "版なし", 1)));
        assertEquals(400, missing.getCode());

        Quotation after = quotationMapper.selectById(created.getId());
        assertEquals("Aの備考", after.getRemarks());
        assertEquals(2, quotationService.listLines(created.getId()).size());
    }

    @Test
    @DisplayName("#1691 注文: 古い版・版なしの保存は409/400で明細と見出しが先の保存のまま残る")
    void salesOrderStaleVersionRejected() {
        SalesOrder order = orderService.createFromRequest(orderRequest(customerId, null));
        Integer openedVersion = orderService.detail(order.getId()).getVersion();

        SalesOrderSaveRequest a = orderRequest(customerId, null);
        a.setVersion(openedVersion);
        a.setCustomerPoNo("PO-A");
        SalesOrderSaveRequest.Line aLine = new SalesOrderSaveRequest.Line();
        aLine.setEngineerId(engineerId2);
        aLine.setProjectId(projectId);
        aLine.setUnitPrice(new BigDecimal("700000"));
        a.setLines(List.of(a.getLines().get(0), aLine));
        orderService.updateFromRequest(order.getId(), a);

        SalesOrderSaveRequest b = orderRequest(customerId, null);
        b.setVersion(openedVersion);
        b.setCustomerPoNo("PO-B");
        BusinessException stale = assertThrows(BusinessException.class,
                () -> orderService.updateFromRequest(order.getId(), b));
        assertEquals(409, stale.getCode());
        assertTrue(stale.getMessage().contains("error.common.optimisticLock"), stale.getMessage());

        SalesOrderSaveRequest noVersion = orderRequest(customerId, null);
        noVersion.setVersion(null);
        BusinessException missing = assertThrows(BusinessException.class,
                () -> orderService.updateFromRequest(order.getId(), noVersion));
        assertEquals(400, missing.getCode());

        SalesOrderDetailDto after = orderService.detail(order.getId());
        assertEquals("PO-A", after.getCustomerPoNo());
        assertEquals(2, after.getLines().size());
        assertEquals(engineerId2, after.getLines().get(1).getEngineerId());
    }

    @Test
    @DisplayName("#1691 注文: 受注（受領確認）後の編集・削除は409で明細も注文も残る")
    void salesOrderEditAndDeleteAfterReceivedRejected() {
        SalesOrder order = orderService.createFromRequest(orderRequest(customerId, null));
        Integer openedVersion = orderService.detail(order.getId()).getVersion();
        orderService.changeStatus(order.getId(), "受領確認");

        SalesOrderSaveRequest edit = orderRequest(customerId, null);
        edit.setVersion(openedVersion);
        edit.setCustomerPoNo("PO-受注後");
        BusinessException editEx = assertThrows(BusinessException.class,
                () -> orderService.updateFromRequest(order.getId(), edit));
        assertEquals(409, editEx.getCode());

        BusinessException deleteEx = assertThrows(BusinessException.class,
                () -> orderService.deleteOrder(order.getId()));
        assertEquals(409, deleteEx.getCode());

        SalesOrderDetailDto after = orderService.detail(order.getId());
        assertEquals("受領確認", after.getStatus());
        assertEquals(1, after.getLines().size());
        assertEquals(engineerId, after.getLines().get(0).getEngineerId());
    }

}
