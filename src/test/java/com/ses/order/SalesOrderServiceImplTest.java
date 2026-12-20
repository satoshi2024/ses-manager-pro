package com.ses.order;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.entity.SalesOrder;
import com.ses.entity.SalesOrderLine;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.SalesOrderLineMapper;
import com.ses.mapper.SalesOrderMapper;
import com.ses.service.ContractService;
import com.ses.service.impl.SalesOrderServiceImpl;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** T054対象限定テスト: 注文の状態機械・採番・金額集計・PO重複（L1）。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SalesOrderServiceImplTest {

    @Mock private SalesOrderMapper salesOrderMapper;
    @Mock private SalesOrderLineMapper lineMapper;
    @Mock private QuotationMapper quotationMapper;
    @Mock private ProjectMapper projectMapper;
    @Mock private EngineerMapper engineerMapper;
    @Mock private CustomerMapper customerMapper;
    @Mock private CustomerContactMapper customerContactMapper;
    @Mock private ContractMapper contractMapper;
    @Mock private ApprovalRequestMapper approvalRequestMapper;
    @Mock private ContractService contractService;
    @Mock private DataScopeService dataScopeService;
    @Mock private com.ses.service.DocumentService documentService;
    @Mock private com.ses.mapper.DocumentMapper documentMapper;
    @Mock private com.ses.mapper.DocumentVersionMapper documentVersionMapper;
    @Mock private com.ses.service.SalesOrderPdfService salesOrderPdfService;
    @Mock private com.ses.service.security.OrganizationScopeService organizationScopeService;
    @Mock private com.ses.service.IssuerProfileService issuerProfileService;

    @InjectMocks
    private SalesOrderServiceImpl service;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "baseMapper", salesOrderMapper);
        lenient().when(dataScopeService.isScoped()).thenReturn(false);
    }

    private SalesOrder draft(Long id, String status) {
        SalesOrder order = new SalesOrder();
        order.setId(id);
        order.setCustomerId(10L);
        order.setStatus(status);
        order.setVersion(0);
        lenient().when(salesOrderMapper.selectById(id)).thenReturn(order);
        lenient().when(salesOrderMapper.selectByIdForUpdate(id)).thenReturn(order);
        return order;
    }

    @Test
    @DisplayName("状態遷移: 下書き→受領確認→注文請提出→契約化→完了")
    void happyPathTransitions() {
        SalesOrder o1 = draft(1L, StatusConstants.ORDER_DRAFT);
        SalesOrder o2 = draft(2L, StatusConstants.ORDER_RECEIVED);
        SalesOrder o3 = draft(3L, StatusConstants.ORDER_ACK_SUBMITTED);
        SalesOrder o4 = draft(4L, StatusConstants.ORDER_CONTRACTED);
        when(lineMapper.selectList(any(Wrapper.class))).thenReturn(List.of(line(100L, "500000"), line(101L, "600000")));

        assertThat(service.changeStatus(1L, StatusConstants.ORDER_RECEIVED).getStatus())
                .isEqualTo(StatusConstants.ORDER_RECEIVED);
        assertThat(service.changeStatus(2L, StatusConstants.ORDER_ACK_SUBMITTED).getStatus())
                .isEqualTo(StatusConstants.ORDER_ACK_SUBMITTED);
        assertThat(service.changeStatus(3L, StatusConstants.ORDER_CONTRACTED).getStatus())
                .isEqualTo(StatusConstants.ORDER_CONTRACTED);
        assertThat(service.changeStatus(4L, StatusConstants.ORDER_COMPLETED).getStatus())
                .isEqualTo(StatusConstants.ORDER_COMPLETED);
    }

    @Test
    @DisplayName("状態遷移: 許可外遷移と契約化→取消（承認必須）は拒否する")
    void invalidTransitionsRejected() {
        SalesOrder d1 = draft(1L, StatusConstants.ORDER_DRAFT);
        // 下書き→契約化は許可外
        assertThatThrownBy(() -> service.changeStatus(1L, StatusConstants.ORDER_CONTRACTED))
                .isInstanceOf(BusinessException.class);

        SalesOrder d2 = draft(2L, StatusConstants.ORDER_DRAFT);
        // 下書き→取消は許可
        assertThat(service.changeStatus(2L, StatusConstants.ORDER_CANCELLED).getStatus())
                .isEqualTo(StatusConstants.ORDER_CANCELLED);

        SalesOrder d3 = draft(3L, StatusConstants.ORDER_CONTRACTED);
        // 契約化→取消は直接拒否（承認必須）
        assertThatThrownBy(() -> service.changeStatus(3L, StatusConstants.ORDER_CANCELLED))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.cancelRequiresApproval");
    }

    @Test
    @DisplayName("受領確認への遷移で金額snapshotが明細合計に固定される")
    void totalAmountSnapshotFixedOnReceipt() {
        SalesOrder order = draft(5L, StatusConstants.ORDER_DRAFT);
        when(salesOrderMapper.selectByIdForUpdate(5L)).thenReturn(order);
        when(lineMapper.selectList(any(Wrapper.class)))
                .thenReturn(List.of(line(200L, "500000"), line(201L, "600000")));

        service.changeStatus(5L, StatusConstants.ORDER_RECEIVED);

        assertThat(order.getTotalAmountSnapshot()).isEqualByComparingTo("1100000");
        assertThat(order.getStatus()).isEqualTo(StatusConstants.ORDER_RECEIVED);
    }

    @Test
    @DisplayName("受領確認への遷移で発行者snapshotが凍結される")
    void issuerSnapshotFixedOnReceipt() {
        SalesOrder order = draft(6L, StatusConstants.ORDER_DRAFT);
        order.setLegalEntityId(7L);
        when(lineMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        com.ses.dto.form.IssuerSnapshot issuer = new com.ses.dto.form.IssuerSnapshot(
                7L, "株式会社自社", null, null, null, null, null, null, null, "T1",
                null, null, null, null, null, null, null, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "issuerProfileService", issuerProfileService);
        when(issuerProfileService.resolve(7L, "SALES_ORDER")).thenReturn(issuer);
        when(issuerProfileService.toJson(issuer)).thenReturn("{\"issuer\":true}");

        service.changeStatus(6L, StatusConstants.ORDER_RECEIVED);

        assertThat(order.getIssuerSnapshotJson()).isEqualTo("{\"issuer\":true}");
    }

    @Test
    @DisplayName("注文請書の再発行は現在値で再生成せずarchive正本を返す")
    void acknowledgementReissueReturnsArchivedBytes() {
        SalesOrder order = draft(20L, StatusConstants.ORDER_ACK_SUBMITTED);
        order.setAcknowledgementDocumentId(99L);
        when(documentService.download(99L, null))
                .thenReturn(new java.io.ByteArrayInputStream("archived-pdf".getBytes()));

        byte[] result = service.generateAcknowledgementPdf(20L, java.util.Locale.JAPANESE);

        assertThat(new String(result)).isEqualTo("archived-pdf");
        org.mockito.Mockito.verify(salesOrderPdfService, org.mockito.Mockito.never()).generate(any(), any());
    }

    @Test
    @DisplayName("#239 初回発行は登録結果のdocumentIdを直接使いsnapshotから引き直さない")
    void acknowledgementFirstIssueUsesRegisteredDocumentIdDirectly() {
        // 初回は文書台帳の版が外側txのsnapshotに無く、引き直すとnull→500になっていた。
        // 登録結果のdocumentIdを受け取り、そのまま注文へ関連付けて注文請提出へ遷移すること。
        SalesOrder order = draft(22L, StatusConstants.ORDER_RECEIVED);
        when(salesOrderPdfService.generate(any(), any())).thenReturn(
                new com.ses.service.SalesOrderPdfService.GeneratedPdf("pdf".getBytes(), 77L));
        when(salesOrderMapper.update(eq(null), any())).thenReturn(1);
        when(salesOrderMapper.updateById(any(SalesOrder.class))).thenReturn(1);

        byte[] result = service.generateAcknowledgementPdf(22L, java.util.Locale.JAPANESE);

        assertThat(new String(result)).isEqualTo("pdf");
        assertThat(order.getStatus()).isEqualTo(StatusConstants.ORDER_ACK_SUBMITTED);
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<SalesOrder>> cap =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        org.mockito.Mockito.verify(salesOrderMapper).update(eq(null), cap.capture());
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<SalesOrder> wrapper =
                (com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<SalesOrder>) cap.getValue();
        assertThat(wrapper.getSqlSet()).contains("acknowledgement_document_id");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(77L);
        org.mockito.Mockito.verify(documentVersionMapper, org.mockito.Mockito.never())
                .findByIdempotencyKey(any(), any(), any(), any());
    }

    @Test
    @DisplayName("進行済み注文にarchive正本が無い場合はfail-closed")
    void acknowledgementReissueWithoutArchiveFailsClosed() {
        draft(21L, StatusConstants.ORDER_CONTRACTED);

        assertThatThrownBy(() -> service.generateAcknowledgementPdf(21L, java.util.Locale.JAPANESE))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.acknowledgementArchiveFailed");
        org.mockito.Mockito.verify(salesOrderPdfService, org.mockito.Mockito.never()).generate(any(), any());
    }

    @Test
    @DisplayName("#758 注文請書PDF未発行のダウンロードは500ではなく409の業務エラー")
    void downloadAcknowledgementPdfWhenNotIssuedReturns409() {
        draft(23L, StatusConstants.ORDER_DRAFT);

        assertThatThrownBy(() -> service.downloadAcknowledgementPdf(23L))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.order.acknowledgementNotIssued");
                });
        org.mockito.Mockito.verify(documentService, org.mockito.Mockito.never()).download(any(), any());
    }

    @Test
    @DisplayName("#240 任意項目はupdateStrategy=ALWAYSで空にしたらNULL保存できる")
    void clearableFieldsUseAlwaysUpdateStrategy() throws Exception {
        // グローバルのnot_null戦略ではnullがSET句から外れ旧値が残るため、任意項目はALWAYS必須。
        for (String field : List.of("contactId", "customerPoNo", "startDate", "endDate",
                "paymentTermsSnapshot")) {
            com.baomidou.mybatisplus.annotation.TableField ann = SalesOrder.class.getDeclaredField(field)
                    .getAnnotation(com.baomidou.mybatisplus.annotation.TableField.class);
            assertThat(ann).as(field).isNotNull();
            assertThat(ann.updateStrategy()).as(field)
                    .isEqualTo(com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS);
        }
    }

    @Test
    @DisplayName("#240 編集で任意項目を空にするとnullで更新される")
    void updateClearsOptionalFields() {
        SalesOrder order = draft(30L, StatusConstants.ORDER_DRAFT);
        order.setContactId(4L);
        order.setCustomerPoNo("QA4-PO-001");
        order.setStartDate(LocalDate.of(2027, 1, 1));
        order.setEndDate(LocalDate.of(2027, 6, 30));
        order.setPaymentTermsSnapshot("月末締め翌月末払い");
        order.setLegalEntityId(500L);
        com.ses.entity.OrganizationUnit unit = new com.ses.entity.OrganizationUnit();
        unit.setLegalEntityId(500L);
        when(organizationScopeService.listVisibleOrganizations(eq(500L), any()))
                .thenReturn(List.of(unit));
        when(salesOrderMapper.updateById(any(SalesOrder.class))).thenReturn(1);

        com.ses.dto.order.SalesOrderSaveRequest request = new com.ses.dto.order.SalesOrderSaveRequest();
        request.setCustomerId(10L);
        request.setLegalEntityId(500L);
        request.setOrderDate(LocalDate.of(2026, 12, 12));
        // contactId/customerPoNo/startDate/endDate/paymentTermsを明示的に空（null送信）で保存する
        request.setContactId(null);
        request.setCustomerPoNo(null);
        request.setStartDate(null);
        request.setEndDate(null);
        request.setPaymentTerms(null);
        com.ses.dto.order.SalesOrderSaveRequest.Line line =
                new com.ses.dto.order.SalesOrderSaveRequest.Line();
        line.setEngineerId(1L);
        line.setUnitPrice(new BigDecimal("500000"));
        request.setLines(List.of(line));

        service.updateFromRequest(30L, request);

        org.mockito.ArgumentCaptor<SalesOrder> cap = org.mockito.ArgumentCaptor.forClass(SalesOrder.class);
        org.mockito.Mockito.verify(salesOrderMapper).updateById(cap.capture());
        SalesOrder saved = cap.getValue();
        assertThat(saved.getContactId()).isNull();
        assertThat(saved.getCustomerPoNo()).isNull();
        assertThat(saved.getStartDate()).isNull();
        assertThat(saved.getEndDate()).isNull();
        assertThat(saved.getPaymentTermsSnapshot()).isNull();
    }

    @Test
    @DisplayName("注文保存は自社発行法人の未指定とscope外IDをfail-closedで拒否する")
    void orderSaveValidatesLegalEntityBinding() {
        com.ses.dto.order.SalesOrderSaveRequest request = new com.ses.dto.order.SalesOrderSaveRequest();
        request.setCustomerId(10L);
        request.setOrderDate(LocalDate.of(2026, 8, 5));
        com.ses.dto.order.SalesOrderSaveRequest.Line requestLine =
                new com.ses.dto.order.SalesOrderSaveRequest.Line();
        requestLine.setEngineerId(1L);
        requestLine.setUnitPrice(new BigDecimal("500000"));
        request.setLines(List.of(requestLine));

        assertThatThrownBy(() -> service.createFromRequest(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.legalEntityRequired");

        request.setLegalEntityId(500L);
        when(organizationScopeService.listVisibleOrganizations(eq(500L), eq(LocalDate.of(2026, 8, 5))))
                .thenReturn(List.of());
        assertThatThrownBy(() -> service.createFromRequest(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.legalEntityNotFound");
    }

    @Test
    @DisplayName("注文番号は連番採番される（O-yyyyMM-NNNN）")
    void orderNumberGeneration() {
        String prefix = "O-202608-";
        when(salesOrderMapper.selectMaxOrderNo(eq(prefix))).thenReturn(prefix + "0003");
        assertThat(service.generateOrderNo(LocalDate.of(2026, 8, 5))).isEqualTo(prefix + "0004");

        when(salesOrderMapper.selectMaxOrderNo(eq(prefix))).thenReturn(null);
        assertThat(service.generateOrderNo(LocalDate.of(2026, 8, 5))).isEqualTo(prefix + "0001");
    }

    @Test
    @DisplayName("PO重複判定: 同一顧客×同一POはtrue、別顧客/別POはfalse")
    void poDuplicateDetection() {
        when(salesOrderMapper.selectCount(any(Wrapper.class))).thenReturn(1L);
        assertThat(service.isCustomerPoDuplicate(10L, "PO-001")).isTrue();
        when(salesOrderMapper.selectCount(any(Wrapper.class))).thenReturn(0L);
        assertThat(service.isCustomerPoDuplicate(11L, "PO-001")).isFalse();
        assertThat(service.isCustomerPoDuplicate(10L, "   ")).isFalse();
    }

    @Test
    @DisplayName("R09-P2-06: scope外顧客のPO重複照会は拒否される（IDOR防止）")
    void poDuplicateRejectsScopeOutsideCustomer() {
        org.mockito.Mockito.doThrow(new BusinessException(404, "error.scope.notFound"))
                .when(dataScopeService).assertAllowedCustomer(999L);
        assertThatThrownBy(() -> service.isCustomerPoDuplicate(999L, "PO-001"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("S09-P1-01: quotation_id UNIQUE競合時は既存注文を返す")
    void createDraftFromQuotation_returnsExistingOnDuplicateKey() {
        com.ses.entity.Quotation quotation = new com.ses.entity.Quotation();
        quotation.setId(99L);
        quotation.setCustomerId(10L);
        quotation.setEngineerId(20L);
        quotation.setProjectId(30L);
        quotation.setUnitPrice(new BigDecimal("600000"));
        quotation.setStatus("受注"); // #670: 注文生成元は受注済み見積だけ
        when(quotationMapper.selectByIdForUpdate(99L)).thenReturn(quotation);

        SalesOrder winner = new SalesOrder();
        winner.setId(7L);
        winner.setQuotationId(99L);
        winner.setStatus(StatusConstants.ORDER_DRAFT);

        // 1回目=未存在、insert競合後の再取得、insertWithNoRetry内の再取得
        when(salesOrderMapper.selectOne(any())).thenReturn(null, winner, winner);
        when(salesOrderMapper.selectMaxOrderNo(any())).thenReturn(null);
        when(salesOrderMapper.insert(any(SalesOrder.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("uk_sales_order_quotation"));

        SalesOrder result = service.createDraftFromQuotation(99L);
        assertThat(result.getId()).isEqualTo(7L);
        org.mockito.Mockito.verify(lineMapper, org.mockito.Mockito.never()).insert(any(SalesOrderLine.class));
    }

    private SalesOrderLine line(Long id, String amount) {
        SalesOrderLine line = new SalesOrderLine();
        line.setId(id);
        line.setAmount(new BigDecimal(amount));
        return line;
    }
}
