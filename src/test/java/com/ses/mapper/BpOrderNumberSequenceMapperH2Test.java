package com.ses.mapper;

import com.ses.BaseIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #858 項目6: BP注文書番号の発行法人×年連番を実SQL（H2）で確認する。
 * 既存番号の取得は論理削除済みも含み、法人未設定（NULL）は0として引けること、
 * ensureRow は連番を既存最大より小さい値へ戻さないこと。
 */
class BpOrderNumberSequenceMapperH2Test extends BaseIntegrationTest {

    @Autowired private BpOrderNumberSequenceMapper sequenceMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void 連番は法人と年ごとに独立して進む() {
        sequenceMapper.ensureRow("default", 9101L, 2027, 0L);
        sequenceMapper.increment("default", 9101L, 2027);
        assertEquals(1L, sequenceMapper.selectLastNumber("default", 9101L, 2027));
        sequenceMapper.increment("default", 9101L, 2027);
        assertEquals(2L, sequenceMapper.selectLastNumber("default", 9101L, 2027));

        sequenceMapper.ensureRow("default", 9102L, 2027, 0L);
        sequenceMapper.increment("default", 9102L, 2027);
        assertEquals(1L, sequenceMapper.selectLastNumber("default", 9102L, 2027));

        sequenceMapper.ensureRow("default", 9101L, 2028, 0L);
        sequenceMapper.increment("default", 9101L, 2028);
        assertEquals(1L, sequenceMapper.selectLastNumber("default", 9101L, 2028));
    }

    @Test
    void ensureRowは既存最大へ追随し小さい値へ戻さない() {
        sequenceMapper.ensureRow("default", 9103L, 2026, 3L);
        sequenceMapper.increment("default", 9103L, 2026);
        assertEquals(4L, sequenceMapper.selectLastNumber("default", 9103L, 2026));

        // 既存最大が小さい値でensureし直しても連番は戻らない。
        sequenceMapper.ensureRow("default", 9103L, 2026, 1L);
        sequenceMapper.increment("default", 9103L, 2026);
        assertEquals(5L, sequenceMapper.selectLastNumber("default", 9103L, 2026));
    }

    @Test
    void 既存注文書番号は論理削除済みも含み法人未設定は0で引ける() {
        insertOrder(9104L, "PO-2026-0003", 0);
        insertOrder(9104L, "PO-2026-0007", 1);
        insertOrder(9105L, "PO-2026-0009", 0);
        insertOrder(null, "PO-2026-0002", 0);

        List<String> existing = sequenceMapper.selectExistingOrderNos("default", 9104L, "PO-2026-");
        assertTrue(existing.containsAll(List.of("PO-2026-0003", "PO-2026-0007")), existing.toString());
        assertEquals(List.of("PO-2026-0002"),
                sequenceMapper.selectExistingOrderNos("default", 0L, "PO-2026-"));
    }

    private void insertOrder(Long legalEntityId, String orderNo, int deletedFlag) {
        jdbcTemplate.update("INSERT INTO t_bp_order "
                        + "(tenant_id, legal_entity_id, contract_id, bp_company_id, order_no, version_no, "
                        + "order_date, status, content_snapshot_json, delivery_method, deleted_flag, version) "
                        + "VALUES ('default', ?, ?, 20, ?, 1, DATE '2026-04-20', 'ISSUED', '{}', 'PORTAL', ?, 0)",
                legalEntityId, System.nanoTime(), orderNo, deletedFlag);
    }
}
