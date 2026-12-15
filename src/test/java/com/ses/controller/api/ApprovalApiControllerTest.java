package com.ses.controller.api;

import com.ses.dto.approval.ApprovalDiffItem;
import com.ses.dto.approval.ApprovalRequestView;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalViewService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A1: exportは詳細表示と同じmask済みDTOのみをCSVへ出力する。 */
class ApprovalApiControllerTest {
    @Test
    void export_doesNotContainMaskedSensitiveValue() {
        ApprovalViewService viewService = mock(ApprovalViewService.class);
        ApprovalRequestView view = new ApprovalRequestView(1L, "AR-1", "CONTRACT", "CONTRACT", 2L, 1L,
                10L, 1L, BigDecimal.TEN, "in_review", 1, null, null, "/contract/list?id=2",
                List.of(new ApprovalDiffItem("cost", "原価", null, null, true, true)), List.of(),
                Map.of(), true, true, true, false, false, "契約の単価改定", "CT-1 / 山田 太郎");
        when(viewService.detail(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(view);
        ApprovalApiController controller = new ApprovalApiController(mock(ApprovalEngineService.class), viewService);

        ResponseEntity<byte[]> response = controller.export(1L, mock(Authentication.class));
        String csv = new String(response.getBody(), StandardCharsets.UTF_8);

        assertThat(csv).contains("cost", "true").doesNotContain("100000");
        // UTF-8 BOM + 真のCRLF（Excelが1行に潰さない）
        byte[] body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body[0] & 0xFF).isEqualTo(0xEF);
        assertThat(body[1] & 0xFF).isEqualTo(0xBB);
        assertThat(body[2] & 0xFF).isEqualTo(0xBF);
        assertThat(csv).contains("\r\n");
        assertThat(csv).doesNotContain("\\r\\n");
        assertThat(csv.chars().filter(ch -> ch == '\n').count()).isGreaterThan(1);
    }

    @Test
    void approve_競合で適用されなかった状態をそのまま返す() {
        // #628: 200でも conflict と分かる応答にし、画面が成功表示にしない。
        ApprovalEngineService engine = mock(ApprovalEngineService.class);
        when(engine.approve(org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn("conflict");
        when(engine.approve(org.mockito.ArgumentMatchers.eq(8L), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn("approved");
        ApprovalApiController controller = new ApprovalApiController(engine, mock(ApprovalViewService.class));

        assertThat(controller.approve(7L, new com.ses.dto.approval.ApprovalActionRequest("承認"))
                .getData().status()).isEqualTo("conflict");
        assertThat(controller.approve(8L, null).getData().status()).isEqualTo("approved");
    }

    @Test
    void withdraw_コメントをengineへ渡す() {
        // #326: 取下げ理由が捨てられず履歴保存用に渡ること。
        ApprovalEngineService engine = mock(ApprovalEngineService.class);
        ApprovalApiController controller = new ApprovalApiController(engine, mock(ApprovalViewService.class));
        controller.withdraw(7L, new com.ses.dto.approval.ApprovalActionRequest("取下げ理由"));
        org.mockito.Mockito.verify(engine).withdraw(
                org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("取下げ理由"));
        // bodyなし（旧クライアント）でも落ちない。
        controller.withdraw(8L, null);
        org.mockito.Mockito.verify(engine).withdraw(
                org.mockito.ArgumentMatchers.eq(8L), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.isNull());
    }
}
