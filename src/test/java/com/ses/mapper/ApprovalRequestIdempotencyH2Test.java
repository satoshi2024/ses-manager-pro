package com.ses.mapper;

import com.ses.BaseIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * #627: 競合した申請に冪等キーが残っていると、同内容の新規申請が
 * uk_approval_request_tenant_idempotency に当たって500になっていた。
 * 終了状態の行のキーだけを外せば、同じキーで申請し直せることを実SQLで確認する。
 */
class ApprovalRequestIdempotencyH2Test extends BaseIntegrationTest {

    @Autowired private ApprovalRequestMapper approvalRequestMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void 競合行の冪等キーを外すと同じキーで申請し直せる() {
        String key = "approval-627-" + System.nanoTime();
        insertRequest(key, "conflict", 0);

        // 進行中としては見えないのにキーが残っている状態。
        assertNull(approvalRequestMapper.selectByIdempotencyKey(key, "default"));
        assertEquals(1, approvalRequestMapper.clearTerminalIdempotencyKey(key, "default"));

        // 一意制約に当たらず新規申請を作れる。
        insertRequest(key, "in_review", 0);
        assertEquals("in_review",
                approvalRequestMapper.selectByIdempotencyKey(key, "default").getStatus());
    }

    @Test
    void 進行中と差戻しの冪等キーには触らない() {
        String returnedKey = "approval-627-returned-" + System.nanoTime();
        String inReviewKey = "approval-627-in-review-" + System.nanoTime();
        insertRequest(returnedKey, "returned", 0);
        insertRequest(inReviewKey, "in_review", 0);

        assertEquals(0, approvalRequestMapper.clearTerminalIdempotencyKey(returnedKey, "default"));
        assertEquals(0, approvalRequestMapper.clearTerminalIdempotencyKey(inReviewKey, "default"));
        assertEquals("returned",
                approvalRequestMapper.selectByIdempotencyKey(returnedKey, "default").getStatus());
    }

    private void insertRequest(String idempotencyKey, String status, int deletedFlag) {
        jdbcTemplate.update("INSERT INTO t_approval_request "
                        + "(tenant_id, request_type, target_type, target_id, applicant_id, payload_json, "
                        + "route_snapshot_json, status, current_step, idempotency_key, deleted_flag) "
                        + "VALUES ('default', 'invoice.void', 'INVOICE', 482, 10, '{}', '{}', ?, 1, ?, ?)",
                status, idempotencyKey, deletedFlag);
    }
}
