package com.ses.service.impl;

import com.ses.entity.BpAvailability;
import com.ses.entity.BpAvailabilityIngestion;
import com.ses.mapper.BpAvailabilityIngestionMapper;
import com.ses.mapper.BpAvailabilityMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * #1690 / #1694: 外部要員在庫とBP空き要員取込の同時実行CASを実SQL（H2）で確かめる。
 *
 * <ul>
 *   <li>#1690: 古い version の編集は0件で先の編集・要員化を消さない。
 *       要員化は1件だけ成功し、編集SQLは promoted_engineer_id を書かない。</li>
 *   <li>#1694: 古い version の一時保存は0件で先の人のJSONが残る。
 *       確定後のレビュー保存は0件。解析中に却下した取込は失敗更新で戻らない。</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class Issue1690_1694ConcurrencyCasH2Test {

    @Autowired
    private BpAvailabilityMapper availabilityMapper;

    @Autowired
    private BpAvailabilityIngestionMapper ingestionMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    // ---------- #1690 ----------

    @Test
    void 古いversionの編集は0件で先の編集が残る() {
        long id = insertAvailability("提案可能", null);
        BpAvailability first = availabilityMapper.selectByIdForTenant(id, "default");
        assertEquals(0, first.getVersion());

        // A が単価を直して保存する（version 0 → 1）
        first.setUnitPrice(700_000L);
        first.setRemarks("Aの備考");
        assertEquals(1, availabilityMapper.updateByIdForTenant(id, "default", first, 0));

        // B は開いたままの古い画面（version 0）で保存する → 0件、Aの値が残る
        BpAvailability stale = availabilityMapper.selectByIdForTenant(id, "default");
        stale.setUnitPrice(600_000L);
        stale.setRemarks("Bの備考");
        assertEquals(0, availabilityMapper.updateByIdForTenant(id, "default", stale, 0));

        BpAvailability after = availabilityMapper.selectByIdForTenant(id, "default");
        assertEquals(700_000L, after.getUnitPrice());
        assertEquals("Aの備考", after.getRemarks());
        assertEquals(1, after.getVersion());
    }

    @Test
    void 要員化は1件だけ成功し編集でつながりが消えない() {
        long id = insertAvailability("提案可能", null);

        // A の要員化が成功する
        assertEquals(1, availabilityMapper.promoteForTenant(id, "default", 501L, "要員化済み備考"));
        // B の要員化は promoted_engineer_id IS NULL 条件で0件になる
        assertEquals(0, availabilityMapper.promoteForTenant(id, "default", 502L, "二重"));

        BpAvailability promoted = availabilityMapper.selectByIdForTenant(id, "default");
        assertEquals(501L, promoted.getPromotedEngineerId());
        assertEquals("要員化済", promoted.getStatus());
        assertEquals(1, promoted.getVersion());

        // 要員化前の古い画面（version 0）からの編集は0件で、つながりと状態が残る
        BpAvailability staleEdit = availabilityMapper.selectByIdForTenant(id, "default");
        staleEdit.setStatus("提案可能");
        staleEdit.setPromotedEngineerId(null);
        staleEdit.setRemarks("古い画面の備考");
        assertEquals(0, availabilityMapper.updateByIdForTenant(id, "default", staleEdit, 0));

        // 最新の画面（version 1）からの編集でも promoted_engineer_id は書かれない
        BpAvailability freshEdit = availabilityMapper.selectByIdForTenant(id, "default");
        freshEdit.setPromotedEngineerId(null);
        freshEdit.setRemarks("要員化後の備考修正");
        assertEquals(1, availabilityMapper.updateByIdForTenant(id, "default", freshEdit, 1));

        BpAvailability after = availabilityMapper.selectByIdForTenant(id, "default");
        assertEquals(501L, after.getPromotedEngineerId(), "編集で要員へのつながりが消えない");
        assertEquals("要員化済", after.getStatus());
        assertEquals("要員化後の備考修正", after.getRemarks());
        assertEquals(2, after.getVersion());
    }

    // ---------- #1694 ----------

    @Test
    void 古いversionの一時保存は0件で先の人のJSONが残る() {
        long userId = insertUser("issue1694-a", "default");
        long jobId = insertIngestionJob(userId, "要確認");

        // A が一時保存する（version 0 → 1）
        assertEquals(1, ingestionMapper.updateReviewForTenant(
                jobId, "default", "{\"initialName\":\"A\"}", "Aのメモ", 0));
        // B は開いたままの古い画面（version 0）で一時保存する → 0件
        assertEquals(0, ingestionMapper.updateReviewForTenant(
                jobId, "default", "{\"initialName\":\"B\"}", "Bのメモ", 0));

        BpAvailabilityIngestion after = ingestionMapper.selectByIdForTenant(jobId, "default");
        assertEquals("{\"initialName\":\"A\"}", after.getParsedJson());
        assertEquals("Aのメモ", after.getReviewNote());
        assertEquals(1, after.getVersion());
    }

    @Test
    void 確定後のレビュー保存と古いversionの確定は0件になる() {
        long userId = insertUser("issue1694-b", "default");
        long jobId = insertIngestionJob(userId, "要確認");
        assertEquals(1, ingestionMapper.updateReviewForTenant(
                jobId, "default", "{\"initialName\":\"A\"}", null, 0));

        // 古い version（0）での確定は0件
        assertEquals(0, ingestionMapper.confirmForTenant(jobId, "default", 601L, null, 0));
        // 最新 version（1）での確定は成功する（version 1 → 2）
        assertEquals(1, ingestionMapper.confirmForTenant(jobId, "default", 601L, null, 1));

        // 確定の後に届いたレビュー保存は、最新 version を知っていても0件
        assertEquals(0, ingestionMapper.updateReviewForTenant(
                jobId, "default", "{\"initialName\":\"遅れた保存\"}", null, 2));

        BpAvailabilityIngestion after = ingestionMapper.selectByIdForTenant(jobId, "default");
        assertEquals("確定済", after.getStatus());
        assertEquals(601L, after.getConvertedAvailabilityId());
        assertEquals("{\"initialName\":\"A\"}", after.getParsedJson());
    }

    @Test
    void 解析中に却下した取込は解析失敗で失敗に戻らない() {
        long userId = insertUser("issue1694-c", "default");
        long rejectedId = insertIngestionJob(userId, "抽出中");
        assertEquals(1, ingestionMapper.rejectForTenant(rejectedId, "default", "不要"));
        // 遅れて届いた解析失敗は「抽出中」でないため0件
        assertEquals(0, ingestionMapper.updateFailedForTenant(
                rejectedId, "default", "error.ingestion.internalError"));
        assertEquals("却下", ingestionMapper.selectByIdForTenant(rejectedId, "default").getStatus());

        // 抽出中のままなら従来どおり失敗になる
        long parsingId = insertIngestionJob(userId, "抽出中");
        assertEquals(1, ingestionMapper.updateFailedForTenant(
                parsingId, "default", "error.ingestion.internalError"));
        BpAvailabilityIngestion failed = ingestionMapper.selectByIdForTenant(parsingId, "default");
        assertEquals("失敗", failed.getStatus());
        assertEquals(1, failed.getVersion());

        // 要確認の行も失敗更新では戻らない
        long reviewId = insertIngestionJob(userId, "要確認");
        assertEquals(0, ingestionMapper.updateFailedForTenant(
                reviewId, "default", "error.ingestion.internalError"));
        assertEquals("要確認", ingestionMapper.selectByIdForTenant(reviewId, "default").getStatus());
        assertNull(ingestionMapper.selectByIdForTenant(reviewId, "default").getErrorMessage());
    }

    private long insertAvailability(String status, Long promotedEngineerId) {
        jdbcTemplate.update("INSERT INTO t_bp_availability "
                        + "(legal_entity_id, tenant_id, initial_name, bp_company_id, status, "
                        + "promoted_engineer_id, remarks, deleted_flag, version) "
                        + "VALUES (1, 'default', 'T.T', 5, ?, ?, '元の備考', 0, 0)",
                status, promotedEngineerId);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_bp_availability", Long.class);
    }

    private long insertUser(String username, String tenantId) {
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, role, status, "
                        + "tenant_id, deleted_flag) VALUES (?, 'pass', 'テスト', '営業', 1, ?, 0)",
                username, tenantId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private long insertIngestionJob(long createdBy, String status) {
        jdbcTemplate.update("INSERT INTO t_bp_availability_ingestion "
                        + "(legal_entity_id, file_ext, status, extracted_text, deleted_flag, "
                        + "created_by, version) VALUES (1, 'PASTE', ?, '本文', 0, ?, 0)",
                status, createdBy);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_bp_availability_ingestion", Long.class);
    }
}
