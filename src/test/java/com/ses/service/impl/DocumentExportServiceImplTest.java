package com.ses.service.impl;

import com.ses.dto.document.DocumentSearchQuery;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.storage.DocumentStorage;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Task B2 DocumentExportServiceImpl テスト。
 */
@ExtendWith(MockitoExtension.class)
@EnableDefaultTenantTestContext
class DocumentExportServiceImplTest {

    @Mock DocumentMapper documentMapper;
    @Mock DocumentVersionMapper documentVersionMapper;
    @Mock DocumentStorage documentStorage;
    @Mock com.ses.service.DocumentService documentService;

    @InjectMocks DocumentExportServiceImpl exportService;

    @org.junit.jupiter.api.BeforeEach
    void stubCounterpartyNameResolution() {
        // #310: manifestの取引先名は DocumentService 経由で批量解決する。mockではsnapshotをそのまま返す。
        org.mockito.Mockito.lenient().when(documentService.resolveCounterpartyNameSnapshots(any()))
                .thenAnswer(inv -> {
                    java.util.Map<Long, String> names = new java.util.HashMap<>();
                    for (Document doc : (java.util.Collection<Document>) inv.getArgument(0)) {
                        names.put(doc.getId(), doc.getCounterpartyNameSnapshot());
                    }
                    return names;
                });
    }

    @Test
    void exportTaxZip_createsZipWithManifestAndFiles() throws Exception {
        Document doc = new Document();
        doc.setId(100L);
        doc.setDocumentType("CONTRACT");
        doc.setDocumentNo("CNT-2026-001");
        doc.setTitle("システム開発委託契約書");
        doc.setCounterpartyNameSnapshot("株式会社テスト顧客");
        doc.setTransactionDate(LocalDate.of(2026, 4, 1));
        doc.setAmount(new BigDecimal("1500000"));
        doc.setDirection("OUTGOING");

        DocumentVersion version = new DocumentVersion();
        version.setDocumentId(100L);
        version.setVersionNo(1);
        version.setStorageKey("key-100");
        version.setOriginalName("contract.pdf");
        version.setSha256(sha256Hex("PDF content".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        version.setScanStatus("CLEAN");

        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 100L)).thenReturn(List.of(version));
        when(documentStorage.open("key-100")).thenReturn(new ByteArrayInputStream("PDF content".getBytes()));
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        byte[] zipBytes = baos.toByteArray();
        assertTrue(zipBytes.length > 0);

        // ZIP解凍検証（#1014: 実ファイルを先に書き、判定結果を集めた manifest.csv が最後）
        java.util.Map<String, byte[]> entries = unzip(zipBytes);
        assertEquals(java.util.Set.of("files/100_v1_contract.pdf", "manifest.csv"), entries.keySet());
        assertEquals("PDF content", new String(entries.get("files/100_v1_contract.pdf")));

        String manifestContent = new String(entries.get("manifest.csv"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifestContent.contains("document_id,version_no,document_type"));
        assertTrue(manifestContent.contains("100"));
        assertTrue(manifestContent.contains("株式会社テスト顧客"));
        // 実際にハッシュを比べて一致した時だけ MATCH（#1014）
        assertTrue(manifestContent.contains(",MATCH,100_v1_contract.pdf"),
                "manifestContent に hash 検証結果 'MATCH' が含まれていません: " + manifestContent);
    }

    @Test
    void exportTaxZip_nonCleanVersion_manifestSkippedAndNoBinary() throws Exception {
        Document doc = new Document();
        doc.setId(200L);
        doc.setDocumentType("CONTRACT");
        doc.setDocumentNo("CNT-200");
        doc.setTitle("未スキャン文書");

        DocumentVersion dirty = new DocumentVersion();
        dirty.setDocumentId(200L);
        dirty.setVersionNo(1);
        dirty.setStorageKey("key-dirty");
        dirty.setOriginalName("dirty.pdf");
        dirty.setSha256("sha-dirty");
        dirty.setScanStatus("PENDING");

        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 200L)).thenReturn(List.of(dirty));
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(baos.toByteArray()));
        ZipEntry manifest = zis.getNextEntry();
        assertNotNull(manifest);
        assertEquals("manifest.csv", manifest.getName());
        String manifestContent = new String(zis.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifestContent.contains("SKIPPED"));
        assertFalse(manifestContent.contains("MATCH"));

        assertNull(zis.getNextEntry(), "非CLEAN版のバイナリは ZIP に含めない");
        org.mockito.Mockito.verify(documentStorage, org.mockito.Mockito.never()).open(any());
    }

    // #1014: 廃棄済文書は実体を入れず、manifest は DISPOSED（MATCHにしない）。
    @Test
    void exportTaxZip_廃棄済文書は実体なしでmanifestがDISPOSED() throws Exception {
        Document doc = document(1L, "DISPOSED");
        DocumentVersion version = version(1L, "key-1", "issuer-logo-1.png",
                sha256Hex("logo".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "CLEAN");
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 1L)).thenReturn(List.of(version));
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        java.util.Map<String, byte[]> entries = unzip(baos.toByteArray());
        assertEquals(java.util.Set.of("manifest.csv"), entries.keySet(),
                "廃棄済文書の0バイト実体をZIPに入れない");
        String manifest = new String(entries.get("manifest.csv"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifest.contains(",DISPOSED,\n"), manifest);
        assertFalse(manifest.contains("MATCH"), manifest);
        // 実体が残っていても開かない（廃棄済の内容を出さない）
        org.mockito.Mockito.verify(documentStorage, org.mockito.Mockito.never()).open(any());
    }

    // #1014: 読めない実体（消失・破損）は0バイトで入れず UNREADABLE。
    @Test
    void exportTaxZip_読めない実体はUNREADABLEで実体なし() throws Exception {
        Document doc = document(2L, "CONFIRMED");
        DocumentVersion version = version(2L, "key-missing", "contract.pdf",
                sha256Hex("x".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "CLEAN");
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 2L)).thenReturn(List.of(version));
        when(documentStorage.open("key-missing"))
                .thenThrow(new IllegalStateException("gone"));
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        java.util.Map<String, byte[]> entries = unzip(baos.toByteArray());
        assertEquals(java.util.Set.of("manifest.csv"), entries.keySet());
        String manifest = new String(entries.get("manifest.csv"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifest.contains(",UNREADABLE,\n"), manifest);
        assertFalse(manifest.contains("MATCH"), manifest);
    }

    // #1014: 読取途中で失敗しても部分的な実体を入れず UNREADABLE。
    @Test
    void exportTaxZip_読取途中失敗はUNREADABLEで実体なし() throws Exception {
        Document doc = document(6L, "CONFIRMED");
        DocumentVersion version = version(6L, "key-6", "contract.pdf",
                sha256Hex("x".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "CLEAN");
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 6L)).thenReturn(List.of(version));
        when(documentStorage.open("key-6")).thenReturn(new java.io.InputStream() {
            @Override
            public int read() throws java.io.IOException {
                throw new java.io.IOException("broken");
            }
        });
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        java.util.Map<String, byte[]> entries = unzip(baos.toByteArray());
        assertEquals(java.util.Set.of("manifest.csv"), entries.keySet());
        String manifest = new String(entries.get("manifest.csv"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifest.contains(",UNREADABLE,\n"), manifest);
    }

    // #1014: storageKey欠落も UNREADABLE（CLEANだけでMATCHにしない）。
    @Test
    void exportTaxZip_storageKey欠落はUNREADABLE() throws Exception {
        Document doc = document(3L, "CONFIRMED");
        DocumentVersion version = version(3L, null, "contract.pdf",
                sha256Hex("x".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "CLEAN");
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 3L)).thenReturn(List.of(version));
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        java.util.Map<String, byte[]> entries = unzip(baos.toByteArray());
        assertEquals(java.util.Set.of("manifest.csv"), entries.keySet());
        String manifest = new String(entries.get("manifest.csv"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifest.contains(",UNREADABLE,\n"), manifest);
    }

    // #1014: 内容が記録ハッシュと違う場合は MISMATCH。実体は入れて税務側で確認できるようにする。
    @Test
    void exportTaxZip_ハッシュ不一致はMISMATCHで実体あり() throws Exception {
        Document doc = document(4L, "CONFIRMED");
        DocumentVersion version = version(4L, "key-4", "contract.pdf",
                sha256Hex("original".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "CLEAN");
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 4L)).thenReturn(List.of(version));
        when(documentStorage.open("key-4")).thenReturn(new ByteArrayInputStream(
                "tampered".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        java.util.Map<String, byte[]> entries = unzip(baos.toByteArray());
        assertEquals("tampered", new String(entries.get("files/4_v1_contract.pdf"),
                java.nio.charset.StandardCharsets.UTF_8));
        String manifest = new String(entries.get("manifest.csv"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifest.contains(",MISMATCH,4_v1_contract.pdf"), manifest);
    }

    // #1014: 正当に0バイトのファイルは、空ハッシュと一致すれば MATCH で0バイト実体が入る。
    @Test
    void exportTaxZip_正当な0バイトはMATCH() throws Exception {
        Document doc = document(5L, "CONFIRMED");
        DocumentVersion version = version(5L, "key-5", "empty.txt", sha256Hex(new byte[0]), "CLEAN");
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 5L)).thenReturn(List.of(version));
        when(documentStorage.open("key-5")).thenReturn(new ByteArrayInputStream(new byte[0]));
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        java.util.Map<String, byte[]> entries = unzip(baos.toByteArray());
        assertEquals(0, entries.get("files/5_v1_empty.txt").length);
        String manifest = new String(entries.get("manifest.csv"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifest.contains(",MATCH,5_v1_empty.txt"), manifest);
    }

    // #1227: 法定帳票4種・待遇まわりは営業/マネージャー/未知roleの税務ZIPへ
    // 実体もmanifest行も出さない（SQL除外が効かない場合の二重防御も含めて検証）。
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"営業", "マネージャー", "要員", "未知role"})
    void exportTaxZip_管理者HR以外は法定帳票と待遇文書を含めない(String role) throws Exception {
        loginAs(role);
        try {
            List<Document> docs = new java.util.ArrayList<>();
            long id = 10L;
            for (String type : List.of("DISPATCH_LEDGER", "DISPATCH_NOTICE",
                    "EMPLOYMENT_CONDITIONS_STATEMENT", "INDIVIDUAL_CONTRACT",
                    "HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT",
                    "LABOR_AGREEMENT", "CLIENT_TREATMENT_INFO", "TREATMENT_EXPLANATION_MATERIAL")) {
                Document doc = document(id, "CONFIRMED");
                doc.setDocumentType(type);
                doc.setTitle("制限文書" + id);
                docs.add(doc);
                // mapperが返してしまっても開かれないこと（lenient: 呼ばれないのが正）
                org.mockito.Mockito.lenient()
                        .when(documentVersionMapper.findByTenantAndDocumentId("default", id))
                        .thenReturn(List.of(version(id, "key-" + id,
                                type + "-2-FULL.pdf", sha256Hex(new byte[0]), "CLEAN")));
                id++;
            }
            Document contract = document(99L, "CONFIRMED");
            docs.add(contract);
            when(documentMapper.selectList(any())).thenReturn(docs);
            when(documentVersionMapper.findByTenantAndDocumentId("default", 99L))
                    .thenReturn(List.of(version(99L, "key-99", "contract.pdf",
                            sha256Hex("c".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "CLEAN")));
            when(documentStorage.open("key-99")).thenReturn(
                    new ByteArrayInputStream("c".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

            // 種別を明示検索しても同じ（母集団除外で空になる）
            DocumentSearchQuery query = new DocumentSearchQuery();
            query.setDocumentType("DISPATCH_LEDGER");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            exportService.exportTaxZip(query, baos);

            java.util.Map<String, byte[]> entries = unzip(baos.toByteArray());
            assertEquals(java.util.Set.of("files/99_v1_contract.pdf", "manifest.csv"),
                    entries.keySet(), role + " のZIPに制限文書の実体が入らないこと");
            String manifest = new String(entries.get("manifest.csv"),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertFalse(manifest.contains("DISPATCH_LEDGER"), manifest);
            assertFalse(manifest.contains("FULL"), manifest);
            assertFalse(manifest.contains("制限文書"), manifest);
            org.mockito.Mockito.verify(documentStorage, org.mockito.Mockito.never())
                    .open(org.mockito.ArgumentMatchers.argThat(
                            key -> key != null && !key.equals("key-99")));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    // #1227: 管理者・HRは従来どおり法定帳票もZIPに含める（緩めも締め過ぎもしない）。
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"管理者", "HR"})
    void exportTaxZip_管理者HRは法定帳票を含める(String role) throws Exception {
        loginAs(role);
        try {
            Document ledger = document(52L, "CONFIRMED");
            ledger.setDocumentType("DISPATCH_LEDGER");
            when(documentMapper.selectList(any())).thenReturn(List.of(ledger));
            when(documentVersionMapper.findByTenantAndDocumentId("default", 52L))
                    .thenReturn(List.of(version(52L, "key-52", "DISPATCH_LEDGER-2-FULL.pdf",
                            sha256Hex("L".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "CLEAN")));
            when(documentStorage.open("key-52")).thenReturn(
                    new ByteArrayInputStream("L".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            exportService.exportTaxZip(new DocumentSearchQuery(), baos);

            java.util.Map<String, byte[]> entries = unzip(baos.toByteArray());
            assertTrue(entries.containsKey("files/52_v1_DISPATCH_LEDGER-2-FULL.pdf"),
                    entries.keySet().toString());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private void loginAs(String role) {
        var authorities = List.of(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role));
        org.springframework.security.core.context.SecurityContextHolder.getContext()
                .setAuthentication(new org.springframework.security.authentication
                        .UsernamePasswordAuthenticationToken("user", null, authorities));
    }

    private Document document(Long id, String status) {
        Document doc = new Document();
        doc.setId(id);
        doc.setDocumentType("CONTRACT");
        doc.setDocumentNo("CNT-" + id);
        doc.setTitle("文書" + id);
        doc.setStatus(status);
        doc.setTransactionDate(LocalDate.of(2026, 12, 1));
        return doc;
    }

    private DocumentVersion version(Long documentId, String storageKey, String originalName,
                                    String sha256, String scanStatus) {
        DocumentVersion version = new DocumentVersion();
        version.setDocumentId(documentId);
        version.setVersionNo(1);
        version.setStorageKey(storageKey);
        version.setOriginalName(originalName);
        version.setSha256(sha256);
        version.setScanStatus(scanStatus);
        return version;
    }

    private static String sha256Hex(byte[] content) throws Exception {
        return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static java.util.Map<String, byte[]> unzip(byte[] zipBytes) throws Exception {
        java.util.Map<String, byte[]> entries = new java.util.LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            for (ZipEntry entry; (entry = zis.getNextEntry()) != null; ) {
                entries.put(entry.getName(), zis.readAllBytes());
            }
        }
        return entries;
    }

    /** #1889: 受け取る側の切断は失敗として記録せず、切断と分かる形で返す。それ以外の失敗は今までどおり。 */
    @Test
    void exportTaxZip_出力中の切断はZIP作成の失敗として扱わない() {
        when(documentMapper.selectList(any())).thenReturn(List.of());
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(DocumentExportServiceImpl.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logs =
                new ch.qos.logback.core.read.ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            java.io.UncheckedIOException disconnected = assertThrows(java.io.UncheckedIOException.class,
                    () -> exportService.exportTaxZip(new DocumentSearchQuery(), failing(
                            new org.springframework.web.context.request.async.AsyncRequestNotUsableException(
                                    "ServletOutputStream failed to write", new java.io.IOException("Broken pipe")))));
            org.junit.jupiter.api.Assertions.assertTrue(
                    com.ses.common.util.ClientDisconnects.isClientDisconnect(disconnected));
            assertEquals(0, logs.list.size());

            com.ses.common.exception.BusinessException failed = assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> exportService.exportTaxZip(new DocumentSearchQuery(), failing(new java.io.IOException("disk"))));
            assertEquals("error.export.zipFailed", failed.getMessageKey());
            assertEquals(1, logs.list.size());
        } finally {
            logger.detachAppender(logs);
        }
    }

    private static java.io.OutputStream failing(java.io.IOException error) {
        return new java.io.OutputStream() {
            @Override
            public void write(int b) throws java.io.IOException {
                throw error;
            }
        };
    }

    @Test
    void exportTaxZip_exceedsLimit_throwsBusinessException() {
        List<Document> list = java.util.Collections.nCopies(10001, new Document());
        when(documentMapper.selectList(any())).thenReturn(list);
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        com.ses.common.exception.BusinessException ex = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> exportService.exportTaxZip(new DocumentSearchQuery(), baos)
        );
        assertEquals("error.export.limitExceeded", ex.getMessageKey());
    }

    @Test
    void exportTaxZip_legalHold条件も一覧検索と同じく絞り込みに含める() {
        // #309: 画面の検索条件（法的ホールド含む）でそのまま出力できること
        when(documentMapper.selectList(any())).thenReturn(List.of());
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        DocumentSearchQuery query = new DocumentSearchQuery();
        query.setLegalHoldFlag(1);
        exportService.exportTaxZip(query, new ByteArrayOutputStream());

        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper> captor =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class);
        org.mockito.Mockito.verify(documentMapper).selectList(captor.capture());
        var config = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(config, "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, Document.class);
        String sqlSegment = captor.getValue().getSqlSegment();
        assertTrue(sqlSegment.contains("legal_hold_flag"),
                "legal_hold_flag の条件がクエリに含まれること: " + sqlSegment);
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(1),
                "legal_hold_flag=1 の値がクエリに含まれること: " + captor.getValue().getParamNameValuePairs());
    }
}
