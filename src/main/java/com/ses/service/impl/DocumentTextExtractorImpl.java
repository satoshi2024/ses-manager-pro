package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.common.exception.BusinessException;
import com.ses.config.UploadProperties;
import com.ses.service.DocumentTextExtractor;
import com.ses.service.FileStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * PDF/docx/xlsx ファイルからプレーンテキストを抽出するサービス実装。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentTextExtractorImpl implements DocumentTextExtractor {

    /** 抽出テキストの上限文字数（AIトークン超過防止） */
    private static final int MAX_CHARS = 60_000;

    private final UploadProperties uploadProperties;

    @Autowired(required = false)
    private FileStorageService fileStorageService;

    void setFileStorageService(FileStorageService fileStorageService) {
        this.fileStorageService = fileStorageService;
    }

    @Override
    public String extract(String storedFileName, String ext) {
        if (storedFileName == null || storedFileName.isBlank()
                || storedFileName.contains("/") || storedFileName.contains("\\") || storedFileName.contains("..")) {
            log.warn("不正な保存ファイル名のため抽出をスキップしました: {}", storedFileName);
            return "";
        }
        if (ext == null || ext.isBlank()) {
            log.warn("拡張子が不明のため抽出をスキップしました: fileName={}", storedFileName);
            return "";
        }

        try (InputStream is = openInputStream(storedFileName)) {
            if (is == null) {
                return "";
            }
            String normalizedExt = ext.trim().toLowerCase(Locale.ROOT);
            String text = switch (normalizedExt) {
                case "pdf" -> extractPdf(is);
                case "docx" -> extractDocx(is);
                case "xlsx" -> extractXlsx(is);
                case "txt", "eml" -> new String(is.readAllBytes(), StandardCharsets.UTF_8);
                default -> {
                    log.warn("未対応のファイル形式: {}", ext);
                    yield "";
                }
            };
            // 上限で切り詰め
            if (text != null && text.length() > MAX_CHARS) {
                log.info("テキストが上限を超えたため切り詰めます: fileName={}, chars={}", storedFileName, text.length());
                text = text.substring(0, MAX_CHARS);
            }
            return text != null ? text : "";
        } catch (Exception e) {
            log.error("テキスト抽出に失敗しました: fileName={}", storedFileName, e);
            return "";
        }
    }

    private InputStream openInputStream(String storedFileName) {
        if (fileStorageService != null) {
            try {
                Resource resource = fileStorageService.load(storedFileName);
                return resource == null ? null : resource.getInputStream();
            } catch (BusinessException | IOException e) {
                log.warn("公開ストレージからの読込に失敗しました: fileName={}, reason={}", storedFileName, e.getMessage());
                return null;
            }
        }
        String basePath = uploadProperties == null ? null : uploadProperties.getBasePath();
        if (basePath == null || basePath.isBlank()) {
            log.warn("アップロード基底パスが未設定です: fileName={}", storedFileName);
            return null;
        }
        Path baseDir = Paths.get(basePath).toAbsolutePath().normalize();
        Path publishedDir = baseDir.resolve("published").normalize();
        Path publishedTarget = publishedDir.resolve(storedFileName).normalize();
        if (publishedTarget.startsWith(publishedDir) && Files.isRegularFile(publishedTarget) && Files.isReadable(publishedTarget)) {
            try {
                return Files.newInputStream(publishedTarget);
            } catch (IOException e) {
                log.warn("published 配下のファイル読込に失敗しました: fileName={}", storedFileName, e);
                return null;
            }
        }
        Path directTarget = baseDir.resolve(storedFileName).normalize();
        if (directTarget.startsWith(baseDir) && Files.isRegularFile(directTarget) && Files.isReadable(directTarget)) {
            try {
                return Files.newInputStream(directTarget);
            } catch (IOException e) {
                log.warn("ファイル読込に失敗しました: fileName={}", storedFileName, e);
                return null;
            }
        }
        log.warn("ファイルが見つかりません: {}", storedFileName);
        return null;
    }

    private String extractPdf(InputStream is) throws Exception {
        try (PdfReader reader = new PdfReader(is)) {
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= reader.getNumberOfPages(); i++) {
                sb.append(extractor.getTextFromPage(i)).append("\n");
            }
            return sb.toString();
        }
    }

    private String extractDocx(InputStream is) throws Exception {
        try (XWPFDocument doc = new XWPFDocument(is);
             XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
            return extractor.getText();
        }
    }

    private String extractXlsx(InputStream is) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook(is)) {
            StringBuilder sb = new StringBuilder();
            org.apache.poi.ss.usermodel.DataFormatter dataFormatter = new org.apache.poi.ss.usermodel.DataFormatter();
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                var sheet = workbook.getSheetAt(i);
                for (var row : sheet) {
                    for (var cell : row) {
                        String cellValue = dataFormatter.formatCellValue(cell);
                        if (cellValue != null && !cellValue.isBlank()) {
                            sb.append(cellValue).append(" ");
                        }
                    }
                    sb.append("\n");
                }
            }
            return sb.toString();
        }
    }
}
