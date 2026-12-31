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
        // 発行済みへの再送は画面がPDFを捨てるため、交付として数えてはならない
        // （数えると最初の注文請DLに再発行印が付く。PR #961 4回目review 低任意）。
        com.ses.service.impl.FormIssueHistoryService history =
                org.mockito.Mockito.mock(com.ses.service.impl.FormIssueHistoryService.class);
        org.springframework.beans.factory.ObjectProvider<
                com.ses.service.impl.FormIssueHistoryService> provider =
                org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(history);
        ReflectionTestUtils.setField(service, "formIssueHistoryProvider", provider);
        ReflectionTestUtils.setField(service, "pdfFontUtils",
                new com.ses.common.util.PdfFontUtils(new com.ses.config.PdfProperties()));

        byte[] result = service.generateAcknowledgementPdf(20L, java.util.Locale.JAPANESE);

        assertThat(new String(result)).isEqualTo("archived-pdf");
        org.mockito.Mockito.verify(salesOrderPdfService, org.mockito.Mockito.never()).generate(any(), any());
        org.mockito.Mockito.verify(history, org.mockito.Mockito.never())
                .recordIssue(any(), any(), any(), any(), any(), any());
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
                "paymentTermsSnapshot", "acknowledgedDate", "customerPoDate", "workLocation",
                "contractType", "settlementUnitMinutes", "settlementMethod")) {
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
        request.setVersion(0);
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


    @Test
    @DisplayName("#826 受領確認で請書日が当日固定され宛名snapshotが凍結される（contact優先）")
    void acknowledgedDateAndAddresseeSnapshotFixedOnReceipt() {
        SalesOrder order = draft(40L, StatusConstants.ORDER_DRAFT);
        order.setContactId(9L);
        when(lineMapper.selectList(any(Wrapper.class))).thenReturn(List.of(line(1L, "900000")));
        com.ses.entity.Customer customer = new com.ses.entity.Customer();
        customer.setId(10L);
        customer.setCompanyName("株式会社顧客");
        customer.setAddress("東京都千代田区");
        when(customerMapper.selectById(10L)).thenReturn(customer);
        com.ses.entity.CustomerContact contact = new com.ses.entity.CustomerContact();
        contact.setId(9L);
        contact.setCustomerId(10L);
        contact.setName("佐藤花子");
        contact.setDepartment("情報システム部");
        when(customerContactMapper.selectById(9L)).thenReturn(contact);

        service.changeStatus(40L, StatusConstants.ORDER_RECEIVED);

        assertThat(order.getAcknowledgedDate()).isEqualTo(LocalDate.now());
        assertThat(order.getCustomerContactSnapshotJson()).contains("佐藤花子").contains("情報システム部");
        assertThat(order.getTotalAmountSnapshot()).isEqualByComparingTo("900000"); // 税抜のまま
    }

    @Test
    @DisplayName("#826 請書日の既存値は保持され、contact無しは会社名snapshotになる")
    void acknowledgedDateKeptAndCompanySnapshot() {
        SalesOrder order = draft(41L, StatusConstants.ORDER_DRAFT);
        order.setAcknowledgedDate(LocalDate.of(2026, 12, 20));
        when(lineMapper.selectList(any(Wrapper.class))).thenReturn(List.of());
        com.ses.entity.Customer customer = new com.ses.entity.Customer();
        customer.setId(10L);
        customer.setCompanyName("株式会社顧客");
        when(customerMapper.selectById(10L)).thenReturn(customer);

        service.changeStatus(41L, StatusConstants.ORDER_RECEIVED);

        assertThat(order.getAcknowledgedDate()).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(order.getCustomerContactSnapshotJson()).contains("株式会社顧客");
        assertThat(order.getCustomerContactSnapshotJson()).doesNotContain("contactName\":\"");
    }

    @Test
    @DisplayName("#826 見積明細行ごとに注文明細を生成し単価・精算・over/under・取引条件を引き継ぐ")
    void createDraftFromQuotationMultiLine() {
        com.ses.entity.Quotation quotation = new com.ses.entity.Quotation();
        quotation.setId(99L);
        quotation.setCustomerId(10L);
        quotation.setContactId(9L);
        quotation.setProjectId(30L);
        quotation.setEngineerId(20L);
        quotation.setTitle("基幹刷新");
        quotation.setUnitPrice(new BigDecimal("900000"));
        quotation.setStatus("受注");
        quotation.setWorkPeriodFrom(LocalDate.of(2027, 1, 1));
        quotation.setWorkPeriodTo(LocalDate.of(2027, 3, 31));
        quotation.setWorkLocation("東京都千代田区");
        quotation.setContractType("準委任契約");
        quotation.setSettlementUnitMinutes(15);
        quotation.setSettlementMethod("上下割");
        quotation.setPaymentTerms("月末締め 翌月末払い");
        when(quotationMapper.selectByIdForUpdate(99L)).thenReturn(quotation);
        when(salesOrderMapper.selectOne(any())).thenReturn(null);
        when(salesOrderMapper.selectMaxOrderNo(any())).thenReturn(null);
        when(salesOrderMapper.insert(any(SalesOrder.class))).thenAnswer(inv -> {
            ((SalesOrder) inv.getArgument(0)).setId(500L);
            return 1;
        });
        com.ses.mapper.QuotationLineMapper quotationLineMapper =
                org.mockito.Mockito.mock(com.ses.mapper.QuotationLineMapper.class);
        ReflectionTestUtils.setField(service, "quotationLineMapper", quotationLineMapper);
        com.ses.entity.QuotationLine q1 = new com.ses.entity.QuotationLine();
        q1.setEngineerId(20L);
        q1.setWorkDescription("詳細設計");
        q1.setUnitPrice(new BigDecimal("900000"));
        q1.setSettlementMin(new BigDecimal("140"));
        q1.setSettlementMax(new BigDecimal("180"));
        q1.setOverUnitPrice(new BigDecimal("5000"));
        q1.setUnderUnitPrice(new BigDecimal("6428"));
        com.ses.entity.QuotationLine q2 = new com.ses.entity.QuotationLine();
        q2.setEngineerId(21L);
        q2.setWorkDescription("テスト");
        q2.setUnitPrice(new BigDecimal("700000"));
        q2.setSettlementMin(new BigDecimal("140"));
        q2.setSettlementMax(new BigDecimal("180"));
        q2.setOverUnitPrice(new BigDecimal("3888"));
        q2.setUnderUnitPrice(new BigDecimal("5000"));
        when(quotationLineMapper.selectByQuotationId(99L)).thenReturn(List.of(q1, q2));

        SalesOrder order = service.createDraftFromQuotation(99L);

        assertThat(order.getContactId()).isEqualTo(9L);
        assertThat(order.getStartDate()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(order.getEndDate()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(order.getWorkLocation()).isEqualTo("東京都千代田区");
        assertThat(order.getContractType()).isEqualTo("準委任契約");
        assertThat(order.getSettlementUnitMinutes()).isEqualTo(15);
        assertThat(order.getSettlementMethod()).isEqualTo("上下割");
        assertThat(order.getPaymentTermsSnapshot()).isEqualTo("月末締め 翌月末払い");
        org.mockito.ArgumentCaptor<SalesOrderLine> cap =
                org.mockito.ArgumentCaptor.forClass(SalesOrderLine.class);
        org.mockito.Mockito.verify(lineMapper, org.mockito.Mockito.times(2)).insert(cap.capture());
        List<SalesOrderLine> lines = cap.getAllValues();
        assertThat(lines.get(0).getEngineerId()).isEqualTo(20L);
        assertThat(lines.get(0).getWorkDescription()).isEqualTo("詳細設計");
        assertThat(lines.get(0).getPeriodFrom()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(lines.get(0).getPeriodTo()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(lines.get(0).getUnitPrice()).isEqualByComparingTo("900000");
        assertThat(lines.get(0).getOverUnitPrice()).isEqualByComparingTo("5000");
        assertThat(lines.get(0).getUnderUnitPrice()).isEqualByComparingTo("6428");
        assertThat(lines.get(1).getEngineerId()).isEqualTo(21L);
        assertThat(lines.get(1).getUnitPrice()).isEqualByComparingTo("700000");
        assertThat(lines.get(1).getOverUnitPrice()).isEqualByComparingTo("3888");
        assertThat(lines.get(1).getUnderUnitPrice()).isEqualByComparingTo("5000");
    }

    @Test
    @DisplayName("#826 computeDiffsは要員一致する見積行と比較し、無ければ親値と比較する")
    void computeDiffsMatchesQuotationLineByEngineer() {
        SalesOrder order = new SalesOrder();
        order.setId(60L);
        order.setQuotationId(99L);
        com.ses.entity.Quotation quotation = new com.ses.entity.Quotation();
        quotation.setId(99L);
        quotation.setUnitPrice(new BigDecimal("900000")); // 親=先頭行の写し
        quotation.setSettlementHoursMin(new BigDecimal("140"));
        quotation.setSettlementHoursMax(new BigDecimal("180"));
        when(quotationMapper.selectById(99L)).thenReturn(quotation);
        com.ses.mapper.QuotationLineMapper quotationLineMapper =
                org.mockito.Mockito.mock(com.ses.mapper.QuotationLineMapper.class);
        ReflectionTestUtils.setField(service, "quotationLineMapper", quotationLineMapper);
        com.ses.entity.QuotationLine q2 = new com.ses.entity.QuotationLine();
        q2.setEngineerId(21L);
        q2.setUnitPrice(new BigDecimal("700000"));
        q2.setSettlementMin(new BigDecimal("140"));
        q2.setSettlementMax(new BigDecimal("180"));
        when(quotationLineMapper.selectByQuotationId(99L)).thenReturn(List.of(q2));
        SalesOrderLine line = new SalesOrderLine();
        line.setId(1L);
        line.setEngineerId(21L);
        line.setUnitPrice(new BigDecimal("700000")); // 親値900000とは違うが見積行とは一致
        line.setSettlementMin(new BigDecimal("140"));
        line.setSettlementMax(new BigDecimal("180"));
        when(lineMapper.selectList(any(Wrapper.class))).thenReturn(List.of(line));
        when(contractMapper.selectByOrderLineForTenant(any(), any())).thenReturn(null);
        com.ses.entity.Engineer engineer = new com.ses.entity.Engineer();
        engineer.setFullName("要員B");
        when(engineerMapper.selectById(21L)).thenReturn(engineer);

        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        try {
            assertThat(service.computeDiffs(order)).isEmpty();
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.setTenantId(null);
        }
    }

    @Test
    @DisplayName("#826/#858 検証: 精算方式は3方式のみ・精算単位1..1440・行期間from<=to")
    void validationOfSettlementTerms() {
        com.ses.dto.order.SalesOrderSaveRequest request = validRequest();
        request.setSettlementMethod("固定");
        assertThatThrownBy(() -> service.createFromRequest(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.settlementMethodInvalid");

        com.ses.dto.order.SalesOrderSaveRequest request2 = validRequest();
        request2.setSettlementUnitMinutes(1441);
        assertThatThrownBy(() -> service.createFromRequest(request2))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.settlementUnitMinutesInvalid");

        com.ses.dto.order.SalesOrderSaveRequest request3 = validRequest();
        request3.getLines().get(0).setPeriodFrom(LocalDate.of(2027, 4, 1));
        request3.getLines().get(0).setPeriodTo(LocalDate.of(2027, 3, 31));
        assertThatThrownBy(() -> service.createFromRequest(request3))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.linePeriodInvalid");
    }

    @Test
    @DisplayName("#826 明細保存でover/underは手入力を無視して上下割で自動算出される")
    void lineOverUnderAutoCalculated() {
        SalesOrder order = draft(70L, StatusConstants.ORDER_DRAFT);
        order.setLegalEntityId(500L);
        com.ses.entity.OrganizationUnit unit = new com.ses.entity.OrganizationUnit();
        unit.setLegalEntityId(500L);
        when(organizationScopeService.listVisibleOrganizations(eq(500L), any()))
                .thenReturn(List.of(unit));
        when(salesOrderMapper.updateById(any(SalesOrder.class))).thenReturn(1);
        com.ses.dto.order.SalesOrderSaveRequest request = validRequest();
        request.getLines().get(0).setUnitPrice(new BigDecimal("900000"));
        request.getLines().get(0).setSettlementMin(new BigDecimal("140"));
        request.getLines().get(0).setSettlementMax(new BigDecimal("180"));
        request.getLines().get(0).setOverUnitPrice(new BigDecimal("1")); // 手入力は無視
        request.getLines().get(0).setUnderUnitPrice(new BigDecimal("2"));
        request.getLines().get(0).setWorkDescription("詳細設計");
        request.getLines().get(0).setPeriodFrom(LocalDate.of(2027, 1, 1));
        request.getLines().get(0).setPeriodTo(LocalDate.of(2027, 3, 31));

        service.updateFromRequest(70L, request);

        org.mockito.ArgumentCaptor<SalesOrderLine> cap =
                org.mockito.ArgumentCaptor.forClass(SalesOrderLine.class);
        org.mockito.Mockito.verify(lineMapper).insert(cap.capture());
        assertThat(cap.getValue().getOverUnitPrice()).isEqualByComparingTo("5000");
        assertThat(cap.getValue().getUnderUnitPrice()).isEqualByComparingTo("6428");
        assertThat(cap.getValue().getWorkDescription()).isEqualTo("詳細設計");
        assertThat(cap.getValue().getPeriodFrom()).isEqualTo(LocalDate.of(2027, 1, 1));
    }

    @Test
    @DisplayName("#858 直接指定は手入力単価を保持し中間割は中間時間で算出し直接指定の欠落は400")
    void settlementMethodsDirectAndMidpoint() {
        SalesOrder order = draft(71L, StatusConstants.ORDER_DRAFT);
        order.setLegalEntityId(500L);
        when(salesOrderMapper.updateById(any(SalesOrder.class))).thenReturn(1);

        com.ses.dto.order.SalesOrderSaveRequest direct = validRequest();
        direct.setSettlementMethod("直接指定");
        direct.getLines().get(0).setUnitPrice(new BigDecimal("800000"));
        direct.getLines().get(0).setSettlementMin(new BigDecimal("140"));
        direct.getLines().get(0).setSettlementMax(new BigDecimal("180"));
        direct.getLines().get(0).setOverUnitPrice(new BigDecimal("6000"));
        direct.getLines().get(0).setUnderUnitPrice(new BigDecimal("4000"));
        service.updateFromRequest(71L, direct);
        org.mockito.ArgumentCaptor<SalesOrderLine> cap =
                org.mockito.ArgumentCaptor.forClass(SalesOrderLine.class);
        org.mockito.Mockito.verify(lineMapper).insert(cap.capture());
        assertThat(cap.getValue().getOverUnitPrice()).isEqualByComparingTo("6000");
        assertThat(cap.getValue().getUnderUnitPrice()).isEqualByComparingTo("4000");

        com.ses.dto.order.SalesOrderSaveRequest midpoint = validRequest();
        midpoint.setSettlementMethod("中間割");
        midpoint.getLines().get(0).setUnitPrice(new BigDecimal("800000"));
        midpoint.getLines().get(0).setSettlementMin(new BigDecimal("140"));
        midpoint.getLines().get(0).setSettlementMax(new BigDecimal("180"));
        service.updateFromRequest(71L, midpoint);
        org.mockito.ArgumentCaptor<SalesOrderLine> cap2 =
                org.mockito.ArgumentCaptor.forClass(SalesOrderLine.class);
        org.mockito.Mockito.verify(lineMapper, org.mockito.Mockito.times(2)).insert(cap2.capture());
        assertThat(cap2.getAllValues().get(1).getOverUnitPrice()).isEqualByComparingTo("5000");
        assertThat(cap2.getAllValues().get(1).getUnderUnitPrice()).isEqualByComparingTo("5000");

        com.ses.dto.order.SalesOrderSaveRequest missing = validRequest();
        missing.setSettlementMethod("直接指定");
        missing.getLines().get(0).setOverUnitPrice(new BigDecimal("6000"));
        assertThatThrownBy(() -> service.updateFromRequest(71L, missing))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.order.directUnitPriceRequired");
    }

    @Test
    @DisplayName("#858 単価0円明細は算出単価0を送り返しても再保存できる")
    void zeroUnitPriceLineResavesWithCalculatedZeroOverUnder() {
        SalesOrder order = draft(72L, StatusConstants.ORDER_DRAFT);
        order.setLegalEntityId(500L);
        when(salesOrderMapper.updateById(any(SalesOrder.class))).thenReturn(1);

        com.ses.dto.order.SalesOrderSaveRequest request = validRequest();
        request.setSettlementMethod("上下割");
        request.getLines().get(0).setUnitPrice(BigDecimal.ZERO);
        request.getLines().get(0).setSettlementMin(new BigDecimal("140"));
        request.getLines().get(0).setSettlementMax(new BigDecimal("180"));
        request.getLines().get(0).setOverUnitPrice(BigDecimal.ZERO);
        request.getLines().get(0).setUnderUnitPrice(BigDecimal.ZERO);

        service.updateFromRequest(72L, request);

        org.mockito.ArgumentCaptor<SalesOrderLine> cap =
                org.mockito.ArgumentCaptor.forClass(SalesOrderLine.class);
        org.mockito.Mockito.verify(lineMapper).insert(cap.capture());
        assertThat(cap.getValue().getOverUnitPrice()).isEqualByComparingTo("0");
        assertThat(cap.getValue().getUnderUnitPrice()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("注文請DLは汎用document経路でも計数し初回印なし2回目印あり・原本は数えない")
    void downloadDocumentAcknowledgementCountsDelivery() throws Exception {
        // PR #961 再review 中2: 社内「注文請DL」が正本直DLで無計数だった。
        // 専用経路への配線に加え、汎用経路の直呼びも同じ計数＋印判定を通す。
        SalesOrder order = draft(24L, StatusConstants.ORDER_ACK_SUBMITTED);
        order.setTenantId("default");
        order.setSourceDocumentId(98L);
        order.setAcknowledgementDocumentId(99L);
        byte[] original = minimalPdf();
        when(documentService.download(eq(99L), eq(null)))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(original));
        when(documentService.download(eq(98L), eq(null)))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(original));

        com.ses.service.impl.FormIssueHistoryService history =
                org.mockito.Mockito.mock(com.ses.service.impl.FormIssueHistoryService.class);
        java.time.LocalDateTime first = java.time.LocalDateTime.of(2026, 12, 1, 10, 0);
        when(history.recordIssue(eq("default"),
                eq(com.ses.service.impl.FormIssueHistoryService.SALES_ORDER), eq(24L),
                any(), any(), any()))
                .thenReturn(new com.ses.service.impl.FormIssueHistoryService.IssueState(
                                1, first, null, null, null, true),
                        new com.ses.service.impl.FormIssueHistoryService.IssueState(
                                2, first, null, null, null, true));
        org.springframework.beans.factory.ObjectProvider<
                com.ses.service.impl.FormIssueHistoryService> provider =
                org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(history);
        ReflectionTestUtils.setField(service, "formIssueHistoryProvider", provider);
        ReflectionTestUtils.setField(service, "pdfFontUtils",
                new com.ses.common.util.PdfFontUtils(new com.ses.config.PdfProperties()));

        // 原本DLは交付帳票ではないため数えない。
        service.downloadDocument(24L, 98L).readAllBytes();
        org.mockito.Mockito.verify(history, org.mockito.Mockito.never())
                .recordIssue(any(), any(), any(), any(), any(), any());

        byte[] firstPdf = service.downloadDocument(24L, 99L).readAllBytes();
        assertThat(pdfText(firstPdf)).doesNotContain("再発行");
        byte[] secondPdf = service.downloadDocument(24L, 99L).readAllBytes();
        assertThat(pdfText(secondPdf)).contains("再発行（初回発行日: 2026年12月1日）");
        org.mockito.Mockito.verify(history, org.mockito.Mockito.times(2)).recordIssue(
                eq("default"),
                eq(com.ses.service.impl.FormIssueHistoryService.SALES_ORDER), eq(24L),
                any(), any(), any());
    }

    private byte[] minimalPdf() throws Exception {
        com.lowagie.text.Document document = new com.lowagie.text.Document();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        com.lowagie.text.pdf.PdfWriter.getInstance(document, out);
        document.open();
        document.add(new com.lowagie.text.Paragraph("Order Acknowledgement"));
        document.close();
        return out.toByteArray();
    }

    private String pdfText(byte[] pdf) throws Exception {
        com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
        try {
            return new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
    }

    private com.ses.dto.order.SalesOrderSaveRequest validRequest() {
        com.ses.dto.order.SalesOrderSaveRequest request = new com.ses.dto.order.SalesOrderSaveRequest();
        request.setCustomerId(10L);
        request.setLegalEntityId(500L);
        request.setVersion(0);
        request.setOrderDate(LocalDate.of(2026, 12, 20));
        com.ses.entity.OrganizationUnit unit = new com.ses.entity.OrganizationUnit();
        unit.setLegalEntityId(500L);
        lenient().when(organizationScopeService.listVisibleOrganizations(eq(500L), any()))
                .thenReturn(List.of(unit));
        com.ses.dto.order.SalesOrderSaveRequest.Line line =
                new com.ses.dto.order.SalesOrderSaveRequest.Line();
        line.setEngineerId(1L);
        line.setUnitPrice(new BigDecimal("500000"));
        request.setLines(List.of(line));
        return request;
    }

    private SalesOrderLine line(Long id, String amount) {
        SalesOrderLine line = new SalesOrderLine();
        line.setId(id);
        line.setAmount(new BigDecimal(amount));
        return line;
    }
}