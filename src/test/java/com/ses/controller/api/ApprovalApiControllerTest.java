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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
                Map.of(), true, true, true, false, false, "契約の単価改定", "CT-1 / 山田 太郎", "申請 太郎", List.of("承認 花子"), true);
        when(viewService.detail(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(view);
        ApprovalApiController controller = new ApprovalApiController(mock(ApprovalEngineService.class), viewService);

        ResponseEntity<byte[]> response = controller.export(1L, mock(Authentication.class));
        String csv = new String(response.getBody(), StandardCharsets.UTF_8);

        assertThat(csv).contains("cost", "項目コード", "はい").doesNotContain("100000", ",true", "field,label");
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
    void 汎用作成は業務種別の偽造差分と業務検査迂回を受け付けない() {
        // self review（高）: 汎用APIがクライアントのpayload／diff／金額をそのまま保存し、
        // 専用endpointの原価権限・組織scopeとadapterのsnapshot・業務検査を迂回できた。
        ApprovalEngineService engine = mock(ApprovalEngineService.class);
        com.ses.service.approval.ApprovalTargetAdapter contract =
                mock(com.ses.service.approval.ApprovalTargetAdapter.class);
        when(contract.supportedRequestTypes()).thenReturn(java.util.Set.of(
                "contract.activate", "contract.revisePrice", "contract.status"));
        com.ses.service.approval.ApprovalTargetAdapter bp =
                mock(com.ses.service.approval.ApprovalTargetAdapter.class);
        when(bp.supportedRequestTypes()).thenReturn(java.util.Set.of("bp_payment.confirm"));
        ApprovalApiController controller = new ApprovalApiController(engine,
                mock(ApprovalViewService.class), List.of(contract, bp));

        // 偽造した差分・金額での単価改定（原価を見られない利用者でも送れた）
        assertDedicatedOnly(controller, new com.ses.dto.approval.ApprovalRequestCreateRequest(
                "contract.revisePrice", "CONTRACT", 304L, 1L, 1L, BigDecimal.ONE,
                Map.of("operation", "revisePrice", "applyFromMonth", "2027-01",
                        "sellingPrice", 850000, "costPrice", 100000),
                Map.of("sellingPrice", Map.of("label", "売上単価", "before", 850000, "after", 850000)),
                "forged"));
        // 未来のBP支払日（#623の申請時検査の迂回）
        assertDedicatedOnly(controller, new com.ses.dto.approval.ApprovalRequestCreateRequest(
                "bp_payment.confirm", "BP_PAYMENT", 5L, 1L, 1L, null,
                Map.of("status", "支払済", "paidDate", "2999-01-01"), Map.of(), "future-bp"));
        // 無効な解約（#631の申請時検査の迂回）。前後の空白でも通さない。
        assertDedicatedOnly(controller, new com.ses.dto.approval.ApprovalRequestCreateRequest(
                " contract.status ", "CONTRACT", 304L, 1L, 1L, null,
                Map.of("operation", "status", "status", "解約", "cancelDate", "2020-01-01"),
                Map.of(), "invalid-cancel"));
        org.mockito.Mockito.verify(engine, org.mockito.Mockito.never())
                .request(org.mockito.ArgumentMatchers.any());

        // adapterの無い汎用種別は従来どおりengineへ渡る。
        com.ses.entity.ApprovalRequest created = new com.ses.entity.ApprovalRequest();
        when(engine.request(org.mockito.ArgumentMatchers.any())).thenReturn(created);
        assertThat(controller.create(new com.ses.dto.approval.ApprovalRequestCreateRequest(
                "general.request", "GENERAL", 1L, 1L, null, null, Map.of(), Map.of(), "general"))
                .getData()).isSameAs(created);
    }

    private void assertDedicatedOnly(ApprovalApiController controller,
                                     com.ses.dto.approval.ApprovalRequestCreateRequest body) {
        assertThatThrownBy(() -> controller.create(body))
                .isInstanceOfSatisfying(com.ses.common.exception.BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(403);
                    assertThat(e.getMessageKey()).isEqualTo("error.approval.dedicatedEndpointRequired");
                });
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
