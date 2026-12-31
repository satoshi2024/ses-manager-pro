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

    /**
     * 本文の改行を整える（CRLF/CR を LF に、改行直前の空白を落とし、3つ以上の連続改行を2つに）。
     * 正規表現 {@code [ \t]+\n} は改行の無い空白の羅列で開始位置ごとに末尾まで読み直して
     * 二次方になるため、空白の塊を1回だけ走査する線形実装にする。
     */
    private static String normalizeBody(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int length = text.length();
        int i = 0;
        int consecutiveNewlines = 0;
        while (i < length) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t') {
                int j = i + 1;
                while (j < length && (text.charAt(j) == ' ' || text.charAt(j) == '\t')) {
                    j++;
                }
                boolean beforeNewline = j < length && (text.charAt(j) == '\n' || text.charAt(j) == '\r');
                if (!beforeNewline) {
                    out.append(text, i, j);
                    consecutiveNewlines = 0;
                }
                i = j;
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < length && text.charAt(i + 1) == '\n') {
                    i++;
                }
                i++;
                if (++consecutiveNewlines <= 2) {
                    out.append('\n');
                }
            } else {
                out.append(c);
                consecutiveNewlines = 0;
                i++;
            }
        }
        return out.toString().trim();
    }

    /** 中身ごと捨てる要素（script/style/head）。 */
    private static final String[] HTML_RAW_TEXT_TAGS = {"script", "style", "head"};
    /** 閉じタグで改行に置き換える要素。 */
    private static final java.util.Set<String> HTML_LINE_BREAK_CLOSE_TAGS = java.util.Set.of(
            "p", "div", "tr", "li", "h1", "h2", "h3", "h4", "h5", "h6", "table", "blockquote");
    private static final Map<String, String> HTML_ENTITIES = Map.ofEntries(
            Map.entry("amp", "&"), Map.entry("lt", "<"), Map.entry("gt", ">"),
            Map.entry("quot", "\""), Map.entry("apos", "'"), Map.entry("nbsp", " "),
            Map.entry("copy", "©"), Map.entry("reg", "®"), Map.entry("trade", "™"),
            Map.entry("hellip", "…"), Map.entry("mdash", "—"), Map.entry("ndash", "–"),
            Map.entry("laquo", "«"), Map.entry("raquo", "»"), Map.entry("yen", "¥"));

    /**
     * html 本文からタグを除去する（コメントと script/style/head の中身は捨て、
     * 改行要素は改行に置き換え、実体参照を戻す）。
     *
     * <p>正規表現の多段置換は、閉じていないコメント・style 開始タグ・{@code <} が
     * 大量にあると開始位置ごとに末尾まで読み直して二次方になる（細工された html 本文での DoS）。
     * そのため indexOf で前進するだけの1回走査にする。コメントと script/style は
     * 閉じが無ければそこで打ち切って以降を捨てる。head は閉じタグの省略が許されるため、
     * 閉じが無ければ body 開始タグの手前までを捨て、body も無ければ head タグだけを
     * 除去して以降を本文として残す（打ち切ると本文が全て消えるため）。</p>
     */
    private static String htmlToText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        // 大文字小文字を区別しない判定用。長さが変わる toLowerCase は使わず ASCII だけ下げる。
        String lower = asciiLower(html);
        StringBuilder out = new StringBuilder(html.length());
        int length = html.length();
        // 以降に head の閉じタグ／body 開始タグが無いと分かったら覚えておく。
        // 覚えないと、閉じの無い head が大量にある入力で head ごとに末尾まで
        // 探索し直して二次方になる（不在は後ろの位置でも不在のまま）。
        boolean headCloseAbsent = false;
        boolean bodyTagAbsent = false;
        int i = 0;
        while (i < length) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                out.append(html, i, length);
                break;
            }
            out.append(html, i, lt);
            if (html.startsWith("<!--", lt)) {
                // 旧実装ではタグとして除去されていた即時閉じコメントも同じく除去する。
                if (html.startsWith("<!-->", lt)) {
                    i = lt + 5;
                    continue;
                }
                if (html.startsWith("<!--->", lt)) {
                    i = lt + 6;
                    continue;
                }
                int end = html.indexOf("-->", lt + 4);
                if (end < 0) {
                    break;
                }
                i = end + 3;
                continue;
            }
            String rawTextTag = rawTextTagAt(lower, lt);
            if (rawTextTag != null) {
                int openEnd = html.indexOf('>', lt + 1 + rawTextTag.length());
                if (openEnd < 0) {
                    break;
                }
                boolean head = "head".equals(rawTextTag);
                if (!head || !headCloseAbsent) {
                    int closeEnd = findRawTextClose(lower, rawTextTag, openEnd + 1);
                    if (closeEnd >= 0) {
                        i = closeEnd;
                        continue;
                    }
                    if (!head) {
                        // script/style の閉じ忘れは従来どおりそこで打ち切る。
                        break;
                    }
                    headCloseAbsent = true;
                }
                // head の閉じタグ省略: body 開始タグの手前まで捨てる。
                // body も無ければ head タグだけを普通のタグとして除去して進む。
                if (bodyTagAbsent) {
                    i = openEnd + 1;
                    continue;
                }
                int bodyStart = findBodyTagStart(lower, openEnd + 1);
                if (bodyStart < 0) {
                    bodyTagAbsent = true;
                    i = openEnd + 1;
                } else {
                    i = bodyStart;
                }
                continue;
            }
            int gt = html.indexOf('>', lt + 1);
            if (gt < 0) {
                break;
            }
            if (gt == lt + 1) {
                // "<>" は旧実装でもタグとみなされず残る。
                out.append("<>");
                i = gt + 1;
                continue;
            }
            // タグの中にコメント・script 等が入れ子になっている場合は、旧実装の
            // 多段置換と同じく内側を先に除去する（外側の途中までは文字として残す）。
            int inner = html.indexOf('<', lt + 1);
            while (inner >= 0 && inner < gt && !startsCommentOrRawText(lower, inner)) {
                inner = html.indexOf('<', inner + 1);
            }
            if (inner >= 0 && inner < gt) {
                out.append(html, lt, inner);
                i = inner;
                continue;
            }
            if (isLineBreakTag(lower, lt, gt)) {
                out.append('\n');
            }
            i = gt + 1;
        }
        return decodeHtmlEntities(out.toString());
    }

    /** ASCII の大文字だけを小文字にした同じ長さの文字列を返す。 */
    private static String asciiLower(String text) {
        char[] chars = text.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] >= 'A' && chars[i] <= 'Z') {
                chars[i] = (char) (chars[i] + ('a' - 'A'));
            }
        }
        return new String(chars);
    }

    private static boolean startsCommentOrRawText(String lower, int lt) {
        return lower.startsWith("<!--", lt) || rawTextTagAt(lower, lt) != null;
    }

    /**
     * {@code lt} の位置が script/style/head の開始タグなら要素名を、そうでなければ null を返す。
     * 要素名の直後は単語境界であること（旧正規表現の {@code \b} と同じく {@code <scripts>} 等は除く）。
     */
    private static String rawTextTagAt(String lower, int lt) {
        for (String name : HTML_RAW_TEXT_TAGS) {
            if (lower.startsWith(name, lt + 1)) {
                int after = lt + 1 + name.length();
                if (after >= lower.length() || !isAsciiWordChar(lower.charAt(after))) {
                    return name;
                }
            }
        }
        return null;
    }

    /**
     * {@code </名前\s*>} の閉じタグを探し、その直後の位置を返す。無ければ -1。
     * 候補ごとに走査位置を進めるため、全体で線形時間に収まる。
     */
    private static int findRawTextClose(String lower, String name, int from) {
        String closePrefix = "</" + name;
        int searchFrom = from;
        while (true) {
            int candidate = lower.indexOf(closePrefix, searchFrom);
            if (candidate < 0) {
                return -1;
            }
            int j = candidate + closePrefix.length();
            while (j < lower.length() && isHtmlSpace(lower.charAt(j))) {
                j++;
            }
            if (j < lower.length() && lower.charAt(j) == '>') {
                return j + 1;
            }
            searchFrom = candidate + 2;
        }
    }

    /**
     * body 開始タグ（要素名の直後が空白・スラッシュ・閉じ括弧のもの）の位置を返す。無ければ -1。
     * 候補ごとに走査位置を進めるため、全体で線形時間に収まる。
     */
    private static int findBodyTagStart(String lower, int from) {
        int searchFrom = from;
        while (true) {
            int candidate = lower.indexOf("<body", searchFrom);
            if (candidate < 0) {
                return -1;
            }
            int after = candidate + "<body".length();
            if (after >= lower.length() || isHtmlSpace(lower.charAt(after))
                    || lower.charAt(after) == '/' || lower.charAt(after) == '>') {
                return candidate;
            }
            searchFrom = candidate + 2;
        }
    }

    /** br 要素（空白と末尾のスラッシュを許す）と対象要素の閉じタグかどうか。 */
    private static boolean isLineBreakTag(String lower, int lt, int gt) {
        if (lt + 1 < gt && lower.charAt(lt + 1) == '/') {
            int nameStart = lt + 2;
            int nameEnd = nameStart;
            while (nameEnd < gt && isAsciiAlnum(lower.charAt(nameEnd))) {
                nameEnd++;
            }
            if (!HTML_LINE_BREAK_CLOSE_TAGS.contains(lower.substring(nameStart, nameEnd))) {
                return false;
            }
            for (int j = nameEnd; j < gt; j++) {
                if (!isHtmlSpace(lower.charAt(j))) {
                    return false;
                }
            }
            return true;
        }
        if (!lower.startsWith("<br", lt)) {
            return false;
        }
        int j = lt + 3;
        while (j < gt && isHtmlSpace(lower.charAt(j))) {
            j++;
        }
        if (j < gt && lower.charAt(j) == '/') {
            j++;
        }
        return j == gt;
    }

    /** 実体参照を戻す（未知の名前・不正な数値は原文のまま残す）。走査は前進のみで線形時間。 */
    private static String decodeHtmlEntities(String text) {
        if (text.indexOf('&') < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int length = text.length();
        int i = 0;
        while (i < length) {
            int amp = text.indexOf('&', i);
            if (amp < 0) {
                out.append(text, i, length);
                break;
            }
            out.append(text, i, amp);
            int end = entityEnd(text, amp);
            if (end < 0) {
                out.append('&');
                i = amp + 1;
                continue;
            }
            String entity = text.substring(amp + 1, end);
            String replacement;
            if (entity.startsWith("#x")) {
                replacement = codePointOrOriginal(entity, 16);
            } else if (entity.startsWith("#")) {
                replacement = codePointOrOriginal(entity, 10);
            } else {
                replacement = HTML_ENTITIES.getOrDefault(
                        entity.toLowerCase(Locale.ROOT), text.substring(amp, end + 1));
            }
            out.append(replacement);
            i = end + 1;
        }
        return out.toString();
    }

    /**
     * {@code amp} から始まる実体参照（{@code &#x16進;} / {@code &#10進;} / {@code &名前;}）の
     * セミコロンの位置を返す。実体参照でなければ -1。名前は旧正規表現と同じく2文字以上。
     */
    private static int entityEnd(String text, int amp) {
        int length = text.length();
        if (amp + 1 >= length) {
            return -1;
        }
        char first = text.charAt(amp + 1);
        int j;
        if (first == '#') {
            if (amp + 2 < length && text.charAt(amp + 2) == 'x') {
                j = amp + 3;
                while (j < length && isHexDigit(text.charAt(j))) {
                    j++;
                }
                if (j == amp + 3) {
                    return -1;
                }
            } else {
                j = amp + 2;
                while (j < length && isAsciiDigit(text.charAt(j))) {
                    j++;
                }
                if (j == amp + 2) {
                    return -1;
                }
            }
        } else if (isAsciiLetter(first)) {
            j = amp + 2;
            while (j < length && isAsciiAlnum(text.charAt(j))) {
                j++;
            }
            if (j < amp + 3) {
                return -1;
            }
        } else {
            return -1;
        }
        return j < length && text.charAt(j) == ';' ? j : -1;
    }

    /** 旧正規表現の {@code \s}（ASCII 空白）と同じ判定。 */
    private static boolean isHtmlSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    private static boolean isAsciiWordChar(char c) {
        return isAsciiAlnum(c) || c == '_';
    }

    private static boolean isAsciiAlnum(char c) {
        return isAsciiLetter(c) || isAsciiDigit(c);
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHexDigit(char c) {
        return isAsciiDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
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
