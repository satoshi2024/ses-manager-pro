package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.document.DocumentSearchQuery;
import com.ses.dto.document.IntegrityFinding;
import com.ses.entity.Document;
import com.ses.entity.DocumentAccessLog;
import com.ses.entity.DocumentDisposalRequest;
import com.ses.entity.DocumentLink;
import com.ses.entity.DocumentType;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.DocumentAccessLogMapper;
import com.ses.mapper.DocumentDisposalRequestMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentTypeMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import com.ses.service.storage.DocumentStorage;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * T022 DocumentService 単体テスト。
 */
@ExtendWith(MockitoExtension.class)
class DocumentServiceImplTest {

    @Mock DocumentMapper documentMapper;
    @Mock DocumentVersionMapper documentVersionMapper;
    @Mock DocumentLinkMapper documentLinkMapper;
    @Mock DocumentAccessLogMapper documentAccessLogMapper;
    @Mock DocumentDisposalRequestMapper documentDisposalRequestMapper;
    @Mock DocumentTypeMapper documentTypeMapper;
    @Mock com.ses.service.security.DataScopeService dataScopeService;
    @Mock DocumentStorage documentStorage;
    @Mock ObjectProvider<FileScanner> fileScannerProvider;
    @Mock FileScanner fileScanner;
    @Mock com.ses.mapper.DocumentHashClaimMapper documentHashClaimMapper;
    @Mock ObjectProvider<com.ses.service.security.AuthorizationService> authorizationServiceProvider;
    @Mock ObjectProvider<com.ses.service.EngineerAccountLinkService> engineerAccountLinkServiceProvider;
    @Mock ObjectProvider<com.ses.service.security.OrganizationScopeService> organizationScopeServiceProvider;
    @Mock com.ses.service.AssetScopeService assetScopeService;
    @Mock com.ses.service.security.LegalEntityContextService legalEntityContextService;
    /** NF01 F3: 状態・linkの書込みは実serviceで同じmapper mockへ流し、epoch fenceだけをmockにする。 */
    @Mock com.ses.service.security.epoch.AuthorizationEpochFence epochFence;

    DocumentServiceImpl sut;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        var config = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(config, "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, Document.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, DocumentVersion.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, DocumentLink.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, DocumentAccessLog.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, DocumentDisposalRequest.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, DocumentType.class);
        // #310: 取引先名称検索の顧客・BP解決で LambdaQueryWrapper を組み立てるため
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, com.ses.entity.Customer.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, com.ses.entity.BpCompany.class);
        // #850: 取込原本のscope判定で ResumeIngestion の LambdaQueryWrapper を組み立てるため。
        // 初期化しないと、他のテストが先に初期化した時だけ通る実行順依存の失敗になる。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, com.ses.entity.ResumeIngestion.class);

        var principal = User.withUsername("1").password("").authorities("ROLE_管理者").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

        lenient().when(fileScannerProvider.getIfAvailable()).thenReturn(fileScanner);
        lenient().when(fileScanner.scan(any(), any())).thenReturn(FileScanResult.clean("test"));
        lenient().when(authorizationServiceProvider.getIfAvailable()).thenReturn(null);
        lenient().when(engineerAccountLinkServiceProvider.getIfAvailable()).thenReturn(null);
        lenient().when(organizationScopeServiceProvider.getIfAvailable()).thenReturn(null);
        org.mockito.stubbing.Answer<DocumentType> documentTypeAnswer = invocation -> {
            String code = invocation.getArgument(0, String.class);
            DocumentType type = new DocumentType();
            type.setCode(code);
            type.setDirection(("INVOICE_IN".equals(code) || "ORDER_RECEIVED".equals(code)
                    || "ESIGN_CERT".equals(code) || "SERVICE_REQUEST_ATTACHMENT".equals(code))
                    ? "INCOMING" : "OUTGOING");
            type.setRetentionYears(10);
            type.setRetentionStartRule("TRANSACTION_DATE");
            return type;
        };
        lenient().when(documentTypeMapper.selectActiveByCode(anyString())).thenAnswer(documentTypeAnswer);

        // ObjectProvider は型消去で @InjectMocks が取り違えるため、コンストラクタで明示配線する
        sut = new DocumentServiceImpl(
                documentMapper,
                documentVersionMapper,
                documentLinkMapper,
                documentAccessLogMapper,
                documentDisposalRequestMapper,
                documentTypeMapper,
                dataScopeService,
                documentStorage,
                fileScannerProvider,
                null,
                null,
                documentHashClaimMapper,
                authorizationServiceProvider,
                engineerAccountLinkServiceProvider,
                organizationScopeServiceProvider,
                assetScopeService,
                new com.ses.service.document.DocumentEligibilityService(
                        documentMapper, documentDisposalRequestMapper, epochFence),
                new com.ses.service.document.DocumentLinkCommandService(documentLinkMapper, documentMapper, epochFence),
                com.ses.privacy.production.retention.hold.PrivacyHoldTestGuards.noHoldsGuard());
        org.springframework.test.util.ReflectionTestUtils.setField(
                sut, "legalEntityContextService", legalEntityContextService);
        lenient().when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
    }

    @AfterEach
    void tearDown() {
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void computeSha256_fixedInput_returnsExpectedHex() {
        byte[] input = "hello".getBytes(StandardCharsets.UTF_8);
        String hash = DocumentServiceImpl.computeSha256(input);
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", hash);
    }

    @Test
    void registerGenerated_idempotentKey_doesNotCreateSecondVersion() {
        DocumentVersion existingVersion = new DocumentVersion();
        existingVersion.setId(99L);
        existingVersion.setDocumentId(1L);

        Document existingDoc = new Document();
        existingDoc.setId(1L);
        existingDoc.setTenantId("default");
        existingDoc.setLegalEntityId("1");
        existingDoc.setDocumentType("INVOICE_OUT");
        existingDoc.setStatus("DRAFT");

        when(documentVersionMapper.findByIdempotencyKey(anyString(), eq("GENERATED"), eq("INVOICE:1"), eq("v1")))
                .thenReturn(existingVersion);
        when(documentMapper.selectOne(any())).thenReturn(existingDoc);

        var req = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(1L)
                .sourceType("GENERATED")
                .businessKey("INVOICE:1")
                .versionDiscriminator("v1")
                .direction("OUTGOING")
                .build();

        Document result = sut.registerGenerated(req, new ByteArrayInputStream("content".getBytes()));

        verify(documentMapper, never()).insert(any(Document.class));
        verify(documentVersionMapper, never()).insert(any(DocumentVersion.class));
        assertEquals(1L, result.getId());
    }

    /** #1247: 保存先の容量不足は汎用500ではなく保存場所の文言キーで返し、元の例外を cause に残す。 */
    @Test
    void registerGenerated_storageNoSpace_throwsStorageWriteFailedWithCause() {
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(null);
        var io = new IOException("No space left on device");
        doThrow(new com.ses.service.storage.DocumentStorageException("書き込み", "k", io))
                .when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());

        var req = DocumentRegisterRequest.builder()
                .documentType("BP_ORDER")
                .sourceType("GENERATED")
                .businessKey("BP_ORDER:1")
                .versionDiscriminator("1")
                .direction("OUTGOING")
                .build();

        BusinessException ex = assertThrows(BusinessException.class, () ->
                sut.registerGenerated(req, new ByteArrayInputStream("pdf".getBytes())));

        assertEquals(500, ex.getCode());
        assertEquals("error.file.storageWriteFailed", ex.getMessageKey());
        assertTrue(com.ses.service.storage.DocumentStorageException.isNoSpace(ex));
        verify(documentMapper, never()).insert(any(Document.class));
    }

    @Test
    void registerGenerated_scanInfected_throws400ScanRejected() {
        when(fileScanner.scan(any(), any())).thenReturn(FileScanResult.infected("test"));
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);

        var req = DocumentRegisterRequest.builder()
                .documentType("CONTRACT")
                .sourceType("GENERATED")
                .businessKey("CONTRACT:99")
                .versionDiscriminator("v1")
                .direction("OUTGOING")
                .build();

        BusinessException ex = assertThrows(BusinessException.class, () ->
                sut.registerGenerated(req, new ByteArrayInputStream("bad content".getBytes())));

        assertEquals(400, ex.getCode());
        assertEquals("error.file.scanRejected", ex.getMessageKey());
    }

    @Test
    void registerGenerated_newDocument_versionNoIs1() {
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        doNothing().when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());
        doNothing().when(documentStorage).promote(anyString());
        when(documentMapper.insert(any(Document.class))).thenAnswer(inv -> {
            Document d = inv.getArgument(0);
            d.setId(10L);
            return 1;
        });
        when(documentVersionMapper.insert(any(DocumentVersion.class))).thenReturn(1);
        when(documentAccessLogMapper.insert(any(DocumentAccessLog.class))).thenReturn(1);

        var req = DocumentRegisterRequest.builder()
                .documentType("CONTRACT")
                .sourceType("GENERATED")
                .businessKey("CONTRACT:5")
                .versionDiscriminator("v1")
                .direction("OUTGOING")
                .originalName("contract.pdf")
                .build();

        sut.registerGenerated(req, new ByteArrayInputStream("pdf".getBytes()));

        ArgumentCaptor<DocumentVersion> versionCaptor = ArgumentCaptor.forClass(DocumentVersion.class);
        verify(documentVersionMapper).insert(versionCaptor.capture());
        assertEquals(1, versionCaptor.getValue().getVersionNo());
    }

    @Test
    void registerReceived_hashClaim重複はCLEAN後metadata保存で409となりStorageを補償削除する() {
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        when(documentMapper.insert(any(Document.class))).thenAnswer(inv -> {
            ((Document) inv.getArgument(0)).setId(10L);
            return 1;
        });
        when(documentHashClaimMapper.insertClaim(anyString(), eq("ORDER_RECEIVED"), anyString(), eq(10L)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("duplicate"));
        var req = DocumentRegisterRequest.builder()
                .documentType("ORDER_RECEIVED").sourceType("RECEIVED")
                .businessKey("ORDER_RECEIVED:1").versionDiscriminator("1").build();

        BusinessException ex = assertThrows(BusinessException.class, () ->
                sut.registerReceived(req, new ByteArrayInputStream("same".getBytes())));

        assertEquals(409, ex.getCode());
        assertEquals("error.order.duplicateSourceDocument", ex.getMessageKey());
        verify(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());
        verify(documentStorage).delete(anyString());
    }

    @Test
    void registerReceived_transactionRollbackでstorage実体を補償削除する() {
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        when(documentMapper.insert(any(Document.class))).thenAnswer(inv -> {
            ((Document) inv.getArgument(0)).setId(11L);
            return 1;
        });
        when(documentHashClaimMapper.insertClaim(anyString(), eq("ORDER_RECEIVED"), anyString(), eq(11L))).thenReturn(1);
        when(documentVersionMapper.insert(any(DocumentVersion.class))).thenReturn(1);
        when(documentAccessLogMapper.insert(any(DocumentAccessLog.class))).thenReturn(1);
        var req = DocumentRegisterRequest.builder()
                .documentType("ORDER_RECEIVED").sourceType("RECEIVED")
                .businessKey("ORDER_RECEIVED:2").versionDiscriminator("1").build();

        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            sut.registerReceived(req, new ByteArrayInputStream("content".getBytes()));
            var synchronizations = org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
            assertFalse(synchronizations.isEmpty());
            synchronizations.forEach(sync -> sync.afterCompletion(
                    org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        verify(documentStorage).delete(anyString());
    }

    @Test
    void registerReceived_storagePutFailureでも即時cleanupする() {
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        doThrow(new RuntimeException("simulated put failure"))
                .when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());
        var req = DocumentRegisterRequest.builder()
                .documentType("ORDER_RECEIVED").sourceType("RECEIVED")
                .businessKey("ORDER_RECEIVED:3").versionDiscriminator("1").build();

        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            assertThrows(RuntimeException.class, () ->
                    sut.registerReceived(req, new ByteArrayInputStream("content".getBytes())));
            verify(documentStorage).delete(anyString());
            assertTrue(org.springframework.transaction.support.TransactionSynchronizationManager
                    .getSynchronizations().isEmpty(), "Storage put前にDB transaction補償を登録しない");
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void addVersion_confirmedDocument_updatesStatusToAmended() {
        Document doc = new Document();
        doc.setId(10L);
        doc.setTenantId("default");
        doc.setStatus("CONFIRMED");
        doc.setVersion(1L);
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        doNothing().when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());
        doNothing().when(documentStorage).promote(anyString());
        when(documentMapper.update(any(), any())).thenReturn(1);

        DocumentVersion latest = new DocumentVersion();
        latest.setVersionNo(1);
        when(documentVersionMapper.findLatestByTenantAndDocumentId("default", 10L)).thenReturn(latest);
        when(documentVersionMapper.insert(any(DocumentVersion.class))).thenReturn(1);
        when(documentAccessLogMapper.insert(any(DocumentAccessLog.class))).thenReturn(1);

        var req = DocumentRegisterRequest.builder()
                .documentType("CONTRACT")
                .sourceType("RECEIVED")
                .businessKey("CONTRACT:5")
                .versionDiscriminator("v2")
                .direction("OUTGOING")
                .originalName("contract_v2.pdf")
                .build();

        DocumentVersion result = sut.addVersion(10L, req, new ByteArrayInputStream("pdf2".getBytes()));

        ArgumentCaptor<DocumentVersion> cap = ArgumentCaptor.forClass(DocumentVersion.class);
        verify(documentVersionMapper).insert(cap.capture());
        assertEquals(2, cap.getValue().getVersionNo());
        verify(documentMapper).update(any(), any());
    }

    @Test
    void addVersion_optimisticLockConflict_throws409() {
        Document doc = new Document();
        doc.setId(10L);
        doc.setTenantId("default");
        doc.setStatus("CONFIRMED");
        doc.setVersion(1L);
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        doNothing().when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());
        when(documentMapper.update(any(), any())).thenReturn(0); // CAS 失敗

        var req = DocumentRegisterRequest.builder()
                .documentType("CONTRACT")
                .sourceType("RECEIVED")
                .businessKey("CONTRACT:5")
                .versionDiscriminator("v2")
                .direction("OUTGOING")
                .build();

        BusinessException ex = assertThrows(BusinessException.class, () ->
                sut.addVersion(10L, req, new ByteArrayInputStream("pdf2".getBytes())));
        assertEquals(409, ex.getCode());
        assertEquals("error.document.optimisticLock", ex.getMessageKey());
    }

    @Test
    void addVersion_digitalInvoiceDocument_nullDocumentType_throws400NotNpe() {
        // #1442同型: 電子インボイス文書への版追加でdocumentType未指定だと、
        // 種別検証より前の法人解決がcontains(null)でNPE(500)になっていた。
        Document doc = new Document();
        doc.setId(10L);
        doc.setTenantId("default");
        doc.setDocumentType("INVOICE_OUT");
        doc.setLegalEntityId("1");
        doc.setStatus("CONFIRMED");
        doc.setVersion(1L);
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);

        var req = DocumentRegisterRequest.builder()
                .legalEntityId(1L)
                .sourceType("RECEIVED")
                .direction("OUTGOING")
                .build();

        BusinessException ex = assertThrows(BusinessException.class, () ->
                sut.addVersion(10L, req, new ByteArrayInputStream("pdf2".getBytes())));
        assertEquals(400, ex.getCode());
        assertEquals("error.document.invalidType", ex.getMessageKey());
    }

    @Test
    void requestDisposal_legalHoldActive_throwsBusinessException() {
        Document doc = new Document();
        doc.setId(5L);
        doc.setTenantId("default");
        doc.setLegalHoldFlag(1);
        doc.setRetentionUntil(LocalDate.now().plusYears(5));
        doc.setStatus("CONFIRMED");
        when(documentMapper.selectOne(any())).thenReturn(doc);

        var ex = assertThrows(BusinessException.class, () -> sut.requestDisposal(5L, "廃棄理由"));
        assertEquals(400, ex.getCode());
        assertEquals("error.document.legalHoldActive", ex.getMessageKey());
    }

    @Test
    void requestDisposal_retentionUntilNull_throwsBusinessException() {
        Document doc = new Document();
        doc.setId(6L);
        doc.setTenantId("default");
        doc.setLegalHoldFlag(0);
        doc.setRetentionUntil(null);
        doc.setStatus("CONFIRMED");
        when(documentMapper.selectOne(any())).thenReturn(doc);

        var ex = assertThrows(BusinessException.class, () -> sut.requestDisposal(6L, "廃棄理由"));
        assertEquals(400, ex.getCode());
        assertEquals("error.document.retentionUndetermined", ex.getMessageKey());
    }

    @Test
    void requestDisposal_retentionNotExpired_throwsBusinessException() {
        Document doc = new Document();
        doc.setId(8L);
        doc.setTenantId("default");
        doc.setLegalHoldFlag(0);
        doc.setRetentionUntil(LocalDate.now().plusYears(5));
        doc.setStatus("CONFIRMED");
        when(documentMapper.selectOne(any())).thenReturn(doc);

        var ex = assertThrows(BusinessException.class, () -> sut.requestDisposal(8L, "廃棄理由"));
        assertEquals(400, ex.getCode());
        assertEquals("error.document.retentionNotExpired", ex.getMessageKey());
    }

    @Test
    void placeLegalHold_optimisticLockConflict_throwsBusinessException() {
        Document doc = new Document();
        doc.setId(7L);
        doc.setTenantId("default");
        doc.setLegalHoldFlag(0);
        doc.setVersion(1L);
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(documentMapper.update(any(), any())).thenReturn(0);

        var ex = assertThrows(BusinessException.class, () -> sut.placeLegalHold(7L, true, "訴訟対応"));
        assertEquals(409, ex.getCode());
    }

    @Test
    void executeDisposal_legalHoldActive_throws400() {
        DocumentDisposalRequest req = new DocumentDisposalRequest();
        req.setId(200L);
        req.setDocumentId(5L);
        req.setStatus("APPROVED");
        when(documentDisposalRequestMapper.selectById(200L)).thenReturn(req);

        Document doc = new Document();
        doc.setId(5L);
        doc.setTenantId("default");
        doc.setLegalHoldFlag(1); // 途中で hold が設定された
        when(documentMapper.selectOne(any())).thenReturn(doc);

        BusinessException ex = assertThrows(BusinessException.class, () -> sut.executeDisposal(200L));
        assertEquals(400, ex.getCode());
        assertEquals("error.document.legalHoldActive", ex.getMessageKey());
    }

    @Test
    void approveDisposal_selfApproval_throwsBusinessException() {
        DocumentDisposalRequest req = new DocumentDisposalRequest();
        req.setId(200L);
        req.setDocumentId(5L);
        req.setStatus("PENDING");
        req.setRequestedBy(1L); // SecurityContext の 1L と一致

        when(documentDisposalRequestMapper.selectById(200L)).thenReturn(req);
        Document doc = new Document();
        doc.setId(5L);
        doc.setTenantId("default");
        doc.setDocumentType("CONTRACT");
        when(documentMapper.selectOne(any())).thenReturn(doc);

        var ex = assertThrows(BusinessException.class, () -> sut.approveDisposal(200L));
        assertEquals(400, ex.getCode());
        assertEquals("error.document.disposalSelfApproval", ex.getMessageKey());
    }

    /** ENT-AUTH-F1 裁定9: 承認する人と申請者のどちらかが冷却の間なら承認しない。 */
    @Test
    void approveDisposal_coolingActor_throws403BeforeApproving() {
        DocumentDisposalRequest req = new DocumentDisposalRequest();
        req.setId(201L);
        req.setDocumentId(5L);
        req.setStatus("PENDING");
        req.setRequestedBy(2L);
        when(documentDisposalRequestMapper.selectById(201L)).thenReturn(req);
        Document doc = new Document();
        doc.setId(5L);
        doc.setTenantId("default");
        doc.setDocumentType("CONTRACT");
        when(documentMapper.selectOne(any())).thenReturn(doc);
        com.ses.service.security.SensitiveActorPolicy cooling = mock(com.ses.service.security.SensitiveActorPolicy.class);
        doThrow(com.ses.common.exception.BusinessException.of(403, "error.sensitiveActor.cooling")).when(cooling)
                .requireSettled(any(), any(Long[].class));
        sut.setSensitiveActorPolicy(cooling);

        var ex = assertThrows(BusinessException.class, () -> sut.approveDisposal(201L));
        assertEquals(403, ex.getCode());
        assertEquals("error.sensitiveActor.cooling", ex.getMessageKey());
        verify(cooling).requireSettled(1L, 2L);
    }

    @Test
    void computeRetentionUntil_undeterminedStartRule_returnsNull() {
        Document doc = new Document();
        doc.setId(30L);
        doc.setDocumentType("CONTRACT");

        DocumentType type = new DocumentType();
        type.setCode("CONTRACT");
        type.setRetentionYears(10);
        type.setRetentionStartRule("CLOSED_AT");
        when(documentTypeMapper.selectActiveByCode(anyString())).thenReturn(type);

        LocalDate result = sut.computeRetentionUntil(doc);

        assertNull(result, "CLOSED_AT起算日が未確定の場合はnullを返さなければならない");
    }

    /** #1470: 契約書（CLOSED_AT）はリンク先契約の終了日+保存年数が保存期限になる。 */
    @Test
    void computeRetentionUntil_closedAt_契約終了日から起算する() {
        Document doc = new Document();
        doc.setId(31L);
        doc.setTenantId("default");
        doc.setDocumentType("CONTRACT");
        doc.setTransactionDate(LocalDate.of(2026, 4, 1));

        DocumentType type = new DocumentType();
        type.setCode("CONTRACT");
        type.setRetentionYears(10);
        type.setRetentionStartRule("CLOSED_AT");
        when(documentTypeMapper.selectActiveByCode(anyString())).thenReturn(type);

        DocumentLink link = new DocumentLink();
        link.setDocumentId(31L);
        link.setTargetType("CONTRACT");
        link.setTargetId(7L);
        when(documentLinkMapper.selectByDocumentAndTargetForUpdate(31L, "CONTRACT")).thenReturn(link);
        com.ses.mapper.ContractMapper contractMapper = mock(com.ses.mapper.ContractMapper.class);
        com.ses.entity.Contract contract = new com.ses.entity.Contract();
        contract.setId(7L);
        contract.setTenantId("default");
        contract.setEndDate(LocalDate.of(2027, 3, 31));
        when(contractMapper.selectById(7L)).thenReturn(contract);
        org.springframework.test.util.ReflectionTestUtils.setField(sut, "contractMapper", contractMapper);

        assertEquals(LocalDate.of(2037, 3, 31), sut.computeRetentionUntil(doc));
    }

    /** #1471: 労働条件通知書のlinkはlocking readで読む（登録直後のsnapshotで見えない対策）。 */
    @Test
    void computeRetentionUntil_resignationDate_linkをlockingReadで読む() {
        Document doc = new Document();
        doc.setId(32L);
        doc.setTenantId("default");
        doc.setDocumentType("LABOR_CONDITION_NOTICE");

        DocumentType type = new DocumentType();
        type.setCode("LABOR_CONDITION_NOTICE");
        type.setRetentionYears(5);
        type.setRetentionStartRule("RESIGNATION_DATE");
        when(documentTypeMapper.selectActiveByCode(anyString())).thenReturn(type);

        DocumentLink link = new DocumentLink();
        link.setDocumentId(32L);
        link.setTargetType("ENGINEER");
        link.setTargetId(11L);
        when(documentLinkMapper.selectByDocumentAndTargetForUpdate(32L, "ENGINEER")).thenReturn(link);
        com.ses.mapper.EngineerMapper engineerMapper = mock(com.ses.mapper.EngineerMapper.class);
        com.ses.entity.Engineer engineer = new com.ses.entity.Engineer();
        engineer.setId(11L);
        engineer.setTenantId("default");
        engineer.setResignedAt(LocalDate.of(2026, 12, 25));
        when(engineerMapper.selectById(11L)).thenReturn(engineer);
        org.springframework.test.util.ReflectionTestUtils.setField(
                sut, "engineerMapperForRetention", engineerMapper);

        assertEquals(LocalDate.of(2031, 12, 25), sut.computeRetentionUntil(doc));
        verify(documentLinkMapper).selectByDocumentAndTargetForUpdate(32L, "ENGINEER");
        verify(documentLinkMapper, never()).selectOne(any());
    }

    @Test
    void verifyIntegrity_hashMismatch_returnsMismatchFinding() {
        Document document = new Document();
        document.setId(50L);
        document.setTenantId("default");
        when(documentMapper.selectOne(any())).thenReturn(document);
        DocumentVersion v = new DocumentVersion();
        v.setId(101L);
        v.setDocumentId(50L);
        v.setTenantId("default");
        v.setStorageKey("path/to/key.pdf");
        v.setSha256("0000000000000000000000000000000000000000000000000000000000000000");

        when(documentVersionMapper.findByTenantAndDocumentId("default", 50L)).thenReturn(List.of(v));
        when(documentStorage.open("path/to/key.pdf")).thenReturn(new ByteArrayInputStream("actual bytes".getBytes()));

        List<IntegrityFinding> findings = sut.verifyIntegrity(50L);

        assertEquals(1, findings.size());
        assertEquals("HASH_MISMATCH", findings.get(0).getFindingType());
        assertEquals(50L, findings.get(0).getDocumentId());
    }

    @Test
    void verifyIntegrity_storageMissing_returnsMissingFinding() {
        Document document = new Document();
        document.setId(51L);
        document.setTenantId("default");
        when(documentMapper.selectOne(any())).thenReturn(document);
        DocumentVersion v = new DocumentVersion();
        v.setId(102L);
        v.setDocumentId(51L);
        v.setTenantId("default");
        v.setStorageKey("path/missing.pdf");
        v.setSha256("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");

        when(documentVersionMapper.findByTenantAndDocumentId("default", 51L)).thenReturn(List.of(v));
        when(documentStorage.open("path/missing.pdf")).thenThrow(new RuntimeException("File not found"));

        List<IntegrityFinding> findings = sut.verifyIntegrity(51L);

        assertEquals(1, findings.size());
        assertEquals("STORAGE_MISSING", findings.get(0).getFindingType());
        assertEquals(51L, findings.get(0).getDocumentId());
    }

    @Test
    void verifyIntegrity_storage例外の秘密値をfindingへ含めない() {
        Document document = new Document();
        document.setId(52L);
        document.setTenantId("default");
        when(documentMapper.selectOne(any())).thenReturn(document);
        DocumentVersion v = new DocumentVersion();
        v.setId(502L);
        v.setDocumentId(52L);
        v.setTenantId("default");
        v.setStorageKey("documents/52/v1.pdf");
        v.setSha256("expected");
        when(documentVersionMapper.findByTenantAndDocumentId("default", 52L)).thenReturn(List.of(v));
        when(documentStorage.open("documents/52/v1.pdf"))
                .thenThrow(new IllegalStateException(
                        "secret-token=do-not-leak signedUrl=https://secret.example"));

        List<IntegrityFinding> findings = sut.verifyIntegrity(52L);

        assertEquals(1, findings.size());
        assertEquals("STORAGE_MISSING", findings.get(0).getFindingType());
        assertTrue(findings.get(0).getMessage().contains("IllegalStateException"));
        assertTrue(findings.get(0).getMessage().contains("versionId=502"));
        assertFalse(findings.get(0).getMessage().contains("secret-token"));
        assertFalse(findings.get(0).getMessage().contains("do-not-leak"));
        assertFalse(findings.get(0).getMessage().contains("signedUrl"));
        assertFalse(findings.get(0).getMessage().contains("secret.example"));
    }

    private void loginAsRole(String role) {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(99L);
        user.setUsername("sales");
        user.setRole(role);
        com.ses.config.LoginUser principal = new com.ses.config.LoginUser(
                user, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities()));
    }

    @Test
    void placeLegalHold_outOfScope_throws403AndDoesNotUpdate() {
        loginAsRole("営業");
        Document doc = new Document();
        doc.setId(70L);
        doc.setDocumentType("CONTRACT");
        doc.setLegalHoldFlag(0);
        doc.setVersion(1L);
        doc.setTenantId("default");
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(documentLinkMapper.selectList(any())).thenReturn(List.of());

        var ex = assertThrows(BusinessException.class, () -> sut.placeLegalHold(70L, true, "訴訟"));
        assertEquals(403, ex.getCode());
        verify(documentMapper, never()).update(any(), any());
    }

    @Test
    void requestDisposal_outOfScope_throws403AndDoesNotInsert() {
        loginAsRole("営業");
        Document doc = new Document();
        doc.setId(71L);
        doc.setDocumentType("CONTRACT");
        doc.setLegalHoldFlag(0);
        doc.setRetentionUntil(LocalDate.now().plusYears(1));
        doc.setStatus("CONFIRMED");
        doc.setTenantId("default");
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(documentLinkMapper.selectList(any())).thenReturn(List.of());

        var ex = assertThrows(BusinessException.class, () -> sut.requestDisposal(71L, "廃棄"));
        assertEquals(403, ex.getCode());
        verify(documentDisposalRequestMapper, never()).insert(any(DocumentDisposalRequest.class));
    }

    @Test
    void assertDocumentAccessAllowed_receiptDeniedForSales() {
        loginAsRole("営業");
        Document doc = new Document();
        doc.setId(80L);
        doc.setDocumentType("RECEIPT");
        DocumentLink engLink = new DocumentLink();
        engLink.setDocumentId(80L);
        engLink.setTargetType("ENGINEER");
        engLink.setTargetId(5L);
        when(documentLinkMapper.selectOne(any())).thenReturn(engLink);

        var ex = assertThrows(BusinessException.class, () -> sut.assertDocumentAccessAllowed(doc));
        assertEquals(403, ex.getCode());
    }

    @Test
    void assertDocumentAccessAllowed_lostIncidentLinkAllowsScopedManager() {
        loginAsRole("マネージャー");
        Document doc = new Document();
        doc.setId(81L);
        doc.setDocumentType("INTERNAL");
        DocumentLink incidentLink = new DocumentLink();
        incidentLink.setDocumentId(81L);
        incidentLink.setTargetType("ASSET_LOST_INCIDENT");
        incidentLink.setTargetId(7L);
        when(documentLinkMapper.selectList(any())).thenReturn(List.of(incidentLink));
        when(assetScopeService.isAccessibleByDocumentLink(81L, "マネージャー", 99L)).thenReturn(true);

        assertDoesNotThrow(() -> sut.assertDocumentAccessAllowed(doc));
    }

    @Test
    void applyDataScopeFilter_excludesReceiptForSales() {
        loginAsRole("営業");
        when(dataScopeService.isScoped()).thenReturn(false);

        LambdaQueryWrapper<Document> wrapper = new LambdaQueryWrapper<>();
        sut.applyDataScopeFilter(wrapper);

        String segment = wrapper.getSqlSegment();
        assertTrue(segment != null && segment.contains("document_type"),
                () -> "RECEIPT除外の document_type 条件が必要: " + segment);
    }

    /** #850: 取込原本の認可材料（resume-ingestionメニュー＋取込ジョブ）を配線する。 */
    private com.ses.mapper.ResumeIngestionMapper wireResumeIngestionAccess(
            String role, List<String> menuKeys, Long convertedEngineerId) {
        var menuCacheService = mock(com.ses.service.MenuCacheService.class);
        when(menuCacheService.getMenuKeysByRole(role)).thenReturn(menuKeys);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.MenuCacheService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(menuCacheService);
        org.springframework.test.util.ReflectionTestUtils.setField(sut, "menuCacheServiceProvider", provider);
        var resumeIngestionMapper = mock(com.ses.mapper.ResumeIngestionMapper.class);
        var ingestion = new com.ses.entity.ResumeIngestion();
        ingestion.setId(1L);
        ingestion.setTenantId("default");
        ingestion.setConvertedEngineerId(convertedEngineerId);
        lenient().when(resumeIngestionMapper.selectByIdForTenant(1L, "default")).thenReturn(ingestion);
        lenient().when(resumeIngestionMapper.selectList(any())).thenReturn(List.of(ingestion));
        org.springframework.test.util.ReflectionTestUtils.setField(
                sut, "resumeIngestionMapper", resumeIngestionMapper);
        return resumeIngestionMapper;
    }

    private Document resumeIngestionDocument() {
        Document doc = new Document();
        doc.setId(8L);
        doc.setDocumentType("RESUME_INGESTION");
        doc.setTenantId("default");
        DocumentLink link = new DocumentLink();
        link.setDocumentId(8L);
        link.setTargetType("RESUME_INGESTION");
        link.setTargetId(1L);
        link.setTenantId("default");
        when(documentLinkMapper.selectList(any())).thenReturn(List.of(link));
        return doc;
    }

    @Test
    void assertDocumentAccessAllowed_resumeIngestionAllowedForHrWithMenu() {
        loginAsRole("HR");
        wireResumeIngestionAccess("HR", List.of("document-archive", "resume-ingestion"), null);
        assertDoesNotThrow(() -> sut.assertDocumentAccessAllowed(resumeIngestionDocument()));
    }

    @Test
    void assertDocumentAccessAllowed_resumeIngestionDeniedForSales() {
        loginAsRole("営業");
        wireResumeIngestionAccess("営業", List.of("document-archive"), null);
        var ex = assertThrows(BusinessException.class,
                () -> sut.assertDocumentAccessAllowed(resumeIngestionDocument()));
        assertEquals(403, ex.getCode());
    }

    @Test
    void assertDocumentAccessAllowed_resumeIngestionDeniedWhenConvertedEngineerOutOfScope() {
        loginAsRole("HR");
        wireResumeIngestionAccess("HR", List.of("resume-ingestion"), 55L);
        doThrow(BusinessException.of(404, "error.scope.notFound"))
                .when(dataScopeService).assertAllowedEngineer(55L);
        var ex = assertThrows(BusinessException.class,
                () -> sut.assertDocumentAccessAllowed(resumeIngestionDocument()));
        assertEquals(403, ex.getCode());
    }

    @Test
    void applyDataScopeFilter_excludesResumeIngestionForSalesEvenWhenUnscoped() {
        loginAsRole("営業");
        wireResumeIngestionAccess("営業", List.of("document-archive"), null);
        when(dataScopeService.isScoped()).thenReturn(false);

        LambdaQueryWrapper<Document> wrapper = new LambdaQueryWrapper<>();
        sut.applyDataScopeFilter(wrapper);
        wrapper.getSqlSegment(); // paramNameValuePairsはSQL生成時に確定する

        assertTrue(wrapper.getParamNameValuePairs().values().toString().contains("RESUME_INGESTION"),
                () -> "営業の一覧から取込原本を除く条件が必要: " + wrapper.getSqlSegment()
                        + wrapper.getParamNameValuePairs());
    }

    @Test
    void applyDataScopeFilter_keepsResumeIngestionForScopedHrWithMenu() {
        loginAsRole("HR");
        wireResumeIngestionAccess("HR", List.of("resume-ingestion"), null);
        resumeIngestionDocument();
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedCustomerIds()).thenReturn(java.util.Set.of());
        when(dataScopeService.allowedEngineerIds()).thenReturn(java.util.Set.of());
        when(dataScopeService.allowedContractIds()).thenReturn(java.util.Set.of());
        when(dataScopeService.allowedProjectIds()).thenReturn(java.util.Set.of());
        when(dataScopeService.allowedProposalIds()).thenReturn(java.util.Set.of());

        LambdaQueryWrapper<Document> wrapper = new LambdaQueryWrapper<>();
        sut.applyDataScopeFilter(wrapper);
        wrapper.getSqlSegment(); // paramNameValuePairsはSQL生成時に確定する

        assertTrue(wrapper.getParamNameValuePairs().values().toString().contains("8"),
                () -> "詳細を開ける取込原本はscope絞り込み中も一覧に残るべき: "
                        + wrapper.getSqlSegment() + wrapper.getParamNameValuePairs());
    }

    @Test
    void searchDocuments_digitalInvoiceListIsRestrictedToCurrentLegalEntityForAdmin() {
        var resultPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<Document>(1, 20, 0);
        resultPage.setRecords(List.of());
        when(documentMapper.selectPage(any(), any())).thenReturn(resultPage);
        when(documentTypeMapper.selectList(any())).thenReturn(List.of());

        sut.searchDocuments(new DocumentSearchQuery());

        ArgumentCaptor<LambdaQueryWrapper<Document>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(documentMapper).selectPage(any(), wrapperCaptor.capture());
        LambdaQueryWrapper<Document> wrapper = wrapperCaptor.getValue();
        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("legal_entity_id"), () -> "法人境界条件が必要: " + sql);
        assertTrue(sql.contains("document_type"), () -> "電子インボイス種別条件が必要: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue("1"),
                () -> "現在法人IDが検索条件に必要: " + wrapper.getParamNameValuePairs());
    }

    @Test
    void getVersionStorageKey_returnsDbKey() {
        Document doc = new Document();
        doc.setId(1L);
        doc.setTenantId("default");
        when(documentMapper.selectOne(any())).thenReturn(doc);
        DocumentVersion v = new DocumentVersion();
        v.setStorageKey("real-db-key");
        when(documentVersionMapper.selectOne(any())).thenReturn(v);

        assertEquals("real-db-key", sut.getVersionStorageKey(1L, 1));
    }

    @Test
    void registerGenerated_digitalInvoiceWithForgedLegalEntity_rejectedBeforeLookup() {
        var request = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(2L)
                .direction("OUTGOING")
                .sourceType("GENERATED")
                .businessKey("DIGITAL:FORGED")
                .versionDiscriminator("1")
                .build();

        BusinessException error = assertThrows(BusinessException.class,
                () -> sut.registerGenerated(request, new ByteArrayInputStream(new byte[]{1})));

        assertEquals(403, error.getCode());
        assertEquals("LEGAL_ENTITY_CONTEXT_MISMATCH", error.getMessageKey());
        verifyNoInteractions(documentVersionMapper);
    }

    @Test
    void registerGenerated_digitalInvoiceIdempotencyCannotReuseOtherLegalEntityDocument() {
        DocumentVersion existingVersion = new DocumentVersion();
        existingVersion.setDocumentId(91L);
        Document foreign = digitalInvoiceDocument(91L, "2", "INVOICE_OUT");
        when(documentVersionMapper.findByIdempotencyKey(
                "default", "GENERATED", "DIGITAL:SAME", "1")).thenReturn(existingVersion);
        when(documentMapper.selectOne(any())).thenReturn(foreign);
        var request = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(1L)
                .direction("OUTGOING")
                .sourceType("GENERATED")
                .businessKey("DIGITAL:SAME")
                .versionDiscriminator("1")
                .build();

        BusinessException error = assertThrows(BusinessException.class,
                () -> sut.registerGenerated(request, new ByteArrayInputStream(new byte[]{1})));

        assertEquals(404, error.getCode());
    }

    @Test
    void registerGenerated_digitalInvoiceIdempotencyCannotReuseOtherDocumentType() {
        DocumentVersion existingVersion = new DocumentVersion();
        existingVersion.setDocumentId(911L);
        Document foreignType = digitalInvoiceDocument(911L, "1", "GENERAL");
        when(documentVersionMapper.findByIdempotencyKey(
                "default", "GENERATED", "DIGITAL:SAME-TYPE-COLLISION", "1")).thenReturn(existingVersion);
        when(documentMapper.selectOne(any())).thenReturn(foreignType);
        var request = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(1L)
                .direction("OUTGOING")
                .sourceType("GENERATED")
                .businessKey("DIGITAL:SAME-TYPE-COLLISION")
                .versionDiscriminator("1")
                .build();

        BusinessException error = assertThrows(BusinessException.class,
                () -> sut.registerGenerated(request, new ByteArrayInputStream(new byte[]{1})));

        assertEquals(409, error.getCode());
        verify(documentStorage, never()).put(anyString(), any(InputStream.class), anyBoolean());
    }

    @Test
    void digitalInvoiceDetailAndDownload_otherLegalEntityRejectedForAdmin() {
        when(documentMapper.selectOne(any())).thenReturn(digitalInvoiceDocument(92L, "2", "INVOICE_IN"));

        BusinessException detailError = assertThrows(BusinessException.class,
                () -> sut.getDocumentDetail(92L));
        BusinessException downloadError = assertThrows(BusinessException.class,
                () -> sut.download(92L, null));

        assertEquals(404, detailError.getCode());
        assertEquals(404, downloadError.getCode());
        verify(documentStorage, never()).open(anyString());
    }

    @Test
    void download_disposedDocument_returns410WithoutOpeningStorage() {
        Document disposed = digitalInvoiceDocument(96L, "1", "ORDER_RECEIVED");
        disposed.setStatus("DISPOSED");
        when(documentMapper.selectOne(any())).thenReturn(disposed);

        BusinessException error = assertThrows(BusinessException.class, () -> sut.download(96L, 1));
        BusinessException formError = assertThrows(BusinessException.class, () -> sut.downloadForForm(96L, 1));

        assertEquals(410, error.getCode());
        assertEquals(410, formError.getCode());
        verify(documentStorage, never()).open(anyString());
    }

    @Test
    void addVersion_digitalInvoiceOtherLegalEntityRejected() {
        when(documentMapper.selectOne(any())).thenReturn(digitalInvoiceDocument(93L, "2", "INVOICE_OUT"));
        var request = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(1L)
                .direction("OUTGOING")
                .sourceType("GENERATED")
                .build();

        BusinessException error = assertThrows(BusinessException.class,
                () -> sut.addVersion(93L, request, new ByteArrayInputStream(new byte[]{1})));

        assertEquals(404, error.getCode());
        verifyNoInteractions(documentVersionMapper);
    }

    @Test
    void addVersion_idempotencyCollisionWithOtherDocumentRejected() {
        when(documentMapper.selectOne(any())).thenReturn(digitalInvoiceDocument(94L, "1", "INVOICE_OUT"));
        DocumentVersion foreignVersion = new DocumentVersion();
        foreignVersion.setId(951L);
        foreignVersion.setDocumentId(95L);
        when(documentVersionMapper.findByIdempotencyKey(
                "default", "GENERATED", "DIGITAL:SAME", "1")).thenReturn(foreignVersion);
        var request = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(1L)
                .direction("OUTGOING")
                .sourceType("GENERATED")
                .businessKey("DIGITAL:SAME")
                .versionDiscriminator("1")
                .build();

        BusinessException error = assertThrows(BusinessException.class,
                () -> sut.addVersion(94L, request, new ByteArrayInputStream(new byte[]{1})));

        assertEquals(409, error.getCode());
        verify(documentStorage, never()).put(anyString(), any(InputStream.class), anyBoolean());
    }

    // ----------------------------------------------------------------
    // NF06 A1a raw CSV stage: scanner fail-closed と ingress総期限checkpoint
    // ----------------------------------------------------------------

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path importStageTempDir;

    @Test
    void stageImport_scannerExceptionFailsClosedBeforeAnyStorageWrite() throws Exception {
        StageFixture fixture = importStageFixture();
        when(fileScanner.scan(any(), any())).thenThrow(new IllegalStateException("synthetic scanner outage"));

        BusinessException error = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), () -> { }));

        assertEquals(400, error.getCode());
        assertEquals("error.file.scanRejected", error.getMessageKey());
        verify(documentStorage, never()).put(anyString(), any(InputStream.class), anyBoolean());
        verify(documentStorage, never()).promote(anyString());
    }

    @Test
    void stageImport_infectedOrUnavailableScanFailsClosedBeforeAnyStorageWrite() throws Exception {
        StageFixture fixture = importStageFixture();
        when(fileScanner.scan(any(), any())).thenReturn(FileScanResult.infected("synthetic-signature"),
                FileScanResult.unavailable("synthetic-unavailable"));

        BusinessException infected = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), () -> { }));
        BusinessException unavailable = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), () -> { }));

        assertEquals("error.file.scanRejected", infected.getMessageKey());
        assertEquals("error.file.scanRejected", unavailable.getMessageKey());
        verify(documentStorage, never()).put(anyString(), any(InputStream.class), anyBoolean());
    }

    @Test
    void stageImport_scannerReturningAfterDeadlineIsNotStoredEvenWhenClean() throws Exception {
        StageFixture fixture = importStageFixture();
        java.util.concurrent.atomic.AtomicBoolean expired = new java.util.concurrent.atomic.AtomicBoolean();
        when(fileScanner.scan(any(), any())).thenAnswer(invocation -> {
            expired.set(true);
            return FileScanResult.clean("test");
        });

        BusinessException error = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), deadlineCheckpoint(expired)));

        assertEquals(503, error.getCode());
        assertEquals("error.import.uploadDeadlineExceeded", error.getMessageKey());
        verify(fileScanner).scan(any(), any());
        verify(documentStorage, never()).put(anyString(), any(InputStream.class), anyBoolean());
    }

    @Test
    void stageImport_deadlineAfterStoragePromoteDeletesOnlyTheOwnedObject() throws Exception {
        StageFixture fixture = importStageFixture();
        java.util.concurrent.atomic.AtomicBoolean expired = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(invocation -> {
            expired.set(true);
            return null;
        }).when(documentStorage).promote(anyString());

        BusinessException error = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), deadlineCheckpoint(expired)));

        assertEquals(503, error.getCode());
        ArgumentCaptor<String> putKey = ArgumentCaptor.forClass(String.class);
        verify(documentStorage).put(putKey.capture(), any(InputStream.class), eq(true));
        verify(documentStorage).deleteStrict(putKey.getValue());
        verify(documentStorage, never()).delete(anyString());
        verify(documentStorage, never()).open(anyString());
    }

    @Test
    void stageImport_nullDeadlineCheckpointIsRejectedBeforeScan() throws Exception {
        StageFixture fixture = importStageFixture();

        BusinessException error = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), null));

        assertEquals(400, error.getCode());
        verify(fileScanner, never()).scan(any(), any());
        verify(documentStorage, never()).put(anyString(), any(InputStream.class), anyBoolean());
    }

    @Test
    void stageImport_deadlineWhileStreamingToStorageDeletesTheOwnedPartialObject() throws Exception {
        StageFixture fixture = importStageFixture();
        java.util.concurrent.atomic.AtomicBoolean expired = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(invocation -> {
            expired.set(true);
            InputStream content = invocation.getArgument(1);
            content.read(new byte[16]);
            return null;
        }).when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());

        BusinessException error = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), deadlineCheckpoint(expired)));

        assertEquals(503, error.getCode());
        ArgumentCaptor<String> putKey = ArgumentCaptor.forClass(String.class);
        verify(documentStorage).put(putKey.capture(), any(InputStream.class), eq(true));
        verify(documentStorage).deleteStrict(putKey.getValue());
        verify(documentStorage, never()).promote(anyString());
    }

    @Test
    void stageImport_deadlineDuringStoredBytesVerificationDeletesTheOwnedObject() throws Exception {
        StageFixture fixture = importStageFixture();
        java.util.concurrent.atomic.AtomicBoolean expired = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<byte[]> stored = new java.util.concurrent.atomic.AtomicReference<>();
        doAnswer(invocation -> {
            stored.set(((InputStream) invocation.getArgument(1)).readAllBytes());
            return null;
        }).when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());
        when(documentStorage.open(anyString())).thenAnswer(invocation -> {
            expired.set(true);
            return new ByteArrayInputStream(stored.get());
        });

        BusinessException error = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), deadlineCheckpoint(expired)));

        assertEquals(503, error.getCode());
        ArgumentCaptor<String> putKey = ArgumentCaptor.forClass(String.class);
        verify(documentStorage).put(putKey.capture(), any(InputStream.class), eq(true));
        verify(documentStorage).open(putKey.getValue());
        verify(documentStorage).deleteStrict(putKey.getValue());
    }

    @Test
    void stageImport_compensationDeleteFailureIsSuppressedUnderTheOriginalFailure() throws Exception {
        StageFixture fixture = importStageFixture();
        java.util.concurrent.atomic.AtomicBoolean expired = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(invocation -> {
            expired.set(true);
            return null;
        }).when(documentStorage).promote(anyString());
        doThrow(new IllegalStateException("synthetic storage delete outage")).when(documentStorage).deleteStrict(anyString());

        BusinessException error = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), deadlineCheckpoint(expired)));

        assertEquals(503, error.getCode());
        assertEquals("error.import.uploadDeadlineExceeded", error.getMessageKey());
        assertEquals(1, error.getSuppressed().length);
        BusinessException cleanup = assertInstanceOf(BusinessException.class, error.getSuppressed()[0]);
        assertEquals("error.import.storageCleanupFailed", cleanup.getMessageKey());
        // N6-2: 取込側が照合台帳へ記録できるよう、原因にstorage keyとoperation IDの印を付ける。
        ImportStageCleanupFailure marker = ImportStageCleanupFailure.find(error).orElseThrow();
        ArgumentCaptor<String> putKey = ArgumentCaptor.forClass(String.class);
        verify(documentStorage).put(putKey.capture(), any(InputStream.class), eq(true));
        assertEquals(putKey.getValue(), marker.storageKey());
        assertNotNull(marker.operationId());
        verify(documentStorage, never()).delete(anyString());
    }

    @Test
    void discardImportStage_strictDeleteFailureIsReportedInsteadOfSwallowed() throws Exception {
        java.io.IOException outage = new java.io.IOException("synthetic strict delete outage");
        doThrow(outage).when(documentStorage).deleteStrict("0123456789abcdef0123456789abcdef/key");
        Document document = new Document();
        document.setDocumentType("IMPORT");
        DocumentVersion version = new DocumentVersion();
        version.setStorageKey("0123456789abcdef0123456789abcdef/key");
        StagedImportDocument staged = new StagedImportDocument(document, version,
                "0123456789abcdef0123456789abcdef/key", "op-n6-2");

        BusinessException error = assertThrows(BusinessException.class, () -> sut.discardImportStage(staged));

        assertEquals(500, error.getCode());
        assertEquals("error.import.storageCleanupFailed", error.getMessageKey());
        ImportStageCleanupFailure marker = ImportStageCleanupFailure.find(error).orElseThrow();
        assertEquals("0123456789abcdef0123456789abcdef/key", marker.storageKey());
        assertEquals("op-n6-2", marker.operationId());
        assertSame(outage, marker.getCause());
        verify(documentStorage, never()).delete(anyString());
    }

    @Test
    void stageImport_unreadableServerTempFileIsServerErrorNotClientError() throws Exception {
        StageFixture fixture = importStageFixture();
        java.nio.file.Files.delete(fixture.file());

        BusinessException error = assertThrows(BusinessException.class, () -> sut.stageReceivedForImport(
                fixture.request(), fixture.file(), fixture.size(), fixture.sha256(), () -> { }));

        assertEquals(500, error.getCode());
        assertEquals("error.import.tempStorageFailed", error.getMessageKey());
        verify(fileScanner, never()).scan(any(), any());
        verify(documentStorage, never()).put(anyString(), any(InputStream.class), anyBoolean());
    }

    private static Runnable deadlineCheckpoint(java.util.concurrent.atomic.AtomicBoolean expired) {
        return () -> {
            if (expired.get()) throw BusinessException.of(503, "error.import.uploadDeadlineExceeded");
        };
    }

    private StageFixture importStageFixture() throws Exception {
        byte[] csv = "externalKey,companyName\nC-SYN-1,Synthetic Company\n".getBytes(StandardCharsets.UTF_8);
        java.nio.file.Path file = java.nio.file.Files.write(importStageTempDir.resolve("import-raw-unit.csv"), csv);
        String sha256 = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(csv));
        DocumentType importType = new DocumentType();
        importType.setCode("IMPORT");
        importType.setDirection("INCOMING");
        importType.setRetentionYears(7);
        importType.setRetentionStartRule("CREATED_AT");
        lenient().when(documentTypeMapper.selectActiveByCode("IMPORT")).thenReturn(importType);
        DocumentRegisterRequest request = DocumentRegisterRequest.builder()
                .tenantId("default").legalEntityId(1L)
                .documentType("IMPORT").title("CSV import")
                .direction("INCOMING").sourceType("RECEIVED")
                .originalName("upload.csv").contentType("text/csv")
                .createdBy(1L).build();
        return new StageFixture(request, file, csv.length, sha256);
    }

    private record StageFixture(DocumentRegisterRequest request, java.nio.file.Path file, long size, String sha256) { }

    private Document digitalInvoiceDocument(Long id, String legalEntityId, String type) {
        Document document = new Document();
        document.setId(id);
        document.setTenantId("default");
        document.setLegalEntityId(legalEntityId);
        document.setDocumentType(type);
        document.setStatus("DRAFT");
        return document;
    }

    // ---- #310 取引先名snapshotの自動補完と既存文書の名称解決 ----

    private com.ses.mapper.CustomerMapper wireCustomerMapper() {
        var customerMapper = mock(com.ses.mapper.CustomerMapper.class);
        org.springframework.test.util.ReflectionTestUtils.setField(sut, "customerMapper", customerMapper);
        return customerMapper;
    }

    @Test
    void registerGenerated_snapshot未指定でも取引先IDから顧客名を補完する() {
        var customerMapper = wireCustomerMapper();
        var customer = new com.ses.entity.Customer();
        customer.setId(4L);
        customer.setCompanyName("架空青葉商事株式会社");
        when(customerMapper.selectByIdForTenant(4L, "default")).thenReturn(customer);
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        doNothing().when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());
        doNothing().when(documentStorage).promote(anyString());
        when(documentMapper.insert(any(Document.class))).thenAnswer(inv -> {
            ((Document) inv.getArgument(0)).setId(10L);
            return 1;
        });
        when(documentVersionMapper.insert(any(DocumentVersion.class))).thenReturn(1);
        when(documentAccessLogMapper.insert(any(DocumentAccessLog.class))).thenReturn(1);

        var req = DocumentRegisterRequest.builder()
                .documentType("CONTRACT")
                .sourceType("GENERATED")
                .businessKey("CONTRACT:310")
                .versionDiscriminator("v1")
                .direction("OUTGOING")
                .counterpartyType("CUSTOMER")
                .counterpartyId(4L)
                .originalName("contract.pdf")
                .build();
        sut.registerGenerated(req, new ByteArrayInputStream("pdf".getBytes()));

        ArgumentCaptor<Document> captor = ArgumentCaptor.forClass(Document.class);
        verify(documentMapper).insert(captor.capture());
        assertEquals("架空青葉商事株式会社", captor.getValue().getCounterpartyNameSnapshot());
    }

    @Test
    void registerGenerated_他tenantの顧客名は補完しない() {
        var customerMapper = wireCustomerMapper();
        // tenant不一致では selectByIdForTenant が null を返す（名称を漏らさない）
        when(customerMapper.selectByIdForTenant(4L, "default")).thenReturn(null);
        when(documentVersionMapper.findByIdempotencyKey(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        doNothing().when(documentStorage).put(anyString(), any(InputStream.class), anyBoolean());
        doNothing().when(documentStorage).promote(anyString());
        when(documentMapper.insert(any(Document.class))).thenAnswer(inv -> {
            ((Document) inv.getArgument(0)).setId(11L);
            return 1;
        });
        when(documentVersionMapper.insert(any(DocumentVersion.class))).thenReturn(1);
        when(documentAccessLogMapper.insert(any(DocumentAccessLog.class))).thenReturn(1);

        var req = DocumentRegisterRequest.builder()
                .documentType("QUOTATION")
                .sourceType("GENERATED")
                .businessKey("QUOTATION:310")
                .versionDiscriminator("v1")
                .direction("OUTGOING")
                .counterpartyType("CUSTOMER")
                .counterpartyId(4L)
                .originalName("quotation.pdf")
                .build();
        sut.registerGenerated(req, new ByteArrayInputStream("pdf".getBytes()));

        ArgumentCaptor<Document> captor = ArgumentCaptor.forClass(Document.class);
        verify(documentMapper).insert(captor.capture());
        assertNull(captor.getValue().getCounterpartyNameSnapshot());
    }

    @Test
    void searchDocuments_取引先名称検索はsnapshot空の既存文書も取引先IDで拾う() {
        var customerMapper = wireCustomerMapper();
        var bpCompanyMapper = mock(com.ses.mapper.BpCompanyMapper.class);
        org.springframework.test.util.ReflectionTestUtils.setField(sut, "bpCompanyMapper", bpCompanyMapper);
        var emptyPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<Document>(1, 20, 0);
        emptyPage.setRecords(List.of());
        when(documentMapper.selectPage(any(), any())).thenReturn(emptyPage);
        when(documentTypeMapper.selectList(any())).thenReturn(List.of());

        var query = new DocumentSearchQuery();
        query.setCounterpartyName("架空青葉");
        sut.searchDocuments(query);

        ArgumentCaptor<LambdaQueryWrapper> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(documentMapper).selectPage(any(), captor.capture());
        String sqlSegment = captor.getValue().getSqlSegment();
        assertTrue(sqlSegment.contains("counterparty_name_snapshot"), sqlSegment);
        // ID分岐は snapshot 空の文書だけ（snapshot有りは登録時点の名称で検索する）。
        assertTrue(sqlSegment.contains("counterparty_name_snapshot IS NULL"), sqlSegment);
        assertTrue(sqlSegment.contains("TRIM(counterparty_name_snapshot)"), sqlSegment);
        // 一致IDの全件取得＋IN並べではなく、tenant・論理削除込みのサブクエリで判定する。
        assertTrue(sqlSegment.contains("SELECT id FROM m_customer"), sqlSegment);
        assertTrue(sqlSegment.contains("SELECT id FROM m_bp_company"), sqlSegment);
        assertTrue(sqlSegment.contains("deleted_flag = 0"), sqlSegment);
        var params = captor.getValue().getParamNameValuePairs().values();
        assertTrue(params.contains("%架空青葉%"), "名称の部分一致条件が含まれること: " + params);
        assertTrue(params.contains("default"), "顧客サブクエリにtenant条件が含まれること: " + params);
        assertTrue(params.contains(1L), "BPサブクエリにlegacy tenant条件が含まれること: " + params);
        // 検索条件の組み立てで取引先を事前に引かないこと。
        verify(customerMapper, never()).selectList(any());
        verify(bpCompanyMapper, never()).selectList(any());
    }

    @Test
    void resolveCounterpartyNameSnapshots_snapshot空の文書だけを批量で解決する() {
        var customerMapper = wireCustomerMapper();
        var bpCompanyMapper = mock(com.ses.mapper.BpCompanyMapper.class);
        org.springframework.test.util.ReflectionTestUtils.setField(sut, "bpCompanyMapper", bpCompanyMapper);
        var customer = new com.ses.entity.Customer();
        customer.setId(4L);
        customer.setCompanyName("架空青葉商事株式会社");
        when(customerMapper.selectList(any())).thenReturn(List.of(customer));
        var bp = new com.ses.entity.BpCompany();
        bp.setId(7L);
        bp.setLegalName("架空BP株式会社");
        when(bpCompanyMapper.selectList(any())).thenReturn(List.of(bp));

        Document withSnapshot = new Document();
        withSnapshot.setId(1L);
        withSnapshot.setTenantId("default");
        withSnapshot.setCounterpartyType("CUSTOMER");
        withSnapshot.setCounterpartyId(4L);
        withSnapshot.setCounterpartyNameSnapshot("旧名称株式会社");
        Document customerDoc = new Document();
        customerDoc.setId(2L);
        customerDoc.setTenantId("default");
        customerDoc.setCounterpartyType("CUSTOMER");
        customerDoc.setCounterpartyId(4L);
        Document bpDoc = new Document();
        bpDoc.setId(3L);
        bpDoc.setTenantId("default");
        bpDoc.setCounterpartyType("BP");
        bpDoc.setCounterpartyId(7L);
        Document unknownDoc = new Document();
        unknownDoc.setId(4L);
        unknownDoc.setTenantId("default");
        unknownDoc.setCounterpartyType("CUSTOMER");
        unknownDoc.setCounterpartyId(99L);

        var names = sut.resolveCounterpartyNameSnapshots(
                List.of(withSnapshot, customerDoc, bpDoc, unknownDoc));

        assertEquals("旧名称株式会社", names.get(1L));
        assertEquals("架空青葉商事株式会社", names.get(2L));
        assertEquals("架空BP株式会社", names.get(3L));
        assertNull(names.get(4L));
        // 文書ごとではなく種別ごとに1回ずつ引く（N+1回避）。
        verify(customerMapper, times(1)).selectList(any());
        verify(bpCompanyMapper, times(1)).selectList(any());
        verify(customerMapper, never()).selectByIdForTenant(any(), any());
    }

    @Test
    void resolveCounterpartyNameSnapshot_snapshot空なら取引先IDから表示名を解決する() {
        var customerMapper = wireCustomerMapper();
        var customer = new com.ses.entity.Customer();
        customer.setCompanyName("架空青葉商事株式会社");
        when(customerMapper.selectByIdForTenant(4L, "default")).thenReturn(customer);

        Document doc = new Document();
        doc.setTenantId("default");
        doc.setCounterpartyType("CUSTOMER");
        doc.setCounterpartyId(4L);
        assertEquals("架空青葉商事株式会社", sut.resolveCounterpartyNameSnapshot(doc));

        // snapshot がある文書はそのまま（登録時点の名称を優先する）
        doc.setCounterpartyNameSnapshot("旧名称株式会社");
        assertEquals("旧名称株式会社", sut.resolveCounterpartyNameSnapshot(doc));
    }

    // ---- #312 文書詳細の業務リンク表示名 ----

    private void stubDocumentDetailWithContractLink(com.ses.entity.Contract contract) {
        Document doc = new Document();
        doc.setId(1L);
        doc.setTenantId("default");
        doc.setDocumentType("CONTRACT");
        doc.setStatus("CONFIRMED");
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(documentTypeMapper.selectOne(any())).thenReturn(null);
        when(documentVersionMapper.findByTenantAndDocumentId("default", 1L)).thenReturn(List.of());
        DocumentLink link = new DocumentLink();
        link.setId(9L);
        link.setDocumentId(1L);
        link.setTenantId("default");
        link.setTargetType("CONTRACT");
        link.setTargetId(302L);
        when(documentLinkMapper.selectList(any())).thenReturn(List.of(link));
        var contractMapper = mock(com.ses.mapper.ContractMapper.class);
        org.springframework.test.util.ReflectionTestUtils.setField(sut, "contractMapper", contractMapper);
        when(contractMapper.selectByIdForTenant(302L, "default")).thenReturn(contract);
    }

    @Test
    void getDocumentDetail_業務リンクは契約番号と対象画面URLで返す() {
        var contract = new com.ses.entity.Contract();
        contract.setId(302L);
        contract.setContractNo("C-202701-0106");
        stubDocumentDetailWithContractLink(contract);

        var detail = sut.getDocumentDetail(1L);

        assertEquals(1, detail.getLinks().size());
        assertEquals("C-202701-0106", detail.getLinks().get(0).getTargetName());
        assertEquals("/contract/detail/302", detail.getLinks().get(0).getTargetUrl());
    }

    @Test
    void getDocumentDetail_開けない画面へのリンクは付けず業務番号は残す() {
        var contract = new com.ses.entity.Contract();
        contract.setId(302L);
        contract.setContractNo("C-202701-0106");
        stubDocumentDetailWithContractLink(contract);
        var menus = mock(com.ses.service.security.MenuAccessService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(sut, "menuAccessService", menus);

        var denied = sut.getDocumentDetail(1L).getLinks().get(0);
        assertEquals("C-202701-0106", denied.getTargetName());
        assertNull(denied.getTargetUrl());

        when(menus.canCurrentUserOpenPath("/contract/detail/302")).thenReturn(true);
        assertEquals("/contract/detail/302", sut.getDocumentDetail(1L).getLinks().get(0).getTargetUrl());
    }

    @Test
    void getDocumentDetail_tenant不一致の契約番号は返さずリンクも付けない() {
        // selectByIdForTenant が null（他tenant・削除済み）なら業務番号を漏らさない
        stubDocumentDetailWithContractLink(null);

        var detail = sut.getDocumentDetail(1L);

        assertEquals(1, detail.getLinks().size());
        assertNull(detail.getLinks().get(0).getTargetName());
        assertNull(detail.getLinks().get(0).getTargetUrl());
    }

    @Test
    void getDocumentDetail_取込ジョブの業務リンクはジョブ番号で返し遷移先は付けない() {
        // #533: 取込センターCSV原本の紐付けは種別コードだけでなくジョブ番号（取込センターのジョブID）を出す
        Document doc = new Document();
        doc.setId(1L);
        doc.setTenantId("default");
        doc.setDocumentType("CONTRACT");
        doc.setStatus("CONFIRMED");
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(documentTypeMapper.selectOne(any())).thenReturn(null);
        when(documentVersionMapper.findByTenantAndDocumentId("default", 1L)).thenReturn(List.of());
        DocumentLink link = new DocumentLink();
        link.setId(9L);
        link.setDocumentId(1L);
        link.setTenantId("default");
        link.setTargetType("IMPORT_JOB");
        link.setTargetId(920331L);
        when(documentLinkMapper.selectList(any())).thenReturn(List.of(link));

        var detail = sut.getDocumentDetail(1L);

        assertEquals(1, detail.getLinks().size());
        assertEquals("IMPORT_JOB", detail.getLinks().get(0).getTargetType());
        assertEquals("#920331", detail.getLinks().get(0).getTargetName());
        assertNull(detail.getLinks().get(0).getTargetUrl());
    }

    /** #754: 一覧・詳細の文書種別名がマスタの日本語名ではなく表示言語で返ること。 */
    @Test
    void 文書種別名は表示言語で解決する() {
        var source = new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("messageSource", source);
        org.springframework.test.util.ReflectionTestUtils.setField(sut, "messageSourceProvider",
                beans.getBeanProvider(org.springframework.context.MessageSource.class));

        // 詳細: 月次管理レポート → zh-CN / ko
        Document doc = new Document();
        doc.setId(1L);
        doc.setTenantId("default");
        doc.setDocumentType("MANAGEMENT_REPORT");
        doc.setStatus("CONFIRMED");
        when(documentMapper.selectOne(any())).thenReturn(doc);
        DocumentType type = new DocumentType();
        type.setCode("MANAGEMENT_REPORT");
        type.setName("月次管理レポート");
        when(documentTypeMapper.selectOne(any())).thenReturn(type);
        when(documentVersionMapper.findByTenantAndDocumentId("default", 1L)).thenReturn(List.of());
        when(documentLinkMapper.selectList(any())).thenReturn(List.of());

        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.SIMPLIFIED_CHINESE);
        assertEquals("月度管理报告", sut.getDocumentDetail(1L).getDocumentTypeName());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.KOREAN);
        assertEquals("월간 관리 보고서", sut.getDocumentDetail(1L).getDocumentTypeName());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.JAPANESE);
        assertEquals("月次管理レポート", sut.getDocumentDetail(1L).getDocumentTypeName());

        // 一覧: 履歴・スキルシート取込原本 → en
        Document listed = new Document();
        listed.setId(2L);
        listed.setTenantId("default");
        listed.setDocumentType("RESUME_INGESTION");
        listed.setStatus("CONFIRMED");
        listed.setCounterpartyNameSnapshot("取引先");
        var page = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<Document>(1, 20, 1);
        page.setRecords(List.of(listed));
        when(documentMapper.selectPage(any(), any())).thenReturn(page);
        DocumentType resumeType = new DocumentType();
        resumeType.setCode("RESUME_INGESTION");
        resumeType.setName("履歴・スキルシート取込原本");
        when(documentTypeMapper.selectList(any())).thenReturn(List.of(resumeType));
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        var result = sut.searchDocuments(new DocumentSearchQuery());
        assertEquals(1, result.getRecords().size());
        assertEquals("Resume / Skill Sheet Ingestion Original",
                result.getRecords().get(0).getDocumentTypeName());
    }

    @Test
    void confirm_REPEATABLE_READ対策としてFOR_UPDATEで最新行を読む() {
        Document draft = new Document();
        draft.setId(10L);
        draft.setTenantId("default");
        draft.setDocumentType("ACCEPTANCE");
        draft.setStatus("DRAFT");
        draft.setTransactionDate(LocalDate.of(2026, 7, 31));
        draft.setVersion(0L);
        when(documentMapper.selectOne(any())).thenReturn(draft);
        when(documentMapper.update(isNull(), any())).thenReturn(1);

        sut.confirm(10L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<Document>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(documentMapper).selectOne(captor.capture());
        assertTrue(captor.getValue().getSqlSegment().contains("FOR UPDATE"),
                "confirmはRRの古いsnapshotを避けるためFOR UPDATEで読むこと");
    }

    @Test
    void getDocumentDetail_起算ルールと保存年数を返す() {
        Document doc = new Document();
        doc.setId(42L);
        doc.setTenantId("default");
        doc.setDocumentType("LABOR_CONDITION_NOTICE");
        doc.setStatus("CONFIRMED");
        doc.setRetentionUntil(null);
        when(documentMapper.selectOne(any())).thenReturn(doc);
        DocumentType type = new DocumentType();
        type.setCode("LABOR_CONDITION_NOTICE");
        type.setName("労働条件通知書");
        type.setRetentionStartRule("RESIGNATION_DATE");
        type.setRetentionYears(5);
        when(documentTypeMapper.selectOne(any())).thenReturn(type);
        when(documentVersionMapper.findByTenantAndDocumentId("default", 42L)).thenReturn(List.of());
        when(documentLinkMapper.selectList(any())).thenReturn(List.of());

        var detail = sut.getDocumentDetail(42L);
        assertEquals("RESIGNATION_DATE", detail.getRetentionStartRule());
        assertEquals(5, detail.getRetentionYears());
        assertNull(detail.getRetentionUntil());
    }
}
