package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.bporder.BpOrderDto;
import com.ses.dto.bporder.BpOrderIssueRequest;
import com.ses.dto.bporder.BpOrderSnapshot;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.BpCompany;
import com.ses.entity.BpOrder;
import com.ses.entity.BpTerms;
import com.ses.entity.Contract;
import com.ses.entity.Document;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerBpAffiliation;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpOrderMapper;
import com.ses.mapper.BpOrderNumberSequenceMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.BpTermsResolver;
import com.ses.service.DocumentService;
import com.ses.service.EngineerBpAffiliationService;
import com.ses.service.IssuerProfileService;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BP注文書コア（#827）: 発行・60日超え拒否・未定発行・補充版・台帳登録引数・
 * 顧客名/売単価の漏れなし・ポータル他BP404・受領。検査は実物の
 * {@link BpComplianceServiceImpl} を通す。
 */
class BpOrderServiceImplTest {

    private BpOrderMapper bpOrderMapper;
    private BpOrderNumberSequenceMapper bpOrderNumberSequenceMapper;
    private ContractMapper contractMapper;
    private BpCompanyMapper bpCompanyMapper;
    private EngineerMapper engineerMapper;
    private EngineerBpAffiliationService affiliationService;
    private BpTermsResolver termsResolver;
    private IssuerProfileService issuerProfileService;
    private DocumentService documentService;
    private BpOrderPdfServiceImpl pdfService;
    private BpOrderServiceImpl service;

    private Contract contract;
    private BpCompany bpCompany;
    private BpTerms terms;
    private final AtomicLong nextId = new AtomicLong(1);
    /** 連番表の代わり（tenant|法人|年 → last_number）。 */
    private final Map<String, Long> sequenceLastNumbers = new HashMap<>();
    /** 既存注文書番号（旧全体id採番の行）の代わり。 */
    private List<String> existingOrderNos = List.of();
    private final List<UpdateWrapper<BpOrder>> updateWrappers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        bpOrderMapper = Mockito.mock(BpOrderMapper.class);
        bpOrderNumberSequenceMapper = Mockito.mock(BpOrderNumberSequenceMapper.class);
        contractMapper = Mockito.mock(ContractMapper.class);
        bpCompanyMapper = Mockito.mock(BpCompanyMapper.class);
        engineerMapper = Mockito.mock(EngineerMapper.class);
        affiliationService = Mockito.mock(EngineerBpAffiliationService.class);
        termsResolver = Mockito.mock(BpTermsResolver.class);
        issuerProfileService = Mockito.mock(IssuerProfileService.class);
        documentService = Mockito.mock(DocumentService.class);
        pdfService = Mockito.mock(BpOrderPdfServiceImpl.class);
        SystemConfigService systemConfigService = Mockito.mock(SystemConfigService.class);
        when(systemConfigService.getInt("procurement.payment-max-days", 60)).thenReturn(60);

        service = new BpOrderServiceImpl(bpOrderMapper, bpOrderNumberSequenceMapper,
                contractMapper, bpCompanyMapper, engineerMapper,
                affiliationService,
                new BpComplianceServiceImpl(bpCompanyMapper, termsResolver, systemConfigService),
                termsResolver, issuerProfileService, documentService, pdfService,
                new ObjectMapper().findAndRegisterModules());

        contract = new Contract();
        contract.setId(10L);
        contract.setTenantId("default");
        contract.setLegalEntityId(1L);
        contract.setEngineerId(5L);
        contract.setCustomerId(7L);
        contract.setContractType("準委任");
        contract.setStartDate(LocalDate.of(2026, 5, 1));
        contract.setEndDate(LocalDate.of(2026, 10, 31));
        contract.setContractDate(LocalDate.of(2026, 4, 20));
        contract.setJobDescription("システム開発支援");
        contract.setWorkLocation("東京都内（リモート併用）");
        contract.setInspectionDueDate(LocalDate.of(2026, 6, 10));
        contract.setPaymentMethod("銀行振込");
        contract.setSellingPrice(new BigDecimal("900000"));
        contract.setCostPrice(new BigDecimal("600000"));
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        contract.setFractionRule("30分単位");
        when(contractMapper.selectById(10L)).thenReturn(contract);

        bpCompany = new BpCompany();
        bpCompany.setId(20L);
        bpCompany.setLegalName("株式会社BPテスト");
        bpCompany.setRepresentative("代表 太郎");
        bpCompany.setAddress("東京都千代田区1-1-1");
        bpCompany.setComplianceApplicability("FREELANCE_ACT");
        bpCompany.setPrimarySalesUserId(3L);
        when(bpCompanyMapper.selectById(20L)).thenReturn(bpCompany);

        Engineer engineer = new Engineer();
        engineer.setId(5L);
        engineer.setFullName("山田太郎");
        when(engineerMapper.selectById(5L)).thenReturn(engineer);

        EngineerBpAffiliation affiliation = new EngineerBpAffiliation();
        affiliation.setEngineerId(5L);
        affiliation.setBpCompanyId(20L);
        when(affiliationService.getActiveAffiliationAsOf(eq(5L), any())).thenReturn(affiliation);

        terms = new BpTerms();
        terms.setBpCompanyId(20L);
        terms.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        terms.setPaymentMonthOffset(1);
        terms.setPaymentDay(30);
        terms.setFeeBearer("PAYER");
        terms.setPaymentMethod("BANK_TRANSFER");
        when(termsResolver.resolveTermsAsOf(eq(20L), any())).thenAnswer(inv -> terms);

        when(issuerProfileService.resolve(1L, "BP_ORDER")).thenReturn(new IssuerSnapshot(
                1L, "株式会社自社", "100-0001", "東京都千代田区2-2-2", null, "03-0000-0000", null,
                "代表取締役", "自社 花子", "T1234567890123", null, null, null, null, null, null,
                null, null, null, null));

        when(bpOrderMapper.selectList(any())).thenReturn(List.of());
        when(bpOrderMapper.insert(any(BpOrder.class))).thenAnswer(inv -> {
            BpOrder order = inv.getArgument(0);
            order.setId(nextId.getAndIncrement());
            order.setCreatedAt(LocalDateTime.now());
            return 1;
        });
        when(bpOrderMapper.updateById(any(BpOrder.class))).thenReturn(1);
        when(bpOrderMapper.update(any(), any())).thenAnswer(inv -> {
            updateWrappers.add(inv.getArgument(1));
            return 1;
        });

        // 連番表（#858 項目6）: ensureRowは既存最大へ追随し、incrementで進む。
        when(bpOrderNumberSequenceMapper.selectExistingOrderNos(any(), Mockito.anyLong(), any()))
                .thenAnswer(inv -> existingOrderNos);
        when(bpOrderNumberSequenceMapper.ensureRow(any(), Mockito.anyLong(), Mockito.anyInt(),
                Mockito.anyLong())).thenAnswer(inv -> {
            String key = sequenceKey(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2));
            sequenceLastNumbers.merge(key, inv.getArgument(3), Math::max);
            return 1;
        });
        when(bpOrderNumberSequenceMapper.increment(any(), Mockito.anyLong(), Mockito.anyInt()))
                .thenAnswer(inv -> {
                    String key = sequenceKey(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2));
                    sequenceLastNumbers.merge(key, 1L, Long::sum);
                    return 1;
                });
        when(bpOrderNumberSequenceMapper.selectLastNumber(any(), Mockito.anyLong(), Mockito.anyInt()))
                .thenAnswer(inv -> sequenceLastNumbers.get(
                        sequenceKey(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2))));

        when(pdfService.generate(any())).thenReturn("%PDF-fake".getBytes(StandardCharsets.UTF_8));
        Document doc = new Document();
        doc.setId(900L);
        when(documentService.registerGenerated(any(), any())).thenReturn(doc);
        when(documentService.registerReceived(any(), any())).thenReturn(doc);
    }

    @Test
    void issue_正常発行と台帳登録引数() {
        BpOrderDto dto = service.issue(10L, new BpOrderIssueRequest());

        assertEquals("PO-2026-0001", dto.getOrderNo());
        assertEquals(1, dto.getVersionNo());
        assertEquals("ISSUED", dto.getStatus());
        assertEquals(LocalDate.of(2026, 4, 20), dto.getOrderDate());
        assertEquals("株式会社BPテスト", dto.getBpCompanyName());
        assertEquals(new BigDecimal("600000"), dto.getMonthlyAmount());
        assertEquals("PORTAL", dto.getDeliveryMethod());
        assertNotNull(dto.getDeliveredAt());
        assertTrue(dto.getWarnings().isEmpty());
        assertEquals(900L, dto.getDocumentId());

        ArgumentCaptor<DocumentRegisterRequest> req = ArgumentCaptor.forClass(DocumentRegisterRequest.class);
        verify(documentService).registerGenerated(req.capture(), any());
        verify(documentService).confirm(900L);
        assertEquals("BP_ORDER", req.getValue().getDocumentType());
        assertEquals("BP", req.getValue().getCounterpartyType());
        assertEquals(20L, req.getValue().getCounterpartyId());
        assertEquals(LocalDate.of(2026, 4, 20), req.getValue().getTransactionDate());
        assertEquals(new BigDecimal("600000"), req.getValue().getAmount());
        assertEquals("OUTGOING", req.getValue().getDirection());
        assertEquals("BP_ORDER:1", req.getValue().getBusinessKey());
        assertEquals("1", req.getValue().getVersionDiscriminator());
        assertEquals("BP_ORDER", req.getValue().getTargetType());
        assertEquals(1L, req.getValue().getTargetId());

        ArgumentCaptor<BpOrderSnapshot> snapshot = ArgumentCaptor.forClass(BpOrderSnapshot.class);
        verify(pdfService).generate(snapshot.capture());
        assertEquals("山田太郎", snapshot.getValue().engineerName());
        assertTrue(snapshot.getValue().paymentRuleText().contains("作業月の1か月後の30日"));
        assertTrue(snapshot.getValue().paymentRuleText().contains("2026年5月分 → 2026年6月30日"));
        assertEquals(LocalDate.of(2026, 6, 30), snapshot.getValue().firstPaymentDueDate());
        assertEquals(new BigDecimal("3333"), snapshot.getValue().overUnitPrice());
        assertEquals(new BigDecimal("4285"), snapshot.getValue().underUnitPrice());
        assertEquals("振込手数料は発注者（当社）負担", snapshot.getValue().feeBearerText());
    }

    @Test
    void issue_BPポータル組織へ注文書発行を通知する() {
        // #1203: 注文書の発行・差し替えをBPへ知らせる（以前は支払済メールだけだった）
        com.ses.service.portal.PortalNotificationService notification =
                Mockito.mock(com.ses.service.portal.PortalNotificationService.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.ses.service.portal.PortalNotificationService>
                provider = Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(notification);
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "portalNotificationServiceProvider", provider);

        BpOrderDto dto = service.issue(10L, new BpOrderIssueRequest());

        verify(notification).notifyBpOrganization(eq(20L), eq("BP_ORDER_ISSUED"),
                eq("portal.notification.bpOrderIssued.subject"),
                eq("portal.notification.bpOrderIssued.body"),
                Mockito.argThat(args -> args != null && args.length == 2
                        && dto.getOrderNo().equals(args[0]) && Integer.valueOf(1).equals(args[1])),
                eq("/portal/bp"));
    }

    @Test
    void issue_snapshotとDTOに顧客名と売単価が漏れない() {
        BpOrderDto dto = service.issue(10L, new BpOrderIssueRequest());

        ArgumentCaptor<BpOrder> saved = ArgumentCaptor.forClass(BpOrder.class);
        verify(bpOrderMapper).updateById(saved.capture());
        String json = saved.getValue().getContentSnapshotJson();
        assertFalse(json.contains("900000"), json);
        assertFalse(json.contains("sellingPrice"), json);
        assertFalse(json.contains("customer"), json);
        assertFalse(dto.toString().contains("900000"));
    }

    @Test
    void issue_60日超えは未定事項があっても拒否() {
        terms.setPaymentMonthOffset(2);
        terms.setPaymentDay(31);
        contract.setInspectionDueDate(null);
        BpOrderIssueRequest req = new BpOrderIssueRequest();
        req.setUndecidedItems(List.of(new BpOrderIssueRequest.UndecidedItem(
                "inspectionDueDate", "検査体制を調整中", LocalDate.of(2026, 5, 15))));

        BusinessException e = assertThrows(BusinessException.class, () -> service.issue(10L, req));
        assertEquals(400, e.getCode());
        assertEquals("error.bpOrder.complianceBlocked", e.getMessageKey());
        assertTrue(String.valueOf(e.getArgs()[0]).contains("EXCEEDS_MAX_PAYMENT_DAYS"));
        verify(bpOrderMapper, never()).insert(any(BpOrder.class));
    }

    @Test
    void issue_未定事項があれば発行でき無ければ拒否() {
        contract.setInspectionDueDate(null);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.issue(10L, new BpOrderIssueRequest()));
        assertTrue(String.valueOf(e.getArgs()[0]).contains("MISSING_INSPECTION_DUE_DATE"));

        BpOrderIssueRequest req = new BpOrderIssueRequest();
        req.setUndecidedItems(List.of(new BpOrderIssueRequest.UndecidedItem(
                "inspectionDueDate", "検査体制を調整中", LocalDate.of(2026, 5, 15))));
        BpOrderDto dto = service.issue(10L, req);
        assertEquals(1, dto.getUndecidedItems().size());
        assertEquals("inspectionDueDate", dto.getUndecidedItems().get(0).getField());

        ArgumentCaptor<BpOrderSnapshot> snapshot = ArgumentCaptor.forClass(BpOrderSnapshot.class);
        verify(pdfService).generate(snapshot.capture());
        assertNull(snapshot.getValue().inspectionRuleText());
        assertEquals(1, snapshot.getValue().undecidedItems().size());
    }

    @Test
    void issue_補充版は同番号で版が上がり旧版が置き換わる() {
        BpOrder existing = issuedOrder(1L, 1);
        when(bpOrderMapper.selectList(any())).thenReturn(List.of(existing));
        nextId.set(2);

        BpOrderDto dto = service.issue(10L, new BpOrderIssueRequest());

        assertEquals("PO-2026-0001", dto.getOrderNo());
        assertEquals(2, dto.getVersionNo());
        assertEquals(1, updateWrappers.size());
        assertTrue(updateWrappers.get(0).getParamNameValuePairs().containsValue("SUPERSEDED"));
    }

    @Test
    void issue_所属が無ければ400で契約が無ければ404() {
        when(affiliationService.getActiveAffiliationAsOf(eq(5L), any())).thenReturn(null);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.issue(10L, new BpOrderIssueRequest()));
        assertEquals(400, e.getCode());
        assertEquals("error.bpOrder.noBpAffiliation", e.getMessageKey());

        BusinessException notFound = assertThrows(BusinessException.class,
                () -> service.issue(999L, new BpOrderIssueRequest()));
        assertEquals(404, notFound.getCode());
    }

    @Test
    void issue_所属開始日が判定日より後なら期間確認を案内する() {
        // #1659: 所属そのものはあるが判定日を覆っていない場合は「未設定」と言わない。
        when(affiliationService.getActiveAffiliationAsOf(eq(5L), any())).thenReturn(null);
        com.ses.entity.EngineerBpAffiliation future = new com.ses.entity.EngineerBpAffiliation();
        future.setBpCompanyId(7L);
        future.setValidFrom(java.time.LocalDate.now().plusMonths(2));
        when(affiliationService.getAffiliationHistory(5L)).thenReturn(List.of(future));
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.issue(10L, new BpOrderIssueRequest()));
        assertEquals(400, e.getCode());
        assertEquals("error.bpOrder.noBpAffiliationAsOf", e.getMessageKey());
    }

    @Test
    void issue_法適用未確認は警告として応答に出る() {
        bpCompany.setComplianceApplicability(null);
        BpOrderDto dto = service.issue(10L, new BpOrderIssueRequest());
        assertEquals(List.of("UNCHECKED_COMPLIANCE_APPLICABILITY"), dto.getWarnings());
    }

    @Test
    void portal_他BPは404() {
        when(bpOrderMapper.selectOne(any())).thenReturn(null);
        BusinessException download = assertThrows(BusinessException.class,
                () -> service.portalDownloadPdf(1L, 99L));
        assertEquals(404, download.getCode());
        BusinessException ack = assertThrows(BusinessException.class,
                () -> service.acknowledge(1L, 99L, 50L));
        assertEquals(404, ack.getCode());
    }

    @Test
    void acknowledge_受領と再受領の冪等() {
        BpOrder order = issuedOrder(1L, 1);
        when(bpOrderMapper.selectOne(any())).thenReturn(order);
        when(bpOrderMapper.update(any(), any())).thenAnswer(inv -> {
            order.setAcknowledgedAt(LocalDateTime.of(2026, 5, 2, 10, 0));
            order.setAcknowledgedBy(50L);
            order.setAckMethod("PORTAL");
            return 1;
        });
        when(bpOrderMapper.selectById(1L)).thenReturn(order);

        BpOrderDto dto = service.acknowledge(1L, 20L, 50L);
        assertEquals("PORTAL", dto.getAckMethod());
        assertNotNull(dto.getAcknowledgedAt());

        // 受領済みへの再受領は既存を返し、更新しない
        BpOrderDto again = service.acknowledge(1L, 20L, 50L);
        assertEquals(dto.getAcknowledgedAt(), again.getAcknowledgedAt());
        verify(bpOrderMapper, Mockito.times(1)).update(any(), any());
    }

    @Test
    void acknowledge_旧版は409でupload受領済みも409() {
        BpOrder superseded = issuedOrder(1L, 1);
        superseded.setStatus("SUPERSEDED");
        when(bpOrderMapper.selectOne(any())).thenReturn(superseded);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.acknowledge(1L, 20L, 50L));
        assertEquals(409, e.getCode());
        assertEquals("error.bpOrder.notLatestVersion", e.getMessageKey());

        BpOrder acked = issuedOrder(2L, 2);
        acked.setAcknowledgedAt(LocalDateTime.now());
        when(bpOrderMapper.selectOne(any())).thenReturn(acked);
        BusinessException e2 = assertThrows(BusinessException.class,
                () -> service.uploadAcknowledgement(2L, 20L, 50L, ackPdf()));
        assertEquals(409, e2.getCode());
        assertEquals("error.bpOrder.alreadyAcknowledged", e2.getMessageKey());
    }

    @Test
    void uploadAcknowledgement_台帳INCOMING登録して受領() {
        BpOrder order = issuedOrder(1L, 1);
        order.setContentSnapshotJson("{\"monthlyAmount\":600000}");
        when(bpOrderMapper.selectOne(any())).thenReturn(order);
        when(bpOrderMapper.update(any(), any())).thenAnswer(inv -> {
            order.setAcknowledgedAt(LocalDateTime.now());
            order.setAckMethod("UPLOAD");
            order.setAckDocumentId(900L);
            return 1;
        });
        when(bpOrderMapper.selectById(1L)).thenReturn(order);

        BpOrderDto dto = service.uploadAcknowledgement(1L, 20L, 50L, ackPdf());

        assertEquals("UPLOAD", dto.getAckMethod());
        ArgumentCaptor<DocumentRegisterRequest> req = ArgumentCaptor.forClass(DocumentRegisterRequest.class);
        verify(documentService).registerReceived(req.capture(), any());
        verify(documentService).confirm(900L);
        assertEquals("BP_ORDER_ACK", req.getValue().getDocumentType());
        assertEquals("INCOMING", req.getValue().getDirection());
        assertEquals("BP_ORDER_ACK:1", req.getValue().getBusinessKey());
        // 冪等キーは試行ごとに分ける（補償取消後の再受領が取消済み文書に当たらない）。
        assertTrue(req.getValue().getVersionDiscriminator().startsWith("1:"));
        assertTrue(req.getValue().getVersionDiscriminator().length() > 10);
        assertEquals(3L, req.getValue().getCreatedBy());
    }

    /** #1205: 受領確認（PORTAL）を先に押しても、注文請書は後から提出できる。 */
    @Test
    void uploadAcknowledgement_受領確認の後でも提出できる() {
        BpOrder order = issuedOrder(1L, 1);
        order.setContentSnapshotJson("{\"monthlyAmount\":600000}");
        order.setAcknowledgedAt(LocalDateTime.of(2026, 5, 2, 10, 0));
        order.setAcknowledgedBy(50L);
        order.setAckMethod("PORTAL");
        when(bpOrderMapper.selectOne(any())).thenReturn(order);
        when(bpOrderMapper.update(any(), any())).thenAnswer(inv -> {
            order.setAckMethod("UPLOAD");
            order.setAckDocumentId(900L);
            return 1;
        });
        when(bpOrderMapper.selectById(1L)).thenReturn(order);

        BpOrderDto dto = service.uploadAcknowledgement(1L, 20L, 50L, ackPdf());

        assertEquals("UPLOAD", dto.getAckMethod());
        // 受領日時は最初の受領確認のまま
        assertEquals(LocalDateTime.of(2026, 5, 2, 10, 0), dto.getAcknowledgedAt());
        verify(documentService).registerReceived(any(), any());
    }

    @Test
    void downloadPdf_DOWNLOAD交付はdownload時に交付日時を記録() {
        BpOrder order = issuedOrder(1L, 1);
        order.setDeliveryMethod("DOWNLOAD");
        order.setDeliveredAt(null);
        order.setDocumentId(900L);
        when(bpOrderMapper.selectById(1L)).thenReturn(order);
        when(documentService.download(900L, null))
                .thenReturn(new ByteArrayInputStream("%PDF".getBytes(StandardCharsets.UTF_8)));

        byte[] pdf = service.downloadPdf(1L);

        assertEquals("%PDF", new String(pdf, StandardCharsets.UTF_8));
        assertEquals(1, updateWrappers.size());
        assertTrue(updateWrappers.get(0).getSqlSet().contains("delivered_at"));
        assertNotNull(order.getDeliveredAt());
    }

    @Test
    void latestAcknowledgedAt_最新版の受領日時() {
        BpOrder latest = issuedOrder(2L, 2);
        LocalDateTime ackAt = LocalDateTime.of(2026, 6, 1, 9, 0);
        latest.setAcknowledgedAt(ackAt);
        when(bpOrderMapper.selectList(any())).thenReturn(List.of(latest));
        assertEquals(ackAt, service.latestAcknowledgedAt(10L).orElseThrow());
    }

    @Test
    void issue_検査と印字の支払期日が一致し規則60日超は具体日で素通りしない() {
        // 再現ケース: 規則は3か月後の31日（受領2026-05-31から92日）だが、
        // 契約の具体日2026-06-15だけ見ると60日以内に見える。
        terms.setPaymentMonthOffset(3);
        terms.setPaymentDay(31);
        contract.setPaymentDueDate(LocalDate.of(2026, 6, 15));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.issue(10L, new BpOrderIssueRequest()));
        assertEquals(400, e.getCode());
        assertTrue(String.valueOf(e.getArgs()[0]).contains("EXCEEDS_MAX_PAYMENT_DAYS"));
        verify(bpOrderMapper, never()).insert(any(BpOrder.class));
    }

    @Test
    void issue_規則が60日以内なら具体日が遠くても印字snapshotは規則の期日() {
        contract.setPaymentDueDate(LocalDate.of(2026, 12, 31));

        service.issue(10L, new BpOrderIssueRequest());

        ArgumentCaptor<BpOrderSnapshot> snapshot = ArgumentCaptor.forClass(BpOrderSnapshot.class);
        verify(pdfService).generate(snapshot.capture());
        assertEquals(LocalDate.of(2026, 6, 30), snapshot.getValue().firstPaymentDueDate());
        assertTrue(snapshot.getValue().paymentRuleText().contains("作業月の1か月後の30日"));
    }

    @Test
    void issue_規則が無ければ契約の具体日を検査し印字する() {
        when(termsResolver.resolveTermsAsOf(eq(20L), any())).thenReturn(null);
        contract.setPaymentDueDate(LocalDate.of(2026, 6, 15));

        service.issue(10L, new BpOrderIssueRequest());

        ArgumentCaptor<BpOrderSnapshot> snapshot = ArgumentCaptor.forClass(BpOrderSnapshot.class);
        verify(pdfService).generate(snapshot.capture());
        assertEquals(LocalDate.of(2026, 6, 15), snapshot.getValue().firstPaymentDueDate());
        assertTrue(snapshot.getValue().paymentRuleText().contains("2026年6月15日"));
    }

    @Test
    void issue_未定事項の許可リスト外と重複と値ありは400() {
        contract.setInspectionDueDate(null);
        LocalDate decideBy = LocalDate.of(2026, 5, 15);
        List<List<BpOrderIssueRequest.UndecidedItem>> invalid = List.of(
                // 画面の選択肢に無い内部キー・finding code
                List.of(new BpOrderIssueRequest.UndecidedItem("MISSING_INSPECTION_DUE_DATE", "理由", decideBy)),
                List.of(new BpOrderIssueRequest.UndecidedItem("unknownField", "理由", decideBy)),
                // 重複
                List.of(new BpOrderIssueRequest.UndecidedItem("inspectionDueDate", "理由", decideBy),
                        new BpOrderIssueRequest.UndecidedItem("inspectionDueDate", "理由2", decideBy)),
                // 値があるのに未定（役務内容・支払期日は規則で解決済み・支払条件あり）
                List.of(new BpOrderIssueRequest.UndecidedItem("jobDescription", "理由", decideBy)),
                List.of(new BpOrderIssueRequest.UndecidedItem("paymentDueDate", "理由", decideBy)),
                List.of(new BpOrderIssueRequest.UndecidedItem("terms", "理由", decideBy)),
                List.of(new BpOrderIssueRequest.UndecidedItem("period", "理由", decideBy)));
        for (List<BpOrderIssueRequest.UndecidedItem> items : invalid) {
            BpOrderIssueRequest req = new BpOrderIssueRequest();
            req.setUndecidedItems(items);
            BusinessException e = assertThrows(BusinessException.class, () -> service.issue(10L, req),
                    "items=" + items.stream().map(BpOrderIssueRequest.UndecidedItem::getField).toList());
            assertEquals(400, e.getCode());
            assertEquals("error.bpOrder.undecidedInvalid", e.getMessageKey());
        }
        verify(bpOrderMapper, never()).insert(any(BpOrder.class));
    }

    @Test
    void issue_補充版は所属変更後も初版の宛先BPを引き継ぐ() {
        BpOrder existing = issuedOrder(1L, 1);
        when(bpOrderMapper.selectList(any())).thenReturn(List.of(existing));
        nextId.set(2);
        // 要員は現在別BP（99）へ移籍している。
        EngineerBpAffiliation moved = new EngineerBpAffiliation();
        moved.setEngineerId(5L);
        moved.setBpCompanyId(99L);
        when(affiliationService.getActiveAffiliationAsOf(eq(5L), any())).thenReturn(moved);

        BpOrderDto dto = service.issue(10L, new BpOrderIssueRequest());

        assertEquals(20L, dto.getBpCompanyId());
        assertEquals("株式会社BPテスト", dto.getBpCompanyName());
        assertEquals(2, dto.getVersionNo());
        verify(affiliationService, never()).getActiveAffiliationAsOf(any(), any());
        ArgumentCaptor<DocumentRegisterRequest> req = ArgumentCaptor.forClass(DocumentRegisterRequest.class);
        verify(documentService).registerGenerated(req.capture(), any());
        assertEquals(20L, req.getValue().getCounterpartyId());
    }

    @Test
    void uploadAcknowledgement_scan拒否は500に化けずそのまま返る() {
        BpOrder order = issuedOrder(1L, 1);
        when(bpOrderMapper.selectOne(any())).thenReturn(order);
        when(documentService.registerReceived(any(), any()))
                .thenThrow(BusinessException.of(400, "error.file.scanRejected"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.uploadAcknowledgement(1L, 20L, 50L, ackPdf()));
        assertEquals(400, e.getCode());
        assertEquals("error.file.scanRejected", e.getMessageKey());
    }

    @Test
    void uploadAcknowledgement_条件付きupdate0件は409() {
        BpOrder order = issuedOrder(1L, 1);
        order.setContentSnapshotJson("{\"monthlyAmount\":600000}");
        when(bpOrderMapper.selectOne(any())).thenReturn(order);
        // 並行受領で acknowledged_at が先に付いた想定。
        when(bpOrderMapper.update(any(), any())).thenReturn(0);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.uploadAcknowledgement(1L, 20L, 50L, ackPdf()));
        assertEquals(409, e.getCode());
        assertEquals("error.bpOrder.alreadyAcknowledged", e.getMessageKey());
        // 受領確保に失敗した並行受領は台帳へ何も登録しない（孤児を作らない）。
        verify(documentService, never()).registerReceived(any(), any());
        verify(documentService, never()).cancelRegistration(any());
    }

    @Test
    void issue_注文番号は法人ごとに年連番でそれぞれ0001から始まる() {
        BpOrderIssueRequest req = new BpOrderIssueRequest();
        req.setOrderDate(LocalDate.of(2027, 1, 15));
        when(issuerProfileService.resolve(2L, "BP_ORDER")).thenReturn(new IssuerSnapshot(
                2L, "株式会社別法人", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null));

        contract.setLegalEntityId(1L);
        assertEquals("PO-2027-0001", service.issue(10L, req).getOrderNo());
        assertEquals("PO-2027-0002", service.issue(10L, req).getOrderNo());

        contract.setLegalEntityId(2L);
        assertEquals("PO-2027-0001", service.issue(10L, req).getOrderNo());
    }

    @Test
    void issue_既存注文書番号の最大から連番を継続し衝突しない() {
        // 旧全体id採番の行が残る法人×年。形違い・別年の番号は数えない。
        existingOrderNos = List.of("PO-2026-0001", "PO-2026-0003", "PO-2026-XYZ", "PO-2025-9999");

        BpOrderDto dto = service.issue(10L, new BpOrderIssueRequest());

        assertEquals("PO-2026-0004", dto.getOrderNo());
        verify(bpOrderNumberSequenceMapper).ensureRow("default", 1L, 2026, 3L);
    }

    @Test
    void issue_補充版は連番を進めず同番号を維持する() {
        BpOrder existing = issuedOrder(1L, 1);
        when(bpOrderMapper.selectList(any())).thenReturn(List.of(existing));
        nextId.set(2);

        BpOrderDto dto = service.issue(10L, new BpOrderIssueRequest());

        assertEquals("PO-2026-0001", dto.getOrderNo());
        verify(bpOrderNumberSequenceMapper, never())
                .increment(any(), Mockito.anyLong(), Mockito.anyInt());
    }

    @Test
    void issue_基本契約が登録されていればsnapshotに基本契約行が入る() {
        bpCompany.setBasicContractName("業務委託基本契約");
        bpCompany.setBasicContractDate(LocalDate.of(2025, 4, 1));
        service.issue(10L, new BpOrderIssueRequest());

        bpCompany.setBasicContractDate(null);
        service.issue(10L, new BpOrderIssueRequest());

        bpCompany.setBasicContractName(null);
        bpCompany.setBasicContractDate(LocalDate.of(2025, 4, 1));
        service.issue(10L, new BpOrderIssueRequest());

        bpCompany.setBasicContractDate(null);
        service.issue(10L, new BpOrderIssueRequest());

        ArgumentCaptor<BpOrderSnapshot> snapshot = ArgumentCaptor.forClass(BpOrderSnapshot.class);
        verify(pdfService, Mockito.times(4)).generate(snapshot.capture());
        List<BpOrderSnapshot> snapshots = snapshot.getAllValues();
        assertEquals("2025年4月1日付 業務委託基本契約に基づく", snapshots.get(0).basicContractText());
        assertEquals("業務委託基本契約に基づく", snapshots.get(1).basicContractText());
        assertEquals("2025年4月1日付 業務委託基本契約に基づく", snapshots.get(2).basicContractText());
        assertNull(snapshots.get(3).basicContractText());
    }

    @Test
    void issue_台帳確定失敗では登録済み文書を補償取消する() {
        Mockito.doThrow(BusinessException.of(400, "error.document.notDraft"))
                .when(documentService).confirm(900L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.issue(10L, new BpOrderIssueRequest()));
        assertEquals("error.document.notDraft", e.getMessageKey());
        verify(documentService).cancelRegistration(900L);
    }

    @Test
    void issue_台帳登録後の更新失敗でも登録済み文書を補償取消する() {
        when(bpOrderMapper.updateById(any(BpOrder.class)))
                .thenThrow(new RuntimeException("update failed"));

        assertThrows(RuntimeException.class, () -> service.issue(10L, new BpOrderIssueRequest()));
        verify(documentService).cancelRegistration(900L);
    }

    @Test
    void uploadAcknowledgement_台帳確定失敗では登録済み文書を補償取消する() {
        BpOrder order = issuedOrder(1L, 1);
        order.setContentSnapshotJson("{\"monthlyAmount\":600000}");
        when(bpOrderMapper.selectOne(any())).thenReturn(order);
        Mockito.doThrow(BusinessException.of(400, "error.document.notDraft"))
                .when(documentService).confirm(900L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.uploadAcknowledgement(1L, 20L, 50L, ackPdf()));
        assertEquals("error.document.notDraft", e.getMessageKey());
        verify(documentService).cancelRegistration(900L);
    }

    @Test
    void issue_発行では数えず初回ダウンロードは印なし2回目は再発行印あり() throws Exception {
        // 履歴サービスを渡す経路（PR #961 高2）。発行はsnapshot固定だけ、
        // 最初の交付が1回目、2回目の交付で再発行印が付く。
        FormIssueHistoryService history = Mockito.mock(FormIssueHistoryService.class);
        org.springframework.beans.factory.ObjectProvider<FormIssueHistoryService> provider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(history);
        org.springframework.test.util.ReflectionTestUtils.setField(service,
                "formIssueHistoryProvider", provider);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "pdfFontUtils",
                new com.ses.common.util.PdfFontUtils(new com.ses.config.PdfProperties()));
        when(issuerProfileService.resolve(1L, "BP_ORDER")).thenReturn(new IssuerSnapshot(
                1L, "株式会社自社", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, "自社 花子"));

        service.issue(10L, new BpOrderIssueRequest());
        verify(history).captureSnapshot(eq("default"), eq(FormIssueHistoryService.BP_ORDER),
                eq(1L), eq("自社 花子"), eq(null), eq(null));
        verify(history, never()).recordIssue(any(), any(), any(), any(), any(), any());

        BpOrder order = issuedOrder(1L, 1);
        when(bpOrderMapper.selectById(1L)).thenReturn(order);
        byte[] original = minimalPdf();
        when(documentService.download(900L, null))
                .thenAnswer(inv -> new ByteArrayInputStream(original));
        LocalDateTime firstIssuedAt = LocalDateTime.of(2026, 12, 1, 10, 0);
        when(history.recordIssue(eq("default"), eq(FormIssueHistoryService.BP_ORDER), eq(1L),
                any(), any(), any()))
                .thenReturn(new FormIssueHistoryService.IssueState(1, firstIssuedAt,
                                "自社 花子", null, null, true),
                        new FormIssueHistoryService.IssueState(2, firstIssuedAt,
                                "自社 花子", null, null, true));

        byte[] first = service.downloadPdf(1L);
        assertEquals(new String(original, StandardCharsets.UTF_8),
                new String(first, StandardCharsets.UTF_8));
        assertFalse(pdfText(first).contains("再発行"), pdfText(first));

        byte[] second = service.downloadPdf(1L);
        assertTrue(pdfText(second).contains("再発行（初回発行日: 2026年12月1日）"),
                pdfText(second));
        verify(history, Mockito.times(2)).recordIssue(eq("default"),
                eq(FormIssueHistoryService.BP_ORDER), eq(1L), any(), any(), any());
    }

    private byte[] minimalPdf() throws Exception {
        com.lowagie.text.Document document = new com.lowagie.text.Document();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        com.lowagie.text.pdf.PdfWriter.getInstance(document, out);
        document.open();
        document.add(new com.lowagie.text.Paragraph("BP Order"));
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

    private String sequenceKey(String tenantId, long legalEntityKey, int orderYear) {
        return tenantId + "|" + legalEntityKey + "|" + orderYear;
    }

    private BpOrder issuedOrder(Long id, int versionNo) {
        BpOrder order = new BpOrder();
        order.setId(id);
        order.setTenantId("default");
        order.setLegalEntityId(1L);
        order.setContractId(10L);
        order.setBpCompanyId(20L);
        order.setOrderNo("PO-2026-0001");
        order.setVersionNo(versionNo);
        order.setOrderDate(LocalDate.of(2026, 4, 20));
        order.setStatus("ISSUED");
        order.setContentSnapshotJson("{}");
        order.setDeliveryMethod("PORTAL");
        order.setDeliveredAt(LocalDateTime.of(2026, 4, 20, 10, 0));
        order.setDocumentId(900L);
        return order;
    }

    private MockMultipartFile ackPdf() {
        byte[] bytes = "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.UTF_8);
        return new MockMultipartFile("file", "ack.pdf", "application/pdf", bytes);
    }
}
