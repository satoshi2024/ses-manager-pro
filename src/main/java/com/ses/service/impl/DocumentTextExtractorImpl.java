package com.ses.service.impl;

import jakarta.mail.Address;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeUtility;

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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PDF/docx/xlsx/xls/txt/eml ファイルからプレーンテキストを抽出するサービス実装。
 * eml は MIME として読み、件名・差出人・本文を復号して返す（#1703）。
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
    /** eml を読む上限バイト数（案件・要員メールのアップロード上限 10MB と同じ。添付で本文が後ろにあっても届く）。 */
    private static final int MAX_EML_BYTES = 10 * 1024 * 1024;
    /** multipart の入れ子の深さ・部品数の上限（細工された eml で際限なく辿らない）。 */
    private static final int MAX_MIME_DEPTH = 10;
    private static final int MAX_MIME_PARTS = 200;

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
                case "txt" -> extractTxt(is);
                case "eml" -> extractEml(is.readNBytes(MAX_EML_BYTES));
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

    /**
     * txt は原則そのまま読む。ただし中身が MIME メール（MIME ヘッダや符号化件名を持つ）なら
     * eml と同じく復号する。案件・要員メール取込は eml / txt の両方を受け付けるため、
     * 拡張子だけ txt にした生メールが符号化のまま AI へ渡らないようにする（#1703）。
     */
    private String extractTxt(InputStream is) throws IOException {
        byte[] bytes = is.readNBytes(MAX_TEXT_BYTES);
        return looksLikeMimeMail(bytes) ? extractEml(bytes) : new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * eml を MIME として読み、件名・差出人・本文を復号して返す（#1703）。
     *
     * <p>base64 / quoted-printable の本文、符号化（encoded-word）された件名・差出人、
     * charset（UTF-8 / ISO-2022-JP 等）を jakarta.mail（spring-boot-starter-mail の既存依存）で復号する。
     * multipart は text/plain を優先し、html しか無ければタグを除去する。添付は本文に含めない。
     * 復号後のテキストがそのまま取込解析（AI）へ渡るため、連絡先等の伏せ字・正規化は
     * 従来どおり後段（AiExecutionGateway の sanitizeUntrusted 等）が復号後テキストに効く。</p>
     *
     * <p>MIME として読めないもの（ヘッダの無いプレーンテキストを .eml としたもの等）は、
     * 従来どおり UTF-8 テキストとして返す。</p>
     */
    private String extractEml(byte[] rawBytes) {
        byte[] bytes = stripMailPreamble(rawBytes);
        if (bytes.length == 0 || !looksLikeHeaderBlock(bytes)) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        try {
            Properties props = new Properties();
            // 差出人の書式が多少崩れていても取込を止めない。符号化されていない生 UTF-8 の
            // 件名・差出人も UTF-8 として読む（mail.mime.charset は System property で
            // Session に置いても効かず、charset 未宣言の本文は decodeTextPart 側で読む）。
            props.put("mail.mime.address.strict", "false");
            props.put("mail.mime.allowutf8", "true");
            MimeMessage message = new MimeMessage(Session.getInstance(props), new ByteArrayInputStream(bytes));
            String subject = decodeHeaderText(safeSubject(message));
            String from = decodeHeaderText(safeFrom(message));
            MimeBodyCollector collector = new MimeBodyCollector();
            collector.collect(message, 0);
            String body = collector.bodyText();
            if (subject.isBlank() && from.isBlank() && body.isBlank()) {
                return new String(bytes, StandardCharsets.UTF_8);
            }
            StringBuilder out = new StringBuilder();
            if (!subject.isBlank()) {
                out.append("件名: ").append(subject).append('\n');
            }
            if (!from.isBlank()) {
                out.append("差出人: ").append(from).append('\n');
            }
            if (!body.isBlank()) {
                if (!out.isEmpty()) {
                    out.append('\n');
                }
                out.append(body);
            }
            return out.toString().trim();
        } catch (Exception e) {
            // 壊れた eml でも従来どおり原文を返し、取込側の手入力・確認に委ねる（本文は log に出さない）。
            log.warn("eml の MIME 解析に失敗したため原文テキストとして返します: reason={}", e.getMessage());
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /** UTF-8 BOM と mbox 形式の先頭 "From " 行を取り除く。 */
    private static byte[] stripMailPreamble(byte[] bytes) {
        int offset = 0;
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        while (offset < bytes.length && (bytes[offset] == '\r' || bytes[offset] == '\n')) {
            offset++;
        }
        // mbox の区切り行 "From sender date" はヘッダではないので読み飛ばす。
        if (bytes.length - offset > 5
                && new String(bytes, offset, 5, StandardCharsets.ISO_8859_1).equals("From ")) {
            int lineEnd = offset;
            while (lineEnd < bytes.length && bytes[lineEnd] != '\n') {
                lineEnd++;
            }
            offset = Math.min(lineEnd + 1, bytes.length);
        }
        return offset == 0 ? bytes : java.util.Arrays.copyOfRange(bytes, offset, bytes.length);
    }

    private static final Pattern HEADER_LINE = Pattern.compile("^([A-Za-z][A-Za-z0-9-]*)\\s*:");
    /** メールらしいヘッダ名（小文字）。これらが1つも無い "名前:" の羅列はメールとみなさない。 */
    private static final java.util.Set<String> MAIL_HEADER_NAMES = java.util.Set.of(
            "from", "subject", "date", "received", "mime-version", "to", "cc", "bcc",
            "reply-to", "sender", "message-id", "in-reply-to", "references",
            "return-path", "delivered-to", "content-type", "content-transfer-encoding",
            "content-disposition", "dkim-signature", "authentication-results");
    private static final Pattern MIME_SIGNAL = Pattern.compile(
            "(?im)^(mime-version|content-transfer-encoding)\\s*:"
                    + "|^content-type\\s*:\\s*multipart/"
                    + "|=\\?[^?\\s]+\\?[bqBQ]\\?[^?\\s]+\\?=");

    /**
     * 先頭のヘッダ部（空行まで）がメールヘッダを持つか。
     * 「Skill: Java」のような英字+コロンの行で始まるプレーンテキストをメールと誤認すると
     * 先頭行がヘッダとして消えるため、メールらしいヘッダ名が1つも無ければ原文として扱う。
     */
    private static boolean looksLikeHeaderBlock(byte[] bytes) {
        String head = new String(bytes, 0, Math.min(bytes.length, 8192), StandardCharsets.ISO_8859_1);
        for (String line : head.split("\r\n|\r|\n", -1)) {
            if (line.isEmpty()) {
                break;
            }
            if (line.charAt(0) == ' ' || line.charAt(0) == '\t') {
                continue;
            }
            Matcher matcher = HEADER_LINE.matcher(line);
            if (!matcher.find()) {
                break;
            }
            String name = matcher.group(1).toLowerCase(Locale.ROOT);
            if (MAIL_HEADER_NAMES.contains(name) || name.startsWith("x-")) {
                return true;
            }
        }
        return false;
    }

    /** txt の中身が MIME メールらしいか（ヘッダ部に MIME の印があるか）。 */
    private static boolean looksLikeMimeMail(byte[] rawBytes) {
        byte[] bytes = stripMailPreamble(rawBytes);
        if (bytes.length == 0 || !looksLikeHeaderBlock(bytes)) {
            return false;
        }
        String head = new String(bytes, 0, Math.min(bytes.length, 32768), StandardCharsets.ISO_8859_1);
        int blankLine = head.indexOf("\n\n");
        int blankCrLf = head.indexOf("\r\n\r\n");
        int headerEnd = blankLine < 0 ? blankCrLf
                : blankCrLf < 0 ? blankLine : Math.min(blankLine, blankCrLf);
        String headerBlock = headerEnd < 0 ? head : head.substring(0, headerEnd);
        return MIME_SIGNAL.matcher(headerBlock).find();
    }

    private static String safeSubject(MimeMessage message) {
        try {
            String subject = message.getSubject();
            if (subject != null && !subject.isBlank()) {
                return subject;
            }
        } catch (Exception ignored) {
            // 生ヘッダからの復号に倒す
        }
        return rawHeader(message, "Subject");
    }

    private static String safeFrom(MimeMessage message) {
        try {
            Address[] from = message.getFrom();
            if (from != null && from.length > 0) {
                StringBuilder sb = new StringBuilder();
                for (Address address : from) {
                    if (!sb.isEmpty()) {
                        sb.append(", ");
                    }
                    if (address instanceof InternetAddress internet) {
                        String personal = internet.getPersonal();
                        if (personal != null && !personal.isBlank()) {
                            sb.append(personal.trim()).append(" <").append(internet.getAddress()).append('>');
                        } else {
                            sb.append(internet.getAddress());
                        }
                    } else {
                        sb.append(address.toString());
                    }
                }
                return sb.toString();
            }
        } catch (Exception ignored) {
            // 生ヘッダからの復号に倒す
        }
        return rawHeader(message, "From");
    }

    private static String rawHeader(MimeMessage message, String name) {
        try {
            String[] values = message.getHeader(name);
            return values == null || values.length == 0 ? "" : String.join(" ", values);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * ヘッダ値を復号する。getSubject / getPersonal で復号済みの値にも通してよい
     * （encoded-word が残っていればここで復号し、ISO-2022-JP の生バイト列も直す）。
     */
    private static String decodeHeaderText(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String text = value.replaceAll("[\\r\\n]+[ \\t]*", " ").trim();
        try {
            text = MimeUtility.decodeText(text);
        } catch (Exception ignored) {
            // 復号できない符号化はそのまま残す
        }
        return fixIso2022Jp(text).trim();
    }

    /** charset 未宣言のまま ISO-8859-1 として読まれた ISO-2022-JP（ESC を含む）を読み直す。 */
    private static String fixIso2022Jp(String text) {
        if (text == null || text.indexOf('\u001B') < 0) {
            return text == null ? "" : text;
        }
        try {
            return new String(text.getBytes(StandardCharsets.ISO_8859_1), Charset.forName("ISO-2022-JP"));
        } catch (Exception e) {
            return text;
        }
    }

    /** multipart を辿って text/plain（優先）と text/html（予備）を集める。添付・非テキストは含めない。 */
    private final class MimeBodyCollector {
        private final StringBuilder plain = new StringBuilder();
        private final StringBuilder html = new StringBuilder();
        private int parts;

        void collect(Part part, int depth) throws Exception {
            if (depth > MAX_MIME_DEPTH || ++parts > MAX_MIME_PARTS || plain.length() >= MAX_CHARS) {
                return;
            }
            String disposition = part.getDisposition();
            if (Part.ATTACHMENT.equalsIgnoreCase(disposition)) {
                return;
            }
            String contentType = baseContentType(part);
            if (contentType.startsWith("multipart/")) {
                Object content = part.getContent();
                if (content instanceof Multipart multipart) {
                    for (int i = 0; i < multipart.getCount(); i++) {
                        collect(multipart.getBodyPart(i), depth + 1);
                    }
                }
            } else if (contentType.equals("message/rfc822") || contentType.equals("message/global")) {
                Object content = part.getContent();
                if (content instanceof MimeMessage nested) {
                    // 転送されたメールは件名・差出人を添えて本文を入れる。
                    MimeBodyCollector sub = new MimeBodyCollector();
                    sub.collect(nested, depth + 1);
                    StringBuilder nestedText = new StringBuilder();
                    String subject = decodeHeaderText(safeSubject(nested));
                    String from = decodeHeaderText(safeFrom(nested));
                    if (!subject.isBlank()) {
                        nestedText.append("件名: ").append(subject).append('\n');
                    }
                    if (!from.isBlank()) {
                        nestedText.append("差出人: ").append(from).append('\n');
                    }
                    if (!sub.bodyText().isBlank()) {
                        if (!nestedText.isEmpty()) {
                            nestedText.append('\n');
                        }
                        nestedText.append(sub.bodyText());
                    }
                    appendCapped(plain, nestedText.toString());
                } else if (content instanceof Part nestedPart) {
                    collect(nestedPart, depth + 1);
                }
            } else if (contentType.equals("text/plain")) {
                appendCapped(plain, decodeTextPart(part));
            } else if (contentType.equals("text/html")) {
                // タグ除去の前に上限で切ると、巨大な style の途中で切れて CSS が残り
                // 本文にも届かないため、先にテキスト化してから上限を適用する。
                appendCapped(html, htmlToText(decodeTextPart(part)));
            }
            // 画像・PDF 等の非テキスト部品は復号もせず読み飛ばす。
        }

        String bodyText() {
            String plainText = normalizeBody(plain.toString());
            if (!plainText.isBlank()) {
                return plainText;
            }
            return normalizeBody(html.toString());
        }

        private void appendCapped(StringBuilder target, String text) {
            if (text == null || text.isBlank() || target.length() >= MAX_CHARS) {
                return;
            }
            if (!target.isEmpty()) {
                target.append('\n');
            }
            int room = MAX_CHARS - target.length();
            target.append(text.length() <= room ? text : text.substring(0, room));
        }
    }

    private static String baseContentType(Part part) throws Exception {
        String contentType = part.getContentType();
        if (contentType == null || contentType.isBlank()) {
            return "text/plain";
        }
        return contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    /**
     * text 部品を復号する。jakarta.mail が転送符号化（base64 / quoted-printable）と
     * charset 変換を行う。ただし charset 未宣言の部品を getContent() で読むと
     * us-ascii として読まれて文字化けするため、転送符号化だけ復号したバイト列を
     * UTF-8（ESC を含めば ISO-2022-JP）とみなして読む。未知の charset 等で
     * 失敗した場合も同じく、バイト列を宣言 charset（読めなければ UTF-8）で読む。
     */
    private String decodeTextPart(Part part) {
        if (declaredCharset(part) == null) {
            try (InputStream in = part.getInputStream()) {
                return decodeBytes(in.readNBytes(MAX_TEXT_BYTES), null);
            } catch (Exception e) {
                log.warn("eml 本文部品の復号に失敗しました: reason={}", e.getMessage());
                return "";
            }
        }
        try {
            Object content = part.getContent();
            if (content instanceof String text) {
                return text.indexOf('\u001B') >= 0 ? fixIso2022Jp(text) : text;
            }
            if (content instanceof InputStream in) {
                try (in) {
                    return decodeBytes(in.readNBytes(MAX_TEXT_BYTES), declaredCharset(part));
                }
            }
            return content == null ? "" : String.valueOf(content);
        } catch (Exception e) {
            try (InputStream in = part.getInputStream()) {
                return decodeBytes(in.readNBytes(MAX_TEXT_BYTES), declaredCharset(part));
            } catch (Exception fallbackFailure) {
                log.warn("eml 本文部品の復号に失敗しました: reason={}", fallbackFailure.getMessage());
                return "";
            }
        }
    }

    private static final Pattern CHARSET_PARAM =
            Pattern.compile("(?i)charset\\s*=\\s*\"?([^\";\\s]+)");

    private static String declaredCharset(Part part) {
        try {
            String contentType = part.getContentType();
            if (contentType != null) {
                Matcher matcher = CHARSET_PARAM.matcher(contentType);
                if (matcher.find()) {
                    return matcher.group(1);
                }
            }
        } catch (Exception ignored) {
            // charset 不明として扱う
        }
        return null;
    }

    private static String decodeBytes(byte[] bytes, String charsetName) {
        Charset charset = null;
        if (charsetName != null && !charsetName.isBlank()) {
            try {
                charset = Charset.forName(MimeUtility.javaCharset(charsetName.trim()));
            } catch (Exception ignored) {
                // 未知の charset は下の推定に倒す
            }
        }
        if (charset == null) {
            boolean hasEscape = false;
            for (byte b : bytes) {
                if (b == 0x1B) {
                    hasEscape = true;
                    break;
                }
            }
            charset = hasEscape ? Charset.forName("ISO-2022-JP") : StandardCharsets.UTF_8;
        }
        return new String(bytes, charset);
    }

    private static String normalizeBody(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[ \\t]+\n", "\n")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }

    private static final Pattern HTML_COMMENT = Pattern.compile("(?is)<!--.*?-->");
    private static final Pattern HTML_SCRIPT_STYLE =
            Pattern.compile("(?is)<(script|style|head)\\b[^>]*>.*?</\\1\\s*>");
    private static final Pattern HTML_LINE_BREAK =
            Pattern.compile("(?i)<br\\s*/?>|</(p|div|tr|li|h[1-6]|table|blockquote)\\s*>");
    private static final Pattern HTML_TAG = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern HTML_ENTITY =
            Pattern.compile("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z][a-zA-Z0-9]+);");
    private static final Map<String, String> HTML_ENTITIES = Map.ofEntries(
            Map.entry("amp", "&"), Map.entry("lt", "<"), Map.entry("gt", ">"),
            Map.entry("quot", "\""), Map.entry("apos", "'"), Map.entry("nbsp", " "),
            Map.entry("copy", "©"), Map.entry("reg", "®"), Map.entry("trade", "™"),
            Map.entry("hellip", "…"), Map.entry("mdash", "—"), Map.entry("ndash", "–"),
            Map.entry("laquo", "«"), Map.entry("raquo", "»"), Map.entry("yen", "¥"));

    /** html 本文からタグを除去する（script/style/head の中身は捨て、実体参照を戻す）。 */
    private static String htmlToText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        String text = HTML_COMMENT.matcher(html).replaceAll("");
        text = HTML_SCRIPT_STYLE.matcher(text).replaceAll("");
        text = HTML_LINE_BREAK.matcher(text).replaceAll("\n");
        text = HTML_TAG.matcher(text).replaceAll("");
        Matcher matcher = HTML_ENTITY.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String entity = matcher.group(1);
            String replacement;
            if (entity.startsWith("#x") || entity.startsWith("#X")) {
                replacement = codePointOrOriginal(entity, 16);
            } else if (entity.startsWith("#")) {
                replacement = codePointOrOriginal(entity, 10);
            } else {
                replacement = HTML_ENTITIES.getOrDefault(entity.toLowerCase(Locale.ROOT), matcher.group());
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String codePointOrOriginal(String entity, int radix) {
        try {
            int codePoint = Integer.parseInt(entity.substring(radix == 16 ? 2 : 1), radix);
            return Character.isValidCodePoint(codePoint)
                    ? new String(Character.toChars(codePoint)) : "&" + entity + ";";
        } catch (NumberFormatException e) {
            return "&" + entity + ";";
        }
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
