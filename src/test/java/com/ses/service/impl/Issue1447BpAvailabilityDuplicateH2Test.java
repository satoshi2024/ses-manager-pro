package com.ses.service.impl;

import com.ses.entity.BpAvailabilityIngestion;
import com.ses.mapper.BpAvailabilityIngestionMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * #1447: 同一メール重複検知の照会範囲。tenant・法人が一致する却下以外の
 * 既存ジョブだけを返し、他tenant・他法人のジョブIDを漏らさないこと。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class Issue1447BpAvailabilityDuplicateH2Test {

    private static final String HASH = "a".repeat(64);

    @Autowired
    private BpAvailabilityIngestionMapper mapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void 重複照会はtenantと法人と状態で絞る() {
        long userA = insertUser("issue1447-a", "default");
        long userB = insertUser("issue1447-b", "other-tenant");
        long rejected = insertJob(userA, 1L, "却下");
        long active = insertJob(userA, 1L, "要確認");
        insertJob(userA, 1L, "要確認");
        insertJob(userA, 2L, "要確認");
        insertJob(userB, 1L, "要確認");

        BpAvailabilityIngestion found = mapper.selectDuplicateForTenant("default", 1L, HASH);
        assertEquals(active, found.getId(), "却下を除く最古の既存ジョブを返す");
        assertNull(mapper.selectDuplicateForTenant("default", 3L, HASH), "他法人は返さない");
        assertNull(mapper.selectDuplicateForTenant("unknown-tenant", 1L, HASH), "他tenantは返さない");

        jdbcTemplate.update("UPDATE t_bp_availability_ingestion SET status = '却下' WHERE id <> ?",
                rejected);
        assertNull(mapper.selectDuplicateForTenant("default", 1L, HASH),
                "却下済みだけなら再取込を許す");
    }

    private long insertUser(String username, String tenantId) {
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, role, status, "
                        + "tenant_id, deleted_flag) VALUES (?, 'pass', 'テスト', '営業', 1, ?, 0)",
                username, tenantId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private long insertJob(long createdBy, long legalEntityId, String status) {
        jdbcTemplate.update("INSERT INTO t_bp_availability_ingestion "
                        + "(legal_entity_id, file_ext, status, extracted_text, content_hash, "
                        + "deleted_flag, created_by) VALUES (?, 'PASTE', ?, '本文', ?, 0, ?)",
                legalEntityId, status, HASH, createdBy);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_bp_availability_ingestion", Long.class);
    }
}
