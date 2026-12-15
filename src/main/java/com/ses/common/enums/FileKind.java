package com.ses.common.enums;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * アップロード可能なファイル種別。
 * 拡張子ホワイトリスト・最大サイズを保持し、拡張子/MIME/実体構造を組で検証する。
 */
public enum FileKind {

    /** スキルシート: pdf / xlsx / xls / docx、最大10MB（xls はマクロ・埋め込みオブジェクト・暗号化の無いものだけ） */
    SKILL_SHEET(
            List.of("pdf", "xlsx", "xls", "docx"),
            10L * 1024 * 1024),

    /** 顔写真: png / jpg / jpeg、最大2MB */
    PHOTO(
            List.of("png", "jpg", "jpeg"),
            2L * 1024 * 1024),

    /** 案件メール: eml / txt、最大10MB */
    PROJECT_EMAIL(
            List.of("eml", "txt"),
            10L * 1024 * 1024),

    /** 外部要員メール: eml / txt、最大10MB */
    BP_EMAIL(
            List.of("eml", "txt"),
            10L * 1024 * 1024),

    /**
     * 電子契約の署名済みPDF・合意締結証明書（HFP-02-06）。
     * 公式body上限50MBを自システム上限とする。SKILL_SHEETを代用しない。
     */
    CONTRACT_PDF(
            List.of("pdf"),
            50L * 1024 * 1024),

    /** import center用raw CSV。内容の上限はsource body 64MiB。 */
    IMPORT(
            List.of("csv"),
            64L * 1024 * 1024),

    /**
     * NF07 DSAR の開示 package（server が生成する JSON。NF07-A2b）。利用者の upload は受け付けない
     * （{@link #isServerGeneratedOnly()}。{@code FileApiController} が拒否する）。
     */
    PRIVACY_EXPORT(
            List.of("json"),
            32L * 1024 * 1024);

    /**
     * 撤去した種別のうち、専用の経路だけで読んでいたもの（機能の開放の署名の文書。ENT-FE-C4）。enum から消えたため名前だけを持つ。古い
     * metadata の行（{@code t_file_security_metadata.file_kind}）が残る DB がある。enum に無い種別名を全て含めてはならない
     * （{@code CONTRACT_DOCUMENT} のように、enum に無いまま使っている現役の種別がある）。
     */
    public static final Set<String> RETIRED_DEDICATED_KINDS = Set.of("FEATURE_SIGN_OFF");

    /**
     * 証憑画像（{@link #isEvidenceContentAllowed}）の寸法上限。スマホの高画素撮影（約5000万画素、
     * 8160×6120 程度）や A3 の 600dpi scan（7016×9920、約7000万画素）は通し、それを超える宣言寸法
     * （小さい file に巨大な寸法を書く decompression bomb の類）だけを弾く値。検証自体は header しか
     * 読まないため server の memory は寸法に比例しないが、開く側の viewer を守るために上限を置く。
     * プロジェクトに既存の画像寸法の上限が無いため、ここで初めて定める。
     */
    private static final int EVIDENCE_IMAGE_MAX_SIDE = 16_384;
    private static final long EVIDENCE_IMAGE_MAX_PIXELS = 100_000_000L;

    /** {@link #genericPathRefusedNames()} の値。 */
    private static final Set<String> GENERIC_PATH_REFUSED = Stream.concat(
            Arrays.stream(values()).filter(FileKind::isServerGeneratedOnly).map(Enum::name),
            RETIRED_DEDICATED_KINDS.stream()).collect(Collectors.toUnmodifiableSet());

    private final Set<String> allowedExtensions;
    /** 表示用の許可拡張子（宣言順。Set.of の反復順は実行ごとに変わるため、案内文言の並びを固定する。#548） */
    private final List<String> allowedExtensionsInOrder;
    private final long maxBytes;

    FileKind(List<String> allowedExtensions, long maxBytes) {
        this.allowedExtensions = Set.copyOf(allowedExtensions);
        this.allowedExtensionsInOrder = List.copyOf(allowedExtensions);
        this.maxBytes = maxBytes;
    }

    public boolean isExtensionAllowed(String ext) {
        return ext != null && allowedExtensions.contains(ext.toLowerCase());
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    /**
     * server が生成する file だけの種別か。汎用の upload（{@code FileApiController}）は 403 で拒否し、汎用の {@code load}・{@code rescan} は
     * metadata の種別で 403 にし、scan が CLEAN でなければ実体を残さない。読むのは種別の一致を要する
     * {@code FileStorageService#loadServerGenerated} だけ。
     */
    public boolean isServerGeneratedOnly() {
        return this == PRIVACY_EXPORT;
    }

    /**
     * 汎用の経路（取得・再 scan・file の一覧）で扱わない種別の、metadata の {@code file_kind} の値: server が生成する種別と、撤去した専用の
     * 種別（{@link #RETIRED_DEDICATED_KINDS}）。種別で絞る所は、enum の値だけを数えずにこの一覧を使う。
     */
    public static Set<String> genericPathRefusedNames() {
        return GENERIC_PATH_REFUSED;
    }

    /** Content-Typeは明示必須。拡張子と完全一致する組だけを許可する。 */
    public boolean isContentTypeAllowed(String extension, String contentType) {
        if (extension == null || contentType == null || contentType.isBlank()) {
            return false;
        }
        String ext = extension.toLowerCase(Locale.ROOT);
        String ct = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "pdf" -> ct.equals("application/pdf");
            case "docx" -> ct.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
            case "xlsx" -> ct.equals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            case "xls" -> ct.equals("application/vnd.ms-excel");
            case "png" -> ct.equals("image/png");
            case "jpg", "jpeg" -> ct.equals("image/jpeg");
            case "eml" -> ct.equals("message/rfc822");
            case "txt" -> ct.equals("text/plain");
            case "csv" -> ct.equals("text/csv");
            case "json" -> ct.equals("application/json");
            default -> false;
        };
    }

    /** 拡張子ごとの最低限のmagic byteを検証し、偽装拡張子を拒否する。 */
    public boolean isMagicBytesAllowed(String extension, byte[] data) {
        if (extension == null || data == null || data.length == 0) {
            return false;
        }
        String ext = extension.toLowerCase();
        return switch (ext) {
            case "pdf" -> isPdf(data);
            case "png", "jpg", "jpeg" -> isDecodedImage(ext, data);
            case "docx", "xlsx" -> isOoxml(ext, data);
            case "xls" -> isLegacyXls(data);
            case "eml", "txt" -> isText(data);
            case "csv" -> isText(data) && !(data.length >= 2 && data[0] == 'P' && data[1] == 'K');
            case "json" -> isText(data) && data[0] == '{';
            default -> false;
        };
    }

    /**
     * 領収書・資格証憑・検収書など、文書台帳へ登録する証憑（pdf / png / jpg / jpeg）の実体検証。
     *
     * <p>{@link #isMagicBytesAllowed}（PHOTO の顔写真・SKILL_SHEET・CONTRACT_PDF 等、汎用の file 保存の
     * 基線）は画像の完全デコードと末尾一致（JPEG は FFD9、PNG は IEND、PDF は末尾の {@code %%EOF}）まで
     * 求めるが、証憑にそのまま課すと正当な file を拒否する。スマホの JPEG は末尾に付加データを持つことが
     * 多く（Samsung のトレーラ、Pixel の Motion Photo の動画等）、末尾に余分なバイトがある PDF も普通に
     * 開ける。加えて最大 10MB の画像を寸法上限なしで全デコードすると memory 負荷が大きい。そこで証憑は
     * 次の範囲に留める（#474・#586・#595 の「拡張子・MIME の偽装をサーバーで拒否する」が目的で、完全な
     * 構造検証までは issue の範囲外）。
     *
     * <ul>
     *   <li>拡張子と先頭シグネチャが一致すること。PDF は {@code %PDF-}、PNG は 8 バイトのシグネチャ、
     *       JPEG は {@code FFD8FF} を file の先頭に求めるため、実行 file（MZ・ELF）や script
     *       （{@code #!}）・HTML を改名したもの、PNG を {@code .jpg} にしたような形式違いはここで落ちる。</li>
     *   <li>PDF は {@code %%EOF} が file 内のどこかにあること。末尾 1024 バイト内や末尾一致までは求めない
     *       （末尾の余分なバイトを許す）代わり、header だけの切り捨て・偽 PDF は拒否する。</li>
     *   <li>画像は {@link ImageReader} で header の寸法だけを読み（画素はデコードしない）、形式が拡張子と
     *       一致し、寸法が {@link #EVIDENCE_IMAGE_MAX_SIDE}・{@link #EVIDENCE_IMAGE_MAX_PIXELS} 以内である
     *       こと。header が壊れていて寸法を読めないものは拒否する。末尾の付加データは見ない。</li>
     * </ul>
     *
     * <p>末尾データを許す分、画像の後ろに別データが付いた polyglot は通り得るが、証憑は登録時に文書台帳の
     * virus scan（CLEAN 以外は fail-closed で拒否）を通り、取得時の Content-Type は検証済みの
     * pdf / png / jpeg の組に限られる（検収書・資格証憑は attachment）ため、HTML や script として
     * 解釈される経路は無い。顔写真など汎用の保存は従来どおり {@link #isMagicBytesAllowed} の厳しい
     * 基線のまま変えない。
     */
    public static boolean isEvidenceContentAllowed(String extension, byte[] data) {
        if (extension == null || data == null || data.length == 0) {
            return false;
        }
        return switch (extension.toLowerCase(Locale.ROOT)) {
            case "pdf" -> startsWith(data, new byte[]{0x25, 0x50, 0x44, 0x46, 0x2D})
                    && indexOf(data, new byte[]{0x25, 0x25, 0x45, 0x4F, 0x46}) >= 5;
            case "png" -> startsWith(data, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A})
                    && isEvidenceImageHeader("png", data);
            case "jpg", "jpeg" -> startsWith(data, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})
                    && isEvidenceImageHeader("jpeg", data);
            default -> false;
        };
    }

    /** 画像の header だけから形式と寸法を確かめる。画素はデコードしないため、寸法が大きくても memory を使わない。 */
    private static boolean isEvidenceImageHeader(String expectedFormat, byte[] data) {
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            if (stream == null) {
                return false;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                return false;
            }
            ImageReader reader = readers.next();
            try {
                if (!reader.getFormatName().equalsIgnoreCase(expectedFormat)) {
                    return false;
                }
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                return width > 0 && height > 0
                        && width <= EVIDENCE_IMAGE_MAX_SIDE && height <= EVIDENCE_IMAGE_MAX_SIDE
                        && (long) width * height <= EVIDENCE_IMAGE_MAX_PIXELS;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static int indexOf(byte[] data, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= data.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static boolean isPdf(byte[] data) {
        if (!startsWith(data, new byte[]{0x25, 0x50, 0x44, 0x46, 0x2D})) {
            return false;
        }
        String tail = new String(data, Math.max(0, data.length - 1024), Math.min(data.length, 1024),
                StandardCharsets.ISO_8859_1);
        int eof = tail.lastIndexOf("%%EOF");
        return eof >= 0 && tail.substring(eof + 5).trim().isEmpty();
    }

    private static boolean isDecodedImage(String extension, byte[] data) {
        boolean cleanEnd = "png".equals(extension)
                ? endsWith(data, new byte[]{0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
                (byte) 0xAE, 0x42, 0x60, (byte) 0x82})
                : endsWith(data, new byte[]{(byte) 0xFF, (byte) 0xD9});
        if (!cleanEnd) {
            return false;
        }
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            if (stream == null) {
                return false;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                return false;
            }
            ImageReader reader = readers.next();
            try {
                String expected = "png".equals(extension) ? "png" : "jpeg";
                if (!reader.getFormatName().equalsIgnoreCase(expected)) {
                    return false;
                }
                reader.setInput(stream, true, true);
                return reader.getWidth(0) > 0 && reader.getHeight(0) > 0 && reader.read(0) != null;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static boolean isOoxml(String extension, byte[] data) {
        if (!startsWith(data, new byte[]{0x50, 0x4B, 0x03, 0x04}) || !hasCleanZipEnd(data)) {
            return false;
        }
        Set<String> entries = new HashSet<>();
        String contentTypes = null;
        long total = 0;
        int count = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (++count > 1000 || name == null || name.startsWith("/") || name.contains("\\")
                        || name.contains("../") || name.contains("/../") || isExecutableArchiveEntry(name)) {
                    return false;
                }
                entries.add(name);
                ByteArrayOutputStream captured = "[Content_Types].xml".equals(name)
                        ? new ByteArrayOutputStream() : null;
                int read;
                while ((read = zip.read(buffer)) != -1) {
                    total += read;
                    if (total > 40L * 1024 * 1024) {
                        return false;
                    }
                    if (captured != null) {
                        if (captured.size() + read > 1024 * 1024) {
                            return false;
                        }
                        captured.write(buffer, 0, read);
                    }
                }
                if (captured != null) {
                    contentTypes = captured.toString(StandardCharsets.UTF_8);
                }
                zip.closeEntry();
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        if (!entries.contains("[Content_Types].xml") || !entries.contains("_rels/.rels")
                || contentTypes == null) {
            return false;
        }
        boolean hasWord = entries.contains("word/document.xml");
        boolean hasExcel = entries.contains("xl/workbook.xml");
        if (hasWord == hasExcel) {
            return false;
        }
        // 外部リンク（DDE を含む）を持つブックは受け付けない。ダウンロードした人が Excel で開くと
        // 外部参照の更新や DDE 実行を求められるため。スキルシートは自己完結しているべきものとして扱う
        if ("xlsx".equals(extension)
                && entries.stream().anyMatch(name -> name.startsWith("xl/externalLinks/"))) {
            return false;
        }
        return "docx".equals(extension)
                ? hasWord && contentTypes.contains("wordprocessingml.document.main+xml")
                : hasExcel && contentTypes.contains("spreadsheetml.sheet.main+xml");
    }

    /**
     * 旧形式の Excel（BIFF8、OLE2 の複合文書）か。{@code Workbook} ストリームがあり、VBA マクロ・
     * 埋め込みオブジェクト・暗号化・Word 文書のストリームが無いものだけを通す。
     */
    private static boolean isLegacyXls(byte[] data) {
        if (!startsWith(data, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
                (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1})) {
            return false;
        }
        try (org.apache.poi.poifs.filesystem.POIFSFileSystem fs =
                     new org.apache.poi.poifs.filesystem.POIFSFileSystem(new ByteArrayInputStream(data))) {
            org.apache.poi.poifs.filesystem.DirectoryNode root = fs.getRoot();
            if (!root.hasEntry("Workbook")) {
                return false;
            }
            for (org.apache.poi.poifs.filesystem.Entry entry : root) {
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.startsWith("_vba_project") || lower.equals("macros") || lower.equals("objectpool")
                        || lower.startsWith("mbd") || lower.equals("encryptedpackage") || lower.equals("encryptioninfo")
                        || lower.equals("worddocument") || lower.equals("\u0001ole10native")) {
                    return false;
                }
            }
            // 暗号化（FILEPASS）・Excel 4.0 マクロシート・Auto_Open 等は Workbook ストリームの中にあるため、
            // OLE のエントリ名だけでは見えない。BIFF レコードを走査して弾く
            return isWorkbookStreamClean(root);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Workbook ストリームの BIFF レコードを走査し、暗号化・マクロシート・自動実行の定義名・外部リンク（DDE を含む）が無いことを確かめる。
     * レコードの並びが壊れているものは Excel として扱わない。
     */
    private static boolean isWorkbookStreamClean(org.apache.poi.poifs.filesystem.DirectoryNode root) throws IOException {
        org.apache.poi.poifs.filesystem.DocumentEntry workbook =
                (org.apache.poi.poifs.filesystem.DocumentEntry) root.getEntry("Workbook");
        byte[] stream;
        try (org.apache.poi.poifs.filesystem.DocumentInputStream in =
                     new org.apache.poi.poifs.filesystem.DocumentInputStream(workbook)) {
            stream = in.readAllBytes();
        }
        int offset = 0;
        boolean sawBof = false;
        while (offset + 4 <= stream.length) {
            int sid = (stream[offset] & 0xFF) | ((stream[offset + 1] & 0xFF) << 8);
            int length = (stream[offset + 2] & 0xFF) | ((stream[offset + 3] & 0xFF) << 8);
            int data = offset + 4;
            if (data + length > stream.length) {
                return false;
            }
            switch (sid) {
                case 0x0809 -> sawBof = true; // BOF
                case 0x002F -> {
                    return false; // FILEPASS: 暗号化（RC4 等）
                }
                case 0x0085 -> { // BOUNDSHEET: 6 バイト目がシート種別（1=Excel 4.0 マクロ、6=VB モジュール）
                    if (length >= 6 && (stream[data + 5] == 0x01 || stream[data + 5] == 0x06)) {
                        return false;
                    }
                }
                case 0x0018 -> { // NAME: Auto_Open 等の自動実行の定義名
                    if (isAutoRunName(stream, data, length)) {
                        return false;
                    }
                }
                case 0x01AE -> { // SUPBOOK: 外部ブック・DDE・アドインへの参照先
                    if (isExternalSupBook(stream, data, length)) {
                        return false;
                    }
                }
                case 0x0023 -> { // EXTERNNAME: DDE / OLE リンクの項目
                    if (length >= 2 && (stream[data] & 0x1E) != 0) {
                        return false;
                    }
                }
                default -> {
                }
            }
            offset = data + length;
        }
        return sawBof;
    }


    /**
     * SUPBOOK が外部参照（外部ブック・DDE/OLE・アドイン）か。
     * 自ブック参照（cch=0x0401）は通常の xls にも入るため通す。同シート参照（virtPath が
     * U+0000 で始まる）と未使用スロット（空白 1 文字）も外部参照ではないので通す。
     * それ以外の virtPath を持つものは、Excel で開いたときに外部参照の更新や
     * DDE 実行（=cmd|'/c ...'!A0 等）を求められるため受け付けない。
     */
    private static boolean isExternalSupBook(byte[] stream, int data, int length) {
        if (length < 4) {
            return true; // 壊れたレコードは安全側に倒す
        }
        int cch = (stream[data + 2] & 0xFF) | ((stream[data + 3] & 0xFF) << 8);
        if (cch == 0x0401) {
            return false; // 自ブック参照
        }
        if (cch < 1 || cch > 0xFF) {
            return true; // アドイン参照（0x3A01）や未知の種別
        }
        if (length < 6) {
            return true;
        }
        boolean unicode = (stream[data + 4] & 0x01) != 0;
        int first = stream[data + 5] & 0xFF;
        if (unicode && length >= 7) {
            first |= (stream[data + 6] & 0xFF) << 8;
        }
        return first != 0 && !(cch == 1 && first == ' ');
    }

    /** NAME レコードの定義名が Auto_Open / Auto_Close / Auto_Activate / Auto_Deactivate か。 */
    private static boolean isAutoRunName(byte[] stream, int data, int length) {
        // BIFF8 NAME: ヘッダ 14 バイトの後に、文字コードのフラグ 1 バイトと定義名が続く
        if (length < 15) {
            return false;
        }
        int nameLength = stream[data + 3] & 0xFF;
        // 組み込み名（grbit の fBuiltin ビット 0x0020）は名前が文字列でなく 1 バイトのコードで入る。
        // Auto_Open=0x01、Auto_Close=0x02、Auto_Activate=0x0A、Auto_Deactivate=0x0B。
        // 通常の BIFF8 ではこちらが標準の入り方なので、文字列比較だけでは捕まえられない
        int grbit = (stream[data] & 0xFF) | ((stream[data + 1] & 0xFF) << 8);
        if ((grbit & 0x0020) != 0 && nameLength >= 1) {
            int code = stream[data + 15] & 0xFF;
            return code == 0x01 || code == 0x02 || code == 0x0A || code == 0x0B;
        }
        boolean unicode = (stream[data + 14] & 0x01) != 0;
        int nameStart = data + 15;
        int bytesPerChar = unicode ? 2 : 1;
        if (nameStart + nameLength * bytesPerChar > data + length) {
            return false;
        }
        StringBuilder name = new StringBuilder(nameLength);
        for (int i = 0; i < nameLength; i++) {
            name.append((char) (stream[nameStart + i * bytesPerChar] & 0xFF));
        }
        String normalized = name.toString().toLowerCase(Locale.ROOT);
        return normalized.equals("auto_open") || normalized.equals("auto_close")
                || normalized.equals("auto_activate") || normalized.equals("auto_deactivate");
    }

    private static boolean isExecutableArchiveEntry(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".exe") || lower.endsWith(".dll") || lower.endsWith(".js")
                || lower.endsWith(".vbs") || lower.endsWith("vbaproject.bin")
                || lower.contains("/embeddings/") || lower.contains("/oleobjects/");
    }

    private static boolean hasCleanZipEnd(byte[] data) {
        int first = Math.max(0, data.length - 65557);
        for (int i = data.length - 22; i >= first; i--) {
            if ((data[i] & 0xFF) == 0x50 && (data[i + 1] & 0xFF) == 0x4B
                    && (data[i + 2] & 0xFF) == 0x05 && (data[i + 3] & 0xFF) == 0x06) {
                int commentLength = (data[i + 20] & 0xFF) | ((data[i + 21] & 0xFF) << 8);
                return i + 22 + commentLength == data.length;
            }
        }
        return false;
    }

    private static boolean startsWith(byte[] data, byte[] signature) {
        if (data.length < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if (data[i] != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean endsWith(byte[] data, byte[] signature) {
        if (data.length < signature.length) {
            return false;
        }
        int offset = data.length - signature.length;
        for (int i = 0; i < signature.length; i++) {
            if (data[offset + i] != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean isText(byte[] data) {
        for (byte value : data) {
            if (value == 0) {
                return false;
            }
        }
        return true;
    }

    public String allowedExtensionsLabel() {
        return String.join(", ", allowedExtensionsInOrder);
    }
}
