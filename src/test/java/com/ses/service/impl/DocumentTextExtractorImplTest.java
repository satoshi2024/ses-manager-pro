package com.ses.service.impl;

import com.ses.config.UploadProperties;
import com.ses.service.FileStorageService;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ByteArrayResource;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class DocumentTextExtractorImplTest {

    @Mock
    private UploadProperties uploadProperties;

    @InjectMocks
    private DocumentTextExtractorImpl extractor;

    @Test
    void extract_fileNotFound_returnsEmpty() {
        when(uploadProperties.getBasePath()).thenReturn("target/missing");
        String text = extractor.extract("missing.pdf", "pdf");
        assertEquals("", text);
    }

    @Test
    void extract_readsXlsxFromPublishedDirectoryFallback(@TempDir Path tempDir) throws Exception {
        Path publishedDir = Files.createDirectories(tempDir.resolve("published"));
        Path xlsxFile = publishedDir.resolve("sample.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            var sheet = wb.createSheet("スキルシート");
            sheet.createRow(0).createCell(0).setCellValue("氏名: 山田 太郎");
            sheet.createRow(1).createCell(0).setCellValue("Java / Spring Boot 5年");
            try (var out = Files.newOutputStream(xlsxFile)) {
                wb.write(out);
            }
        }
        when(uploadProperties.getBasePath()).thenReturn(tempDir.toString());

        String text = extractor.extract("sample.xlsx", "xlsx");
        assertTrue(text.contains("山田 太郎"));
        assertTrue(text.contains("Spring Boot"));
    }

    @Test
    void extract_usesFileStorageServiceWhenPresent() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            wb.createSheet("経歴").createRow(0).createCell(0).setCellValue("氏名: 佐藤 花子");
            wb.write(bos);
        }
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.load("stored.xlsx")).thenReturn(new ByteArrayResource(bos.toByteArray()));
        extractor.setFileStorageService(storage);

        String text = extractor.extract("stored.xlsx", "xlsx");
        assertTrue(text.contains("佐藤 花子"));
    }

    @Test
    void extract_rejectsPathTraversal() {
        assertEquals("", extractor.extract("../secret.txt", "txt"));
    }

    /** #1446: パスワード付きPDFはNoClassDefFoundErrorでなく分かる文言の業務例外にする。 */
    @Test
    void extract_encryptedPdf_throwsPasswordProtected() {
        byte[] encrypted = ("%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\n"
                + "trailer<</Size 2/Root 1 0 R/Encrypt 2 0 R>>\n%%EOF")
                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.load("encrypted.pdf")).thenReturn(new ByteArrayResource(encrypted));
        extractor.setFileStorageService(storage);

        var e = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> extractor.extract("encrypted.pdf", "pdf"));
        assertEquals(400, e.getCode());
        assertEquals("error.ingestion.pdfPasswordProtected", e.getMessageKey());
        // 格子経路でも同じく明確に失敗させる（内部エラーにしない）
        var gridError = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> extractor.extractGrid("encrypted.pdf", "pdf"));
        assertEquals("error.ingestion.pdfPasswordProtected", gridError.getMessageKey());
    }

    @Test
    void isEncryptedPdf_detectsTrailerAndXrefStreamOnly() {
        assertTrue(DocumentTextExtractorImpl.isEncryptedPdf(
                "trailer<</Encrypt 2 0 R>>".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
        assertTrue(DocumentTextExtractorImpl.isEncryptedPdf(
                "<< /Type /XRef /Encrypt 2 0 R >>".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
        // 本文中の文字列や別キーでは誤判定しない
        assertFalse(DocumentTextExtractorImpl.isEncryptedPdf(
                "(text /Encrypt here) trailer<</Size 1>>".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
        assertFalse(DocumentTextExtractorImpl.isEncryptedPdf(
                "trailer<</EncryptXYZ 2 0 R>>".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
        assertFalse(DocumentTextExtractorImpl.isEncryptedPdf(new byte[0]));
        // 入れ子辞書: 内側の /XRef と外側の /Encrypt でも同じ辞書として数える。
        // 閉じていない外側辞書の中の印だけでは暗号化と判定しない。
        assertTrue(DocumentTextExtractorImpl.isEncryptedPdf(
                "<< /Encrypt << /Type /XRef >> >>"
                        .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
        assertFalse(DocumentTextExtractorImpl.isEncryptedPdf(
                "<< /XRef << /Encrypt 2 0 R >>"
                        .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
        assertFalse(DocumentTextExtractorImpl.isEncryptedPdf(
                "<< /Type /XRef /EncryptXYZ 2 0 R >>"
                        .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
    }

    /**
     * 壊れたPDF（閉じていない {@code <<} が大量）でも暗号化判定が二次方にならない。
     * 上限は flaky 回避のため緩く取る（旧実装は200KBで60秒超だった）。
     */
    @Test
    void isEncryptedPdf_manyUnclosedDicts_returnsQuickly() {
        byte[] unclosed = "<".repeat(200_000)
                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(10),
                () -> assertFalse(DocumentTextExtractorImpl.isEncryptedPdf(unclosed)));

        byte[] unclosedWithKeys = ("<< /Type /XRef /Encrypt 2 0 R" + "<<".repeat(100_000))
                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(10),
                () -> assertFalse(DocumentTextExtractorImpl.isEncryptedPdf(unclosedWithKeys)));

        // 深く入れ子になった閉じた辞書でも辞書文字列の再走査で二次方にならない。
        byte[] nested = ("<<".repeat(50_000) + "/Type /XRef /Encrypt 2 0 R"
                + ">>".repeat(50_000))
                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(10),
                () -> assertTrue(DocumentTextExtractorImpl.isEncryptedPdf(nested)));
    }

    @Test
    void extract_plainPdf_stillExtractsText() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        com.lowagie.text.Document document = new com.lowagie.text.Document();
        com.lowagie.text.pdf.PdfWriter.getInstance(document, bos);
        document.open();
        document.add(new com.lowagie.text.Paragraph("Hello Skill Sheet"));
        document.close();
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.load("plain.pdf")).thenReturn(new ByteArrayResource(bos.toByteArray()));
        extractor.setFileStorageService(storage);
        assertTrue(extractor.extract("plain.pdf", "pdf").contains("Hello Skill Sheet"));
    }
}
