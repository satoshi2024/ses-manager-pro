package com.ses.service.impl;

import com.ses.entity.Contract;
import com.ses.mapper.ContractMapper;
import com.ses.service.ContractRenewalService;
import com.ses.service.ContractService;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 契約番号の採番と自動更新の草案の有無（ENT-CONTRACT-NO）: 数える範囲を、その数を使う判断と UNIQUE に揃える。
 * <p>
 * 1. その月の最後の番号は、{@code t_contract.contract_no} の UNIQUE（DB 全体）と同じ範囲から引く。担当営業・顧客・要員・
 * 案件・案件の作成者のどれかが論理削除された契約、{@code tenant_id} が NULL か別の tenant の契約、論理削除した契約が
 * その月の最大の番号を持っていても、次の契約はその次の番号で作れること。以前は最後の番号を引く SQL がこれらの契約を
 * 除いていたため、除かれた契約と同じ番号を毎回作り、3回の再試行も同じ番号で UNIQUE に当たって、その開始月の契約が
 * 作れなくなり続けた。
 * <p>
 * 2. 同じ接頭辞で形の違う番号が DB にあっても、採番は末尾が4桁の数字の番号だけを数える。以前は {@code MAX} が文字列の比較で
 * それを選び、{@code Integer.parseInt} が {@code NumberFormatException} で落ちていた。手で入れる経路（API の {@code contractNo}）は、
 * 全角・前後の空白を正規化し、{@code C-} で始まるのに採番の形でない番号を拒む（review F2）。
 * <p>
 * 3. 自動更新の草案の有無は、同じ元の契約を指す全ての契約（論理削除・関連の削除・tenant を問わない）から数える。以前は
 * 草案の担当営業などが論理削除されると草案を数えず、2つ目の草案を作ろうとして {@code uk_contract_active_renewal_source}
 * に当たり、毎日の自動更新が止まり続けた。
 * <p>
 * 4. 提案・見積・注文明細から契約を作る時の冪等の検索は、見える契約を返し（以前の通り）、見えない契約（上の範囲から外れた契約）が
 * その提案・見積・注文明細を使っていれば、作らずに原因の分かるエラー（409）にする。数える範囲は UNIQUE と同じ（提案は
 * {@code uk_contract_active_proposal}＝論理削除していない行、注文明細は {@code uk_contract_order_line}＝論理削除した行も含む全ての行。
 * 見積は UNIQUE が無いので提案と同じ）。以前は見えない契約を見落として2つ目を作ろうとし、MySQL では UNIQUE に当たって番号の衝突と
 * 誤って3回再試行した後「採番に失敗」になり、UNIQUE の無い H2（提案）と見積では2つ目ができていた。
 * <p>
 * 共有の H2 では、他の試験の {@code engineer-schema-h2.sql} が t_contract を UNIQUE の無い形で作り直していることがあり、
 * {@code uk_contract_active_renewal_source}（V18）はそもそも H2 に無い。このため UNIQUE 違反（再試行の尽き）に頼らず、
 * 振られた番号と草案の件数そのものを確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnableDefaultTenantTestContext
class ContractNumberingScopeTest {

    /** 他の試験の契約と重ならない開始月。各 case は試験の tx の rollback で消える。 */
    private static final LocalDate START = LocalDate.of(2093, 1, 15);
    private static final String PREFIX = "C-209301-";
    private static final String TENANT = "default";

    @Autowired
    private ContractService contractService;

    @Autowired
    private ContractMapper contractMapper;

    @Autowired
    private ContractRenewalService contractRenewalService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** その月の最大の番号を持つ契約を、通常の採番の範囲から外す方法。 */
    enum Exclusion {
        担当営業の口座を論理削除((jdbc, refs) -> jdbc.update("UPDATE sys_user SET deleted_flag = 1 WHERE id = ?", refs.salesUserId())),
        顧客を論理削除((jdbc, refs) -> jdbc.update("UPDATE m_customer SET deleted_flag = 1 WHERE id = ?", refs.customerId())),
        要員を論理削除((jdbc, refs) -> jdbc.update("UPDATE t_engineer SET deleted_flag = 1 WHERE id = ?", refs.engineerId())),
        案件を論理削除((jdbc, refs) -> jdbc.update("UPDATE t_project SET deleted_flag = 1 WHERE id = ?", refs.projectId())),
        案件の作成者を論理削除((jdbc, refs) -> jdbc.update("UPDATE sys_user SET deleted_flag = 1 WHERE id = ?", refs.projectCreatorId())),
        契約のtenantがNULL((jdbc, refs) -> jdbc.update("UPDATE t_contract SET tenant_id = NULL WHERE id = ?", refs.contractId())),
        契約が別のtenant((jdbc, refs) -> jdbc.update("UPDATE t_contract SET tenant_id = 'tenant-other' WHERE id = ?", refs.contractId())),
        /** MyBatis-Plus の論理削除が手書きの @Select に掛からないことの確かめ（直す前から通る）。 */
        契約自身を論理削除((jdbc, refs) -> jdbc.update("UPDATE t_contract SET deleted_flag = 1 WHERE id = ?", refs.contractId()));

        private final BiConsumer<JdbcTemplate, HiddenContract> apply;

        Exclusion(BiConsumer<JdbcTemplate, HiddenContract> apply) {
            this.apply = apply;
        }
    }

    /**
     * 自動更新の草案を、通常の一覧・参照の範囲から外す方法。草案は元の契約と同じ顧客・案件を持ち、要員と担当営業は
     * 草案の作成後に人が変えた物とする（元の契約は自動更新の対象のまま残る）。
     */
    enum DraftExclusion {
        草案の担当営業の口座を論理削除((jdbc, draft) -> jdbc.update("UPDATE sys_user SET deleted_flag = 1 WHERE id = ?", draft.salesUserId())),
        草案の要員を論理削除((jdbc, draft) -> jdbc.update("UPDATE t_engineer SET deleted_flag = 1 WHERE id = ?", draft.engineerId())),
        草案のtenantがNULL((jdbc, draft) -> jdbc.update("UPDATE t_contract SET tenant_id = NULL WHERE id = ?", draft.contractId())),
        /** 人が消した草案も数え、毎日作り直さない（直す前から通る）。 */
        草案自身を論理削除((jdbc, draft) -> jdbc.update("UPDATE t_contract SET deleted_flag = 1 WHERE id = ?", draft.contractId()));

        private final BiConsumer<JdbcTemplate, HiddenContract> apply;

        DraftExclusion(BiConsumer<JdbcTemplate, HiddenContract> apply) {
            this.apply = apply;
        }
    }

    record HiddenContract(long contractId, long customerId, long projectId, long engineerId,
                          long salesUserId, long projectCreatorId) {
    }

    private long liveCustomerId;
    private long liveProjectId;
    private long liveEngineerId;

    @BeforeEach
    void setUp() {
        String key = "live-" + System.nanoTime();
        liveCustomerId = insertCustomer(key);
        liveProjectId = insertProject(key, liveCustomerId, null);
        liveEngineerId = insertEngineer(key);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Exclusion.class)
    void 最大の番号を持つ契約が通常の範囲から外れていても次の契約はその次の番号で作れる(Exclusion exclusion) {
        // 普通に見える契約が 0001、範囲から外れる契約が 0002（その月の最大）を持つ
        insertContract(PREFIX + "0001", liveCustomerId, liveProjectId, liveEngineerId, null);
        HiddenContract hidden = insertHiddenContract(PREFIX + "0002");
        exclusion.apply.accept(jdbcTemplate, hidden);

        assertEquals(PREFIX + "0003", contractService.generateContractNo(START),
                "最後の番号は UNIQUE と同じく全ての契約から引く: " + exclusion);

        Contract created = newContract();
        contractService.saveWithBusinessRules(created);

        assertNotNull(created.getId());
        assertEquals(PREFIX + "0003", created.getContractNo());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract WHERE contract_no = ?", Integer.class, PREFIX + "0003"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract WHERE contract_no = ?", Integer.class, PREFIX + "0002"),
                "範囲から外れた契約と同じ番号を振らない");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"C-209301-ABC", "C-209301-0A01", "C-209301-0009x", "C-209301-00010"})
    void 同じ接頭辞に形の違う番号が残っていても末尾が4桁の数字の番号だけを数え手入力では拒む(String manualNo) {
        insertContract(PREFIX + "0001", liveCustomerId, liveProjectId, liveEngineerId, null);
        // 手で入れる経路（ContractApiController#create が contractNo を写す経路と同じ）は、C- で始まる形の違う番号を拒む（review F2）
        Contract manual = newContract();
        manual.setContractNo(manualNo);
        com.ses.common.exception.BusinessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class, () -> contractService.saveWithBusinessRules(manual));
        assertEquals("error.contract.numberFormatInvalid", refused.getMessage());
        // 入口の確かめより前に入った番号（直接の SQL・以前の版で入れた番号）が残っていても、採番は数えない
        insertContract(manualNo, liveCustomerId, liveProjectId, liveEngineerId, null);

        assertEquals(PREFIX + "0002", contractService.generateContractNo(START),
                "形の違う番号を最後の番号に選ばない: " + manualNo);

        Contract created = newContract();
        contractService.saveWithBusinessRules(created);

        assertEquals(PREFIX + "0002", created.getContractNo());
    }

    @org.junit.jupiter.api.Test
    void 全角の数字で手入力した番号は半角に正規化して保存し次の採番はその次の番号にする() {
        // utf8mb4_unicode_ci では全角と半角の番号が UNIQUE で等しい。全角のまま保存すると最後の番号（4 桁の ASCII の数字）に
        // 数えられず、採番がその番号に届くと UNIQUE に当たり続ける（review F2）。入口で正規化して、採番が数える形で保存する。
        Contract manual = newContract();
        manual.setContractNo("C-209301-０００１");
        contractService.saveWithBusinessRules(manual);

        assertEquals(PREFIX + "0001", jdbcTemplate.queryForObject(
                "SELECT contract_no FROM t_contract WHERE id = ?", String.class, manual.getId()));
        assertEquals(PREFIX + "0002", contractService.generateContractNo(START));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(DraftExclusion.class)
    void 自動更新の草案が通常の範囲から外れていても同じ元の契約の草案を2つ目は作らない(DraftExclusion exclusion) {
        long originalId = insertContract("C-209210-0001", liveCustomerId, liveProjectId, liveEngineerId, null,
                null, LocalDate.of(2092, 10, 1), START.minusDays(1), "稼動中");
        String key = "draft-" + System.nanoTime();
        long draftSalesUserId = insertSalesUser(key);
        long draftEngineerId = insertEngineer(key);
        long draftId = insertContract(PREFIX + "0001", liveCustomerId, liveProjectId, draftEngineerId, draftSalesUserId,
                originalId, START, null, "準備中");
        exclusion.apply.accept(jdbcTemplate, new HiddenContract(draftId, liveCustomerId, liveProjectId,
                draftEngineerId, draftSalesUserId, 0L));

        assertEquals(1, contractMapper.countRenewedDraftsIncludingDeleted(originalId),
                "同じ元の契約を指す草案は範囲を問わず数える: " + exclusion);

        // REQUIRES_NEW の proxy を通すと試験の tx の fixture が見えないため、本体を同じ tx で呼ぶ
        ContractRenewalService target = AopTestUtils.getUltimateTargetObject(contractRenewalService);
        Contract original = contractMapper.selectById(originalId);
        assertFalse(target.processSingleRenewal(original), "草案があるので作らない: " + exclusion);
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract WHERE renewed_from_contract_id = ?", Integer.class, originalId));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Exclusion.class)
    void 提案から作った契約が通常の範囲から外れていても同じ提案から2つ目の契約を作らない(Exclusion exclusion) {
        long proposalId = insertProposal(liveEngineerId, liveProjectId);
        HiddenContract hidden = insertHiddenContract(PREFIX + "0002");
        jdbcTemplate.update("UPDATE t_contract SET proposal_id = ? WHERE id = ?", proposalId, hidden.contractId());
        exclusion.apply.accept(jdbcTemplate, hidden);
        com.ses.entity.Proposal proposal = new com.ses.entity.Proposal();
        proposal.setId(proposalId);
        proposal.setEngineerId(liveEngineerId);
        proposal.setProjectId(liveProjectId);
        proposal.setProposedUnitPrice(new BigDecimal("600000"));

        if (exclusion == Exclusion.契約自身を論理削除) {
            // uk_contract_active_proposal は論理削除していない行だけなので、人が消した契約の提案からは作り直せる（以前の通り）
            Contract created = contractService.createDraftFromProposal(proposal);
            assertNotNull(created.getId());
            assertEquals(1, liveContractsUsing("proposal_id", proposalId));
            return;
        }
        com.ses.common.exception.BusinessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class, () -> contractService.createDraftFromProposal(proposal));
        assertEquals("error.contract.proposalAlreadyContracted", refused.getMessage(), exclusion.name());
        assertEquals(409, refused.getCode());
        assertEquals(1, contractsUsing("proposal_id", proposalId), "2つ目を作らない: " + exclusion);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Exclusion.class)
    void 見積から作った契約が通常の範囲から外れていても同じ見積から2つ目の契約を作らない(Exclusion exclusion) {
        // t_contract.quotation_id に外部キーは無いので、見積の行は作らず、他の試験と重ならない ID を使う
        long quotationId = 2_093_010_001L;
        HiddenContract hidden = insertHiddenContract(PREFIX + "0002");
        jdbcTemplate.update("UPDATE t_contract SET quotation_id = ? WHERE id = ?", quotationId, hidden.contractId());
        exclusion.apply.accept(jdbcTemplate, hidden);
        com.ses.entity.Quotation quotation = new com.ses.entity.Quotation();
        quotation.setId(quotationId);
        quotation.setQuotationNo("Q-209301-0001");
        quotation.setEngineerId(liveEngineerId);
        quotation.setProjectId(liveProjectId);
        quotation.setCustomerId(liveCustomerId);
        quotation.setUnitPrice(new BigDecimal("600000"));

        if (exclusion == Exclusion.契約自身を論理削除) {
            Contract created = contractService.createDraftFromQuotation(quotation);
            assertNotNull(created.getId());
            assertEquals(1, liveContractsUsing("quotation_id", quotationId));
            return;
        }
        com.ses.common.exception.BusinessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class, () -> contractService.createDraftFromQuotation(quotation));
        assertEquals("error.contract.quotationAlreadyContracted", refused.getMessage(), exclusion.name());
        assertEquals(1, contractsUsing("quotation_id", quotationId), "2つ目を作らない: " + exclusion);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Exclusion.class)
    void 注文明細から作った契約が論理削除を含め通常の範囲から外れていれば採番の失敗でなく注文明細のエラーにする(Exclusion exclusion) {
        String orderNo = "O-209301-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO t_sales_order (tenant_id, order_no, customer_id, order_date, status, deleted_flag) "
                + "VALUES (?, ?, ?, ?, '受領確認', 0)", TENANT, orderNo, liveCustomerId, START);
        long orderId = jdbcTemplate.queryForObject("SELECT id FROM t_sales_order WHERE order_no = ?", Long.class, orderNo);
        jdbcTemplate.update("INSERT INTO t_sales_order_line (order_id, line_no, project_id, engineer_id, quantity, unit_price, "
                + "deleted_flag) VALUES (?, 1, ?, ?, 1, 600000, 0)", orderId, liveProjectId, liveEngineerId);
        long lineId = jdbcTemplate.queryForObject("SELECT id FROM t_sales_order_line WHERE order_id = ?", Long.class, orderId);
        HiddenContract hidden = insertHiddenContract(PREFIX + "0002");
        jdbcTemplate.update("UPDATE t_contract SET order_line_id = ? WHERE id = ?", lineId, hidden.contractId());
        exclusion.apply.accept(jdbcTemplate, hidden);
        com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
        line.setId(lineId);
        line.setLineNo(1);
        line.setEngineerId(liveEngineerId);
        line.setProjectId(liveProjectId);
        line.setUnitPrice(new BigDecimal("600000"));
        com.ses.entity.SalesOrder order = new com.ses.entity.SalesOrder();
        order.setId(orderId);
        order.setOrderNo(orderNo);
        order.setCustomerId(liveCustomerId);

        // uk_contract_order_line は論理削除した行も含むので、契約自身を論理削除しても同じ注文明細の契約は作れない
        com.ses.common.exception.BusinessException refused = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class, () -> contractService.createDraftFromSalesOrderLine(line, order));
        assertEquals("error.contract.orderLineAlreadyContracted", refused.getMessage(), exclusion.name());
        assertEquals(409, refused.getCode());
        assertEquals(1, contractsUsing("order_line_id", lineId));
    }

    private int contractsUsing(String column, long sourceId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_contract WHERE " + column + " = ?", Integer.class, sourceId);
    }

    private int liveContractsUsing(String column, long sourceId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_contract WHERE " + column + " = ? AND deleted_flag = 0",
                Integer.class, sourceId);
    }

    private long insertProposal(long engineerId, long projectId) {
        jdbcTemplate.update("INSERT INTO t_proposal (engineer_id, project_id, status, deleted_flag) VALUES (?, ?, '成約', 0)",
                engineerId, projectId);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM t_proposal WHERE engineer_id = ? AND project_id = ?",
                Long.class, engineerId, projectId);
    }

    private HiddenContract insertHiddenContract(String contractNo) {
        String key = "hid-" + System.nanoTime();
        long salesUserId = insertSalesUser(key + "-s");
        long creatorId = insertSalesUser(key + "-c");
        long customerId = insertCustomer(key);
        long projectId = insertProject(key, customerId, creatorId);
        long engineerId = insertEngineer(key);
        long contractId = insertContract(contractNo, customerId, projectId, engineerId, salesUserId);
        return new HiddenContract(contractId, customerId, projectId, engineerId, salesUserId, creatorId);
    }

    private Contract newContract() {
        Contract contract = new Contract();
        contract.setEngineerId(liveEngineerId);
        contract.setProjectId(liveProjectId);
        contract.setCustomerId(liveCustomerId);
        contract.setStartDate(START);
        contract.setEndDate(START.plusMonths(3));
        contract.setSellingPrice(new BigDecimal("600000"));
        contract.setCostPrice(new BigDecimal("400000"));
        contract.setContractType("準委任");
        return contract;
    }

    private long insertContract(String contractNo, long customerId, long projectId, long engineerId, Long salesUserId) {
        return insertContract(contractNo, customerId, projectId, engineerId, salesUserId, null, START, null, "準備中");
    }

    private long insertContract(String contractNo, long customerId, long projectId, long engineerId, Long salesUserId,
                                Long renewedFromId, LocalDate startDate, LocalDate endDate, String status) {
        jdbcTemplate.update("INSERT INTO t_contract (tenant_id, contract_no, engineer_id, project_id, customer_id, "
                        + "start_date, end_date, selling_price, cost_price, status, sales_user_id, "
                        + "renewed_from_contract_id, auto_renew, deleted_flag) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, 600000, 400000, ?, ?, ?, 1, 0)",
                TENANT, contractNo, engineerId, projectId, customerId, startDate, endDate, status, salesUserId,
                renewedFromId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_contract WHERE contract_no = ?", Long.class, contractNo);
    }

    private long insertSalesUser(String key) {
        String username = "cn-" + key;
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'x', ?, '営業', 1, ?, 0)", username, username, TENANT);
        return jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private long insertCustomer(String key) {
        String name = "CN顧客-" + key;
        jdbcTemplate.update("INSERT INTO m_customer (company_name, tenant_id, deleted_flag) VALUES (?, ?, 0)", name, TENANT);
        return jdbcTemplate.queryForObject("SELECT id FROM m_customer WHERE company_name = ?", Long.class, name);
    }

    private long insertProject(String key, long customerId, Long createdBy) {
        String name = "CN案件-" + key;
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status, created_by, deleted_flag) "
                + "VALUES (?, ?, '募集中', ?, 0)", name, customerId, createdBy);
        return jdbcTemplate.queryForObject("SELECT id FROM t_project WHERE project_name = ?", Long.class, name);
    }

    private long insertEngineer(String key) {
        String name = "CN要員-" + key;
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status, tenant_id, deleted_flag) "
                + "VALUES (?, '正社員', 'Bench', ?, 0)", name, TENANT);
        return jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
    }
}
