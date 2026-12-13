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
        version.setSha256("sha256-dummy-hash");
        version.setScanStatus("CLEAN");

        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(documentVersionMapper.findByTenantAndDocumentId("default", 100L)).thenReturn(List.of(version));
        when(documentStorage.open("key-100")).thenReturn(new ByteArrayInputStream("PDF content".getBytes()));
        org.mockito.Mockito.doNothing().when(documentService).applyDataScopeFilter(any());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportTaxZip(new DocumentSearchQuery(), baos);

        byte[] zipBytes = baos.toByteArray();
        assertTrue(zipBytes.length > 0);

        // ZIP解凍検証
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes));
        ZipEntry entry1 = zis.getNextEntry();
        assertNotNull(entry1);
        assertEquals("manifest.csv", entry1.getName());

        String manifestContent = new String(zis.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(manifestContent.contains("document_id,version_no,document_type"));
        assertTrue(manifestContent.contains("100"));
        assertTrue(manifestContent.contains("株式会社テスト顧客"));
        assertTrue(manifestContent.contains("MATCH"), "manifestContent に hash 検証結果 'MATCH' が含まれていません");

        ZipEntry entry2 = zis.getNextEntry();
        assertNotNull(entry2);
        assertEquals("files/100_v1_contract.pdf", entry2.getName());

        String fileContent = new String(zis.readAllBytes());
        assertEquals("PDF content", fileContent);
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
