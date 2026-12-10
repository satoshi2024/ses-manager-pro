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
}
