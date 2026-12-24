package com.ses.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.SalesOrder;
import com.ses.mapper.SalesOrderMapper;
import com.ses.service.SalesOrderService;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.impl.SalesOrderApprovalAdapter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T055対象限定テスト: 注文取消・条件差分の承認adapter（L1〜L2）。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SalesOrderApprovalAdapterTest {

    @Mock private SalesOrderMapper mapper;
    @Mock private SalesOrderService service;
    @Mock private ApprovalOrganizationResolver organizationResolver;

    private SalesOrderApprovalAdapter adapter;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        adapter = new SalesOrderApprovalAdapter(mapper, service, objectMapper, organizationResolver);
    }

    private SalesOrder order(Long id) {
        SalesOrder o = new SalesOrder();
        o.setId(id);
        o.setOrderNo("O-202608-0001");
        o.setCustomerPoNo("PO-100");
        o.setStatus("契約化");
        o.setTotalAmountSnapshot(new BigDecimal("1100000"));
        o.setVersion(3);
        return o;
    }

    @Test
    @DisplayName("order.cancel: snapshotは注文状態と金額を載せ、承認適用で applyCancellation を呼ぶ")
    void cancelSnapshotAndApply() {
        when(mapper.selectByIdForUpdate(1L)).thenReturn(order(1L));
        ApprovalSnapshot snapshot = adapter.snapshot(1L, Map.of("reason", "顧客都合"));
        assertThat(snapshot.amountSnapshot()).isEqualByComparingTo("1100000");
        assertThat(snapshot.targetVersion()).isEqualTo(3L);
        assertThat(snapshot.payload().get("operation")).isEqualTo("cancel");
        assertThat(snapshot.diff().get("operation")).isNotNull();

        ApprovalRequest request = new ApprovalRequest();
        request.setTargetId(1L);
        request.setPayloadJson("{\"operation\":\"cancel\"}");
        adapter.applyApproved(request);
        verify(service).applyCancellation(1L);
    }

    @Test
    @DisplayName("R09-P1-02: scope外の注文は承認申請を作れない（assertAllowedOrderが拒否）")
    void cancelRejectsScopeOutsideOrder() {
        when(mapper.selectByIdForUpdate(3L)).thenReturn(order(3L));
        org.mockito.Mockito.doThrow(new BusinessException(404, "error.scope.notFound"))
                .when(service).assertAllowedOrder(3L);
        assertThatThrownBy(() -> adapter.snapshot(3L, java.util.Map.of("operation", "cancel")))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("R09-P1-02: 取消対象外状態（下書き）の注文は承認申請を作れない")
    void cancelRejectsDraftOrder() {
        SalesOrder draft = order(4L);
        draft.setStatus("下書き");
        when(mapper.selectByIdForUpdate(4L)).thenReturn(draft);
        assertThatThrownBy(() -> adapter.snapshot(4L, java.util.Map.of("operation", "cancel")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.statusTransitionInvalid");
    }

    @Test
    @DisplayName("#1245: 下書き注文の条件差分申請は受領確認を案内する409で拒否される")
    void conditionDiffRejectsDraftOrderWithGuidance() {
        SalesOrder draft = order(6L);
        draft.setStatus("下書き");
        when(mapper.selectByIdForUpdate(6L)).thenReturn(draft);
        assertThatThrownBy(() -> adapter.snapshot(6L, java.util.Map.of("operation", "conditionDiff")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.conditionDiffApprovalNotReady");
    }

    @Test
    @DisplayName("R09-P1-02: 差分が無い注文は条件差分の承認申請を作れない")
    void conditionDiffRejectsNoDiff() {
        SalesOrder noDiff = order(5L);
        when(mapper.selectByIdForUpdate(5L)).thenReturn(noDiff);
        when(service.computeDiffs(noDiff)).thenReturn(java.util.List.of());
        assertThatThrownBy(() -> adapter.snapshot(5L, java.util.Map.of("operation", "conditionDiff")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.conditionDiffApprovalRequired");
    }

    @Test
    @DisplayName("order.conditionDiff: 承認適用は注文を変更せず監査証跡として終わる")
    void conditionDiffApplyDoesNotMutateOrder() {
        when(mapper.selectByIdForUpdate(2L)).thenReturn(order(2L));
        // 差分が存在することを前提に、条件差分の申請を許可する
        com.ses.dto.order.SalesOrderDetailDto.DiffItem diff = new com.ses.dto.order.SalesOrderDetailDto.DiffItem();
        diff.setField("unitPrice");
        when(service.computeDiffs(order(2L))).thenReturn(java.util.List.of(diff));
        ApprovalSnapshot snapshot = adapter.snapshot(2L, Map.of("operation", "conditionDiff", "reason", "単価改定"));
        assertThat(snapshot.payload().get("operation")).isEqualTo("conditionDiff");

        ApprovalRequest request = new ApprovalRequest();
        request.setTargetId(2L);
        request.setPayloadJson("{\"operation\":\"conditionDiff\"}");
        adapter.applyApproved(request);
        // 注文状態は変更しない（createContractDrafts が承認済みを確認する）
        verify(service, org.mockito.Mockito.never()).applyCancellation(org.mockito.ArgumentMatchers.anyLong());
    }
}
