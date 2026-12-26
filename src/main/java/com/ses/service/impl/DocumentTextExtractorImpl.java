package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.common.exception.BusinessException;
import com.ses.config.UploadProperties;
import com.ses.service.DocumentGridExtractor;
import com.ses.service.DocumentTextExtractor;
import com.ses.service.FileStorageService;
import com.ses.service.resume.parse.ExcelGridReader;
import com.ses.service.resume.parse.DocxGridReader;
import com.ses.service.resume.parse.PdfGridReader;
import com.ses.service.resume.parse.WorkbookGrid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import java.util.Optional;

/**
 * PDF/docx/xlsx/xls ファイルからプレーンテキストを抽出するサービス実装。
 *
 * <p>Excel は {@link ExcelGridReader} で読み、非表示のシート・行・列を除き、数式はキャッシュ済みの計算結果、
 * 日付は {@code yyyy-MM-dd} で取り出す。表の構造が要る規則解析には {@link #extractGrid} で格子のまま渡す。
 * PDF の格子は {@link PdfGridReader} が罫線から復元する（罫線の無い PDF は格子を返さない）。
 * Word（docx）は {@link DocxGridReader} が本文の段落と表を順に 1 枚の格子へ積む。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentTextExtractorImpl implements DocumentTextExtractor, DocumentGridExtractor {

    /** 抽出テキストの上限文字数（AIトークン超過防止） */
    private static final int MAX_CHARS = 60_000;
    /** テキストとして読み込む上限バイト数（上限文字数分に足りるだけ読む）。 */
    private static final int MAX_TEXT_BYTES = 1_000_000;
    /** PDF のテキスト抽出で読むページ数の上限（格子復元と同じ）。 */
    private static final int MAX_PDF_PAGES = 30;

    private final UploadProperties uploadProperties;

    @Autowired(required = false)
    private FileStorageService fileStorageService;

    void setFileStorageService(FileStorageService fileStorageService) {
        this.fileStorageService = fileStorageService;
    }

    @Override
    public Optional<WorkbookGrid> extractGrid(String storedFileName, String ext) {
        String normalizedExt = ext == null ? "" : ext.trim().toLowerCase(Locale.ROOT);
        boolean excel = "xlsx".equals(normalizedExt) || "xls".equals(normalizedExt);
        boolean pdf = "pdf".equals(normalizedExt);
        boolean docx = "docx".equals(normalizedExt);
        if (!isSafeName(storedFileName) || !(excel || pdf || docx)) {
            return Optional.empty();
        }
        try (InputStream is = openInputStream(storedFileName)) {
            if (is == null) {
                return Optional.empty();
            }
            // PDF は罫線から格子を復元する。罫線が無い PDF は空になり、呼び出し側がテキスト解析へ戻る。
            // 暗号化PDFは格子・テキストのどちらでも読めないため、ここで分かる文言で失敗させる（#1446）。
            InputStream input = is;
            if (pdf) {
                byte[] bytes = is.readNBytes(MAX_PDF_BYTES + 1);
                if (bytes.length > MAX_PDF_BYTES) {
                    throw BusinessException.of(400, "error.ingestion.fileTooComplex");
                }
                if (isEncryptedPdf(bytes)) {
                    throw BusinessException.of(400, "error.ingestion.pdfPasswordProtected");
                }
                input = new java.io.ByteArrayInputStream(bytes);
            }
            WorkbookGrid grid = pdf ? PdfGridReader.read(input) : docx ? DocxGridReader.read(input) : ExcelGridReader.read(input);
            return grid.isEmpty() ? Optional.empty() : Optional.of(grid);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("表の読み出しに失敗しました: fileName={}", storedFileName, e);
            return Optional.empty();
        }
    }

    private static boolean isSafeName(String storedFileName) {
        return storedFileName != null && !storedFileName.isBlank()
                && !storedFileName.contains("/") && !storedFileName.contains("\\") && !storedFileName.contains("..");
    }

    @Override
    public String extract(String storedFileName, String ext) {
        if (!isSafeName(storedFileName)) {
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
                case "xlsx", "xls" -> ExcelGridReader.read(is).toPlainText();
                case "txt", "eml" -> new String(is.readNBytes(MAX_TEXT_BYTES), StandardCharsets.UTF_8);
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
        } catch (BusinessException e) {
            // パスワード付きPDF等、利用者が直せる失敗は理由をそのまま呼び出し側へ返す（#1446）。
            throw e;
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

    /** PDF読み込み上限（スキルシート取込上限10MBより緩く、際限なく読み込まない）。 */
    private static final int MAX_PDF_BYTES = 20 * 1024 * 1024;

    private String extractPdf(InputStream is) throws Exception {
        byte[] bytes = is.readNBytes(MAX_PDF_BYTES + 1);
        if (bytes.length > MAX_PDF_BYTES) {
            throw BusinessException.of(400, "error.ingestion.fileTooComplex");
        }
        // 暗号化PDFはOpenPDFがBouncyCastle不在でNoClassDefFoundErrorになるため、
        // trailerの /Encrypt を事前検出して分かる文言で失敗させる（#1446）。
        if (isEncryptedPdf(bytes)) {
            throw BusinessException.of(400, "error.ingestion.pdfPasswordProtected");
        }
        try (PdfReader reader = new PdfReader(bytes)) {
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            StringBuilder sb = new StringBuilder();
            int pages = Math.min(reader.getNumberOfPages(), MAX_PDF_PAGES);
            for (int i = 1; i <= pages && sb.length() <= MAX_CHARS; i++) {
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

    /**
     * trailer辞書に /Encrypt があるか（暗号化PDFか）をバイト列走査で判定する。
     * 本文中の文字列 "/Encrypt" での誤判定を避けるため、最後の trailer 以降と
     * xref stream辞書（/Type/XRef を含む辞書）だけを見る。判定できない場合は
     * 暗号化扱いにせず、従来どおりPdfReaderに委ねる。
     */
    static boolean isEncryptedPdf(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        String tail = new String(bytes, StandardCharsets.ISO_8859_1);
        int trailer = tail.lastIndexOf("trailer");
        if (trailer >= 0) {
            return containsEncryptKey(tail.substring(trailer));
        }
        // xref stream形式（trailerキーワード無し）: /Encrypt はxref stream辞書内にある。
        // 開いた辞書をstackに積んで1回だけ走査し、閉じた辞書について
        // /Type/XRef と /Encrypt の両方があるかを見る。辞書ごとに末尾まで
        // 読み直すと、閉じていない "<<" が多い壊れたPDFで二次方になるため。
        // 各stack要素はその辞書内で見つけた印（1=/XRef、2=/Encrypt）。
        // 入れ子の辞書が閉じたら印を親へ引き継ぐ（親の辞書文字列にも含まれるため）。
        int[] stack = new int[16];
        int depth = 0;
        int length = tail.length();
        for (int i = 0; i < length; i++) {
            char c = tail.charAt(i);
            if (c == '<' && i + 1 < length && tail.charAt(i + 1) == '<') {
                if (depth == stack.length) {
                    stack = java.util.Arrays.copyOf(stack, depth * 2);
                }
                stack[depth++] = 0;
                i++;
            } else if (c == '>' && i + 1 < length && tail.charAt(i + 1) == '>') {
                if (depth > 0) {
                    int flags = stack[--depth];
                    if (flags == 3) {
                        return true;
                    }
                    if (depth > 0) {
                        stack[depth - 1] |= flags;
                    }
                }
                i++;
            } else if (c == '/' && depth > 0) {
                if (tail.startsWith("/XRef", i)) {
                    stack[depth - 1] |= 1;
                } else if (tail.startsWith("/Encrypt", i)) {
                    int after = i + "/Encrypt".length();
                    // /EncryptXYZ のような別キーを数えない（次が区切り文字であること）
                    if (after >= length
                            || "()<>[]{}/% \t\r\n\f\0".indexOf(tail.charAt(after)) >= 0) {
                        stack[depth - 1] |= 2;
                    }
                }
            }
        }
        return false;
    }

    private static boolean containsEncryptKey(String trailerText) {
        int idx = 0;
        while ((idx = trailerText.indexOf("/Encrypt", idx)) >= 0) {
            int after = idx + "/Encrypt".length();
            // /EncryptXYZ のような別キーを数えない（次が区切り文字であること）
            if (after >= trailerText.length()
                    || "()<>[]{}/% \t\r\n\f\0".indexOf(trailerText.charAt(after)) >= 0) {
                return true;
            }
            idx = after;
        }
        return false;
    }
}
