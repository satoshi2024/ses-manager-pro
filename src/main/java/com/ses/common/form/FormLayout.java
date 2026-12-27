package com.ses.common.form;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.SplitCharacter;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.DefaultSplitCharacter;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfImportedPage;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfTemplate;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import org.springframework.util.StringUtils;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 帳票共通レイアウト（#823 F-00）。請求書・見積書・注文請書・作業報告書の4帳票は
 * タイトル中央、右上の文書番号・発行日・発行者ブロック、左上の宛名ブロック、
 * 金額強調枠、明細表ヘッダ繰返し、フッタのページ番号（n / 全体）をここで共通化する。
 * 帳票固有部分は明細表と注記だけにする。
 *
 * <p>ロゴ・角印は {@link Header#logoPng()} / {@link Header#sealPng()} に呼び出し側が
 * 画像バイト列を渡した場合のみ描画する（documentIdからの取得は呼び出し側の責務）。
 */
public final class FormLayout {

    private FormLayout() {
    }

    /**
     * 帳票ヘッダの内容モデル。ラベル（title / amountLabel / dueLabel）は呼び出し側で
     * ロケール解決済みの文字列を渡す。amount が null の帳票（作業報告書等）は金額枠を出さない。
     */
    public record Header(String title, String documentNo, LocalDate issueDate,
                         AddresseeSnapshot addressee, IssuerSnapshot issuer,
                         String subject, String amountLabel, BigDecimal amount,
                         String dueLabel, LocalDate dueDate,
                         boolean draft, LocalDate reissueDate, Locale locale,
                         byte[] logoPng, byte[] sealPng) {

        public Header(String title, String documentNo, LocalDate issueDate,
                      AddresseeSnapshot addressee, IssuerSnapshot issuer,
                      String subject, String amountLabel, BigDecimal amount,
                      String dueLabel, LocalDate dueDate,
                      boolean draft, LocalDate reissueDate, Locale locale) {
            this(title, documentNo, issueDate, addressee, issuer, subject, amountLabel, amount,
                    dueLabel, dueDate, draft, reissueDate, locale, null, null);
        }

        /** ロゴ・角印の画像バイト列を差し替えた複製（取得は呼び出し側。nullは描画しない）。 */
        public Header withImages(byte[] logoPng, byte[] sealPng) {
            return new Header(title, documentNo, issueDate, addressee, issuer, subject,
                    amountLabel, amount, dueLabel, dueDate, draft, reissueDate, locale,
                    logoPng, sealPng);
        }

        /** 再発行の初回発行日を差し替えた複製（nullは初回発行で表示なし。#858）。 */
        public Header withReissueDate(LocalDate reissueDate) {
            return new Header(title, documentNo, issueDate, addressee, issuer, subject,
                    amountLabel, amount, dueLabel, dueDate, draft, reissueDate, locale,
                    logoPng, sealPng);
        }

        Locale localeOrDefault() {
            return locale == null ? Locale.JAPANESE : locale;
        }
    }

    /**
     * 帳票ロケールの正規化（#997）。出荷する文言束は
     * {@code messages}（ja）/ {@code _en} / {@code _zh_CN} / {@code _ko} の4つで、
     * 地域なしの {@code zh}（API の {@code ?lang=zh}）は束の候補に入らず
     * 基底の日本語へ落ちてしまう。ヘッダ文言・フォントは言語コード
     * {@code zh} で簡体字として扱うため、束解決だけが日本語になる
     * 食い違いが起きていた。{@code zh} 系は一律 {@code zh_CN} に寄せる
     * （繁体字の束・フォントは出荷していない）。
     * 対応言語（ja/en/zh/ko）以外（{@code ?lang=fr} 等）は日本語へ寄せる（#1252）。
     * 束だけ基底の日本語へ落ちてロケール判定は非日本語のまま残ると、
     * 法定文言の日本語併記が重なって「消費税（消費税）」になるため、
     * 日付書式・品目名等も含めて一貫して日本語で出す。
     */
    public static Locale normalizeLocale(Locale locale) {
        if (locale == null) {
            return Locale.JAPANESE;
        }
        return switch (locale.getLanguage()) {
            case "ja", "en", "ko" -> locale;
            case "zh" -> Locale.SIMPLIFIED_CHINESE;
            default -> Locale.JAPANESE;
        };
    }

    // ---- フォント ----

    public static Font titleFont(BaseFont base) {
        return new Font(base, 18, Font.BOLD);
    }

    public static Font normalFont(BaseFont base) {
        return new Font(base, 10, Font.NORMAL);
    }

    public static Font smallFont(BaseFont base) {
        return new Font(base, 9, Font.NORMAL);
    }

    public static Font boldFont(BaseFont base) {
        return new Font(base, 11, Font.BOLD);
    }

    public static Font headerFont(BaseFont base) {
        return new Font(base, 10, Font.BOLD, Color.WHITE);
    }

    // ---- 日本語行頭・行末禁則 ----

    /** 行頭に置けない文字（句読点・閉じ括弧・小書き仮名・長音など）。 */
    private static final String LINE_START_PROHIBITED =
            "。、，．・：；？！ゝゞーぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ"
                    + "）〕］｝〉》」』】〙〗’”｠»)]}）］｝";
    /** 行末に置けない文字（開き括弧）。 */
    private static final String LINE_END_PROHIBITED = "（〔［｛〈《「『【〖〘‘“｟«([{";

    /**
     * 行頭禁則付きの分割判定（#873/#874）。次文字が行頭禁則ならその手前で
     * 改行させず、開き括弧の直後でも改行させない。それ以外は既定判定に従う。
     */
    public static final SplitCharacter JAPANESE_KINSOKU = (start, current, end, cc, ck) -> {
        // current は行末になりうる文字の位置（その直後で改行する）。
        // 次文字が行頭禁則なら改行させず、current 自体が開き括弧（行末禁則）でも改行させない
        if (current + 1 < end && LINE_START_PROHIBITED.indexOf(cc[current + 1]) >= 0) {
            return false;
        }
        if (current >= start && current < end && LINE_END_PROHIBITED.indexOf(cc[current]) >= 0) {
            return false;
        }
        return DefaultSplitCharacter.DEFAULT.isSplitCharacter(start, current, end, cc, ck);
    };

    /** 途中で改行させない分割判定（金額の通貨と数字を同一行に保つ用）。 */
    public static final SplitCharacter NEVER_SPLIT = (start, current, end, cc, ck) -> false;

    /** 禁則付き Chunk。帳票本文は原則これを通す。 */
    public static Chunk chunk(String text, Font font) {
        Chunk chunk = new Chunk(nz(text), font);
        chunk.setSplitCharacter(JAPANESE_KINSOKU);
        return chunk;
    }

    /** 禁則付き Phrase（欠字がある時だけ代替フォントへ切り替える。#1515）。 */
    public static Phrase phrase(String text, Font font) {
        return PdfFontUtils.phrase(nz(text), font, JAPANESE_KINSOKU);
    }

    /** 禁則付き Paragraph（欠字がある時だけ代替フォントへ切り替える。#1515）。 */
    public static Paragraph paragraph(String text, Font font) {
        return PdfFontUtils.paragraph(nz(text), font, JAPANESE_KINSOKU);
    }

    /** 空行スペーサ（既定leading 13.5ptは大きすぎるため6ptに詰める）。 */
    public static Paragraph spacer(BaseFont base) {
        Paragraph spacer = new Paragraph(" ", smallFont(base));
        spacer.setLeading(6);
        return spacer;
    }

    /**
     * 合計・振込先・備考などのブロックを改ページで分断させない1列テーブルに包む。
     * ブロック自体が1ページを超える場合は OpenPDF が強制分割する。
     */
    public static PdfPTable keepTogether(List<Element> elements) {
        PdfPTable table = new PdfPTable(1);
        table.setWidthPercentage(100);
        table.setKeepTogether(true);
        PdfPCell cell = borderlessCell();
        for (Element element : elements) {
            cell.addElement(element);
        }
        table.addCell(cell);
        return table;
    }

    /** ラベルと値の連結。ラベル末尾のコロン後に空白が無ければ補う（備考:Foo 防止）。 */
    public static String labelled(String label, String value) {
        String l = nz(label);
        String separator = l.isEmpty() || l.endsWith(" ") || l.endsWith("　") ? "" : " ";
        return l + separator + nz(value);
    }

    /**
     * フッタ「n / 全体」の開始x。総ページ数は後埋めテンプレートのため、
     * 現在ページと同じ桁数分の幅を見込んで中央に置く（固定-10の左偏り防止 #873）。
     */
    public static float footerX(float pageWidth, float footerWidth, float digitWidth, int pageNo) {
        float totalReserve = digitWidth * String.valueOf(Math.max(1, pageNo)).length();
        return pageWidth / 2 - (footerWidth + totalReserve) / 2;
    }

    // ---- Document 生成 ----

    /** A4・共通余白の Document を作る。 */
    public static Document newDocument() {
        return new Document(PageSize.A4, 40, 40, 50, 50);
    }

    /** A4・上下余白だけ変えた Document（1枚収容が厳しい帳票用。左右は共通40pt）。 */
    public static Document newDocument(float topMargin, float bottomMargin) {
        return new Document(PageSize.A4, 40, 40, topMargin, bottomMargin);
    }

    /**
     * PdfWriter を取り付け、ページイベント（フッタ n / 全体・2ページ目以降の文書番号・
     * DRAFT透かし）とメタデータを設定する。document.open() の前に呼ぶこと。
     */
    public static PdfWriter attach(Document document, OutputStream out, Header header, BaseFont base)
            throws DocumentException {
        PdfWriter writer = PdfWriter.getInstance(document, out);
        writer.setPageEvent(new FormPageEvent(header, base));
        metadata(document, header.title(),
                header.issuer() == null ? null : header.issuer().legalName(),
                header.subject());
        return writer;
    }

    /** PDFメタデータ（Title・Author・Subject）。作成日は OpenPDF が自動で入れる。 */
    public static void metadata(Document document, String title, String author, String subject) {
        if (StringUtils.hasText(title)) {
            document.addTitle(title);
        }
        if (StringUtils.hasText(author)) {
            document.addAuthor(author);
        }
        if (StringUtils.hasText(subject)) {
            document.addSubject(subject);
        }
        document.addCreator("SES Manager Pro");
    }

    // ---- ヘッダ描画 ----

    /**
     * タイトル（中央）＋左:宛名・件名／右:文書番号・発行日・発行者ブロック＋金額強調枠を描く。
     */
    public static void addHeader(Document document, Header header, BaseFont base) throws DocumentException {
        Locale locale = header.localeOrDefault();
        Paragraph title = paragraph(nz(header.title()), titleFont(base));
        title.setAlignment(Element.ALIGN_CENTER);
        document.add(title);
        document.add(spacer(base));

        PdfPTable top = new PdfPTable(2);
        top.setWidthPercentage(100);
        top.setWidths(new float[]{1.15f, 1f});

        PdfPCell left = borderlessCell();
        for (String line : addresseeLines(header.addressee(), locale)) {
            left.addElement(paragraph(line, normalFont(base)));
        }
        if (StringUtils.hasText(header.subject())) {
            left.addElement(spacer(base));
            left.addElement(paragraph(subjectLabel(locale) + header.subject(), boldFont(base)));
        }
        top.addCell(left);

        PdfPCell right = borderlessCell();
        Paragraph meta = new Paragraph();
        meta.setAlignment(Element.ALIGN_RIGHT);
        meta.setFont(normalFont(base));
        if (StringUtils.hasText(header.documentNo())) {
            meta.add("No. " + header.documentNo() + "\n");
        }
        if (header.issueDate() != null) {
            meta.add(issueDateLabel(locale) + FormFormats.date(header.issueDate(), locale) + "\n");
        }
        if (header.reissueDate() != null) {
            meta.add(reissueText(header.reissueDate(), locale) + "\n");
        }
        right.addElement(meta);
        Image logo = imageOrNull(header.logoPng(), 120, 40);
        if (logo != null) {
            logo.setAlignment(Element.ALIGN_RIGHT);
            // 画像要素は直前段落（番号・発行日）の最終行の下端に密着して
            // 配置され、文字の下部が画像に隠れる（#995）。全帳票共通の
            // ヘッダのため、ここで間隔を空けて重なりを防ぐ。
            logo.setSpacingBefore(6);
            right.addElement(logo);
        }
        Paragraph issuerPara = new Paragraph();
        issuerPara.setAlignment(Element.ALIGN_RIGHT);
        issuerPara.setFont(normalFont(base));
        List<String> issuerLines = issuerLines(header.issuer(), locale);
        for (int i = 0; i < issuerLines.size(); i++) {
            if (i > 0) {
                issuerPara.add("\n");
            }
            issuerPara.add(phrase(issuerLines.get(i),
                    i == 0 ? boldFont(base) : normalFont(base)));
        }
        Image seal = imageOrNull(header.sealPng(), 48, 48);
        if (seal == null) {
            right.addElement(issuerPara);
        } else {
            // 角印は発行者ブロックの下に縦積みせず右横に並べ、縦空間を消費しない（#873）。
            // 社名への重ね配置は文字が読めなくなる恐れがあるため横並びに留める。
            PdfPTable issuerTable = new PdfPTable(2);
            issuerTable.setWidthPercentage(100);
            // 角印の上端も直前要素（発行日行／ロゴ）の下端に密着するため
            // ロゴと同じ間隔を空ける（#995 同型。ロゴ無しでも重なる）。
            issuerTable.setSpacingBefore(6);
            try {
                issuerTable.setWidths(new float[]{3.6f, 1f});
            } catch (DocumentException e) {
                throw new IllegalStateException(e);
            }
            PdfPCell textCell = borderlessCell();
            textCell.addElement(issuerPara);
            issuerTable.addCell(textCell);
            PdfPCell sealCell = borderlessCell();
            seal.setAlignment(Element.ALIGN_RIGHT);
            sealCell.addElement(seal);
            issuerTable.addCell(sealCell);
            right.addElement(issuerTable);
        }
        top.addCell(right);
        document.add(top);

        if (header.amount() != null) {
            document.add(spacer(base));
            addAmountBox(document, header, base);
        }
    }

    /** 金額強調枠（税込金額・末尾「-」）と右側の期限表示。 */
    public static void addAmountBox(Document document, Header header, BaseFont base) throws DocumentException {
        Locale locale = header.localeOrDefault();
        PdfPTable table = new PdfPTable(2);
        table.setWidthPercentage(100);
        // ENラベル（Order Amount (monthly, incl. tax) 等）でも通貨と金額が
        // 分断されないよう枠を広げ、収まらない場合はフォントを段階的に縮める
        table.setWidths(new float[]{1.75f, 1f});

        String amountText = FormFormats.yen(header.amount(), locale) + "-";
        float available = document.getPageSize().getWidth()
                - document.leftMargin() - document.rightMargin();
        float boxInnerWidth = available * 1.75f / 2.75f - 16;
        float fontSize = 14;
        while (fontSize > 11
                && base.getWidthPoint(nz(header.amountLabel()) + "  " + amountText, fontSize)
                        > boxInnerWidth) {
            fontSize -= 1;
        }
        Font amountFont = new Font(base, fontSize, Font.BOLD);
        Phrase amountPhrase = new Phrase();
        amountPhrase.add(phrase(nz(header.amountLabel()) + "  ", amountFont));
        Chunk amountChunk = new Chunk(amountText, amountFont);
        amountChunk.setSplitCharacter(NEVER_SPLIT);
        amountPhrase.add(amountChunk);
        PdfPCell box = new PdfPCell(amountPhrase);
        box.setBorder(Rectangle.BOX);
        box.setBorderWidth(1.5f);
        box.setPadding(8);
        table.addCell(box);

        PdfPCell due = borderlessCell();
        if (header.dueDate() != null && StringUtils.hasText(header.dueLabel())) {
            Paragraph p = paragraph(header.dueLabel() + " " + FormFormats.date(header.dueDate(), locale),
                    boldFont(base));
            p.setAlignment(Element.ALIGN_RIGHT);
            due.addElement(p);
        }
        table.addCell(due);
        document.add(table);
    }

    // ---- 明細表 ----

    /**
     * 共通スタイルの明細表。ヘッダ行はページをまたいでも繰り返す（headerRows=1）。
     * 呼び出し側はこの表へ明細セルを追加していく。
     */
    public static PdfPTable styledTable(float[] widths, String[] headers, Font headerFont, Font normalFont)
            throws DocumentException {
        PdfPTable table = new PdfPTable(widths.length);
        table.setWidthPercentage(100);
        table.setWidths(widths);
        table.setHeaderRows(1);
        for (String h : headers) {
            PdfPCell cell = new PdfPCell(phrase(nz(h), headerFont));
            cell.setBackgroundColor(new Color(52, 58, 64));
            cell.setHorizontalAlignment(Element.ALIGN_CENTER);
            cell.setPadding(6);
            table.addCell(cell);
        }
        return table;
    }

    /** 明細セル（左寄せ）。 */
    public static PdfPCell textCell(String text, Font font) {
        PdfPCell cell = new PdfPCell(phrase(nz(text), font));
        cell.setPadding(4);
        return cell;
    }

    /** 明細セル（右寄せ・金額や数量）。 */
    public static PdfPCell rightCell(String text, Font font) {
        PdfPCell cell = textCell(text, font);
        cell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        return cell;
    }

    /** 明細セル（中央寄せ）。 */
    public static PdfPCell centerCell(String text, Font font) {
        PdfPCell cell = textCell(text, font);
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        return cell;
    }

    // ---- 宛名・発行者ブロックの行組み立て（内容モデルとしてテスト可能） ----

    /**
     * 宛名ブロックの行。担当者がいれば会社名に「御中」を付けず、部署・担当者「様」を出す
     * （二重敬称にしない）。住所があれば宛名の下に出す。
     */
    public static List<String> addresseeLines(AddresseeSnapshot addressee, Locale locale) {
        List<String> lines = new ArrayList<>();
        if (addressee == null) {
            return lines;
        }
        boolean ja = isJapanese(locale);
        boolean hasContact = StringUtils.hasText(addressee.contactName());
        if (StringUtils.hasText(addressee.companyName())) {
            lines.add(addressee.companyName().trim() + (hasContact || !ja ? "" : " 御中"));
        }
        if (StringUtils.hasText(addressee.department())) {
            lines.add(addressee.department().trim() + (hasContact || !ja ? "" : " 御中"));
        }
        if (hasContact) {
            lines.add(addressee.contactName().trim() + (ja ? " 様" : ""));
        }
        String postal = StringUtils.hasText(addressee.postalCode())
                ? "〒" + addressee.postalCode().trim() + " " : "";
        if (StringUtils.hasText(addressee.address())) {
            lines.add(postal + addressee.address().trim());
        } else if (StringUtils.hasText(postal)) {
            lines.add(postal.trim());
        }
        return lines;
    }

    /** 発行者ブロックの行（名称・〒住所・TEL/FAX・登録番号・担当）。空項目は出さない。 */
    public static List<String> issuerLines(IssuerSnapshot issuer, Locale locale) {
        List<String> lines = new ArrayList<>();
        if (issuer == null) {
            return lines;
        }
        if (StringUtils.hasText(issuer.legalName())) {
            lines.add(issuer.legalName().trim());
        }
        // 住所1・2は別行にして語中折返しを減らす（建物名が2行目に来る想定）
        String postal = StringUtils.hasText(issuer.postalCode())
                ? "〒" + issuer.postalCode().trim() + " " : "";
        if (StringUtils.hasText(issuer.addressLine1())) {
            lines.add(postal + issuer.addressLine1().trim());
            if (StringUtils.hasText(issuer.addressLine2())) {
                lines.add(issuer.addressLine2().trim());
            }
        } else if (StringUtils.hasText(issuer.addressLine2())) {
            lines.add(postal + issuer.addressLine2().trim());
        } else if (StringUtils.hasText(postal)) {
            lines.add(postal.trim());
        }
        if (StringUtils.hasText(issuer.phone())) {
            lines.add("TEL " + issuer.phone().trim());
        }
        if (StringUtils.hasText(issuer.fax())) {
            lines.add("FAX " + issuer.fax().trim());
        }
        if (StringUtils.hasText(issuer.registrationNumber())) {
            lines.add(registrationLabel(locale) + issuer.registrationNumber().trim());
        }
        if (StringUtils.hasText(issuer.staffName())) {
            lines.add(contactLabel(locale) + issuer.staffName().trim());
        }
        return lines;
    }

    // ---- 内部 ----

    private static boolean isJapanese(Locale locale) {
        return locale == null || "ja".equals(locale.getLanguage());
    }

    private static String language(Locale locale) {
        return locale == null ? "ja" : locale.getLanguage();
    }

    // zh/ko のラベル区切りは全角コロンにする。ASCII コロンは同梱 Noto Sans CJK
    // サブセットの CFF 埋め込みを壊し、帳票全体が □ になる（stampReissue の説明参照）。
    private static String subjectLabel(Locale locale) {
        return switch (language(locale)) {
            case "en" -> "Subject: ";
            case "zh" -> "主题：";
            case "ko" -> "제목：";
            default -> "件名: ";
        };
    }

    private static String issueDateLabel(Locale locale) {
        return switch (language(locale)) {
            case "en" -> "Issue Date: ";
            case "zh" -> "发行日期：";
            case "ko" -> "발행일：";
            default -> "発行日: ";
        };
    }

    /**
     * 再発行表示（#858）。「再発行」と初回発行日を併記する。法定帳票の
     * 判定表示のため、非日本語ロケールでも日本語の「再発行」を併記する。
     */
    public static String reissueText(LocalDate firstIssuedDate, Locale locale) {
        String date = FormFormats.date(firstIssuedDate, locale);
        return switch (language(locale)) {
            case "en" -> "Reissued (first issued: " + date + ") 再発行";
            case "zh" -> "重新发行（首次发行日期：" + date + "）再発行";
            case "ko" -> "재발행（최초 발행일：" + date + "）再発行";
            default -> "再発行（初回発行日: " + date + "）";
        };
    }

    /** 登録番号は法定記載事項のため、非日本語でも日本語を併記する（#858項目9）。 */
    private static String registrationLabel(Locale locale) {
        return switch (language(locale)) {
            case "en" -> "Registration No.（登録番号）";
            case "zh" -> "登记编号（登録番号）";
            case "ko" -> "등록번호（登録番号）";
            default -> "登録番号 ";
        };
    }

    private static String contactLabel(Locale locale) {
        return switch (language(locale)) {
            case "en" -> "Contact: ";
            case "zh" -> "负责人：";
            case "ko" -> "담당자：";
            default -> "担当: ";
        };
    }

    /**
     * 台帳正本の写しへ再発行印を重ねる（#858。注文請書・BP注文書の
     * 再ダウンロード用。正本自体は変更しない）。1ページ目右上に印字する。
     *
     * <p>正本の全ページを {@link PdfWriter#getImportedPage} で取り込みながら
     * 新しいPDFを書き、1ページ目に印の文字を直接描く（PR #1110 review 中3）。
     * {@code PdfStamper} で正本へ後から重ねる経路は使わない。
     * ページの表示サイズ・回転（90/180/270度）・CropBox原点のずれは
     * 取り込み時の座標変換で正規化し、表示上の向きと位置を保つ。
     * 取り込みはページ内容（Form XObject）だけのため、正本の注釈・リンク・
     * フォーム項目は写らない（対象は本システム生成の帳票正本で、いずれも持たない）。
     * Title・Author・Subject・Keywords・Creator は正本から引き継ぐ。
     *
     * <p>zh/ko の印が文字化けした真因は取り込み経路ではなく、印文中の
     * ASCII コロン {@code ':'} だった。同梱 Noto Sans CJK サブセット
     * （CIDキー付きCFF）では {@code ':'} と {@code ';'} のグリフを含むと
     * OpenPDF のCFFサブセット埋め込みが壊れ、どの生成経路でも漢字・
     * ハングルが □ になる（実測: PdfWriter 直接生成・overlay・本方式の
     * いずれも ASCII コロン入りは埋め込みフォントが読めず、全角コロン
     * {@code '：'} では正常）。そのため zh/ko のラベル・印文は全角コロンを使う。
     * テキスト抽出は ToUnicode 経由で正しく読めるため、抽出検査では見つからない。
     */
    public static byte[] stampReissue(byte[] pdf, LocalDate firstIssuedDate,
                                      Locale locale, BaseFont base) throws Exception {
        String text = reissueText(firstIssuedDate, locale);
        PdfReader reader = new PdfReader(pdf);
        try {
            if (reader.getNumberOfPages() < 1) {
                throw new IllegalArgumentException("再発行印を重ねる正本にページがありません");
            }
            Rectangle firstDisplay = reader.getPageSizeWithRotation(1);
            Document document = new Document(
                    new Rectangle(firstDisplay.getWidth(), firstDisplay.getHeight()), 0, 0, 0, 0);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            PdfWriter writer = PdfWriter.getInstance(document, out);
            copyMetadata(reader, document);
            document.open();
            try {
                for (int pageNo = 1; pageNo <= reader.getNumberOfPages(); pageNo++) {
                    Rectangle display = reader.getPageSizeWithRotation(pageNo);
                    document.setPageSize(new Rectangle(display.getWidth(), display.getHeight()));
                    if (pageNo > 1) {
                        document.newPage();
                    }
                    // 流し込み要素が無いため、空ページとして捨てられないようにする
                    writer.setPageEmpty(false);
                    PdfContentByte canvas = writer.getDirectContent();
                    addImportedPage(canvas, writer.getImportedPage(reader, pageNo),
                            reader.getCropBox(pageNo), reader.getPageRotation(pageNo));
                    if (pageNo == 1) {
                        ColumnText.showTextAligned(canvas, Element.ALIGN_RIGHT,
                                phrase(text, new Font(base, 10)),
                                display.getWidth() - 42, display.getHeight() - 30, 0);
                    }
                }
            } finally {
                document.close();
            }
            return out.toByteArray();
        } finally {
            reader.close();
        }
    }

    /**
     * 取り込んだ正本ページを表示座標へ置く。取り込みテンプレートは
     * CropBox原点を (0,0) へ正規化済みのため、回転だけを座標変換で戻す。
     * 回転は表示上の時計回り（PDFの /Rotate）で、90度では正本の上辺が右辺になる。
     */
    private static void addImportedPage(PdfContentByte canvas, PdfImportedPage page,
                                        Rectangle cropBox, int rotation) {
        int normalized = ((rotation % 360) + 360) % 360;
        switch (normalized) {
            case 90 -> canvas.addTemplate(page, 0, -1, 1, 0, 0, cropBox.getWidth());
            case 180 -> canvas.addTemplate(page, -1, 0, 0, -1,
                    cropBox.getWidth(), cropBox.getHeight());
            case 270 -> canvas.addTemplate(page, 0, 1, -1, 0, cropBox.getHeight(), 0);
            default -> canvas.addTemplate(page, 1, 0, 0, 1, 0, 0);
        }
    }

    /** 正本の文書情報を写しへ引き継ぐ（作成・更新日時は再発行時点のものになる）。 */
    private static void copyMetadata(PdfReader reader, Document document) {
        java.util.Map<String, String> info = reader.getInfo();
        if (info == null) {
            document.addCreator("SES Manager Pro");
            return;
        }
        if (StringUtils.hasText(info.get("Title"))) {
            document.addTitle(info.get("Title"));
        }
        if (StringUtils.hasText(info.get("Author"))) {
            document.addAuthor(info.get("Author"));
        }
        if (StringUtils.hasText(info.get("Subject"))) {
            document.addSubject(info.get("Subject"));
        }
        if (StringUtils.hasText(info.get("Keywords"))) {
            document.addKeywords(info.get("Keywords"));
        }
        document.addCreator(StringUtils.hasText(info.get("Creator"))
                ? info.get("Creator") : "SES Manager Pro");
    }

    private static PdfPCell borderlessCell() {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.NO_BORDER);
        cell.setPadding(0);
        return cell;
    }

    private static Image imageOrNull(byte[] png, float maxWidth, float maxHeight) {
        if (png == null || png.length == 0) {
            return null;
        }
        try {
            Image image = Image.getInstance(png);
            image.scaleToFit(maxWidth, maxHeight);
            return image;
        } catch (Exception e) {
            // 画像が壊れていても帳票自体は出す（ロゴ・角印は任意項目）
            return null;
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * フッタ「n / 全体」（総ページは PdfTemplate で後埋め）、2ページ目以降右上の文書番号、
     * DRAFT透かし。
     */
    static final class FormPageEvent extends PdfPageEventHelper {
        private final Header header;
        private final BaseFont base;
        private PdfTemplate totalTemplate;

        FormPageEvent(Header header, BaseFont base) {
            this.header = header;
            this.base = base;
        }

        @Override
        public void onOpenDocument(PdfWriter writer, Document document) {
            totalTemplate = writer.getDirectContent().createTemplate(40, 14);
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            PdfContentByte cb = writer.getDirectContent();
            Rectangle page = document.getPageSize();
            int pageNo = writer.getPageNumber();

            if (header.draft()) {
                cb.saveState();
                com.lowagie.text.pdf.PdfGState gs = new com.lowagie.text.pdf.PdfGState();
                gs.setFillOpacity(0.12f);
                cb.setGState(gs);
                cb.setColorFill(Color.GRAY);
                cb.beginText();
                cb.setFontAndSize(base, 72);
                cb.showTextAligned(Element.ALIGN_CENTER, "DRAFT",
                        page.getWidth() / 2, page.getHeight() / 2, 45);
                cb.endText();
                cb.restoreState();
            }

            cb.saveState();
            cb.setFontAndSize(base, 9);
            cb.setColorFill(Color.DARK_GRAY);
            String footer = pageNo + " / ";
            float footerWidth = base.getWidthPoint(footer, 9);
            float x = footerX(page.getWidth(), footerWidth, base.getWidthPoint("8", 9), pageNo);
            cb.beginText();
            cb.setTextMatrix(x, 28);
            cb.showText(footer);
            cb.endText();
            cb.addTemplate(totalTemplate, x + footerWidth, 28);

            if (pageNo >= 2 && StringUtils.hasText(header.documentNo())) {
                ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT,
                        new Phrase(header.documentNo(), new Font(base, 9, Font.NORMAL, Color.DARK_GRAY)),
                        page.getWidth() - document.rightMargin(), page.getHeight() - 32, 0);
            }
            cb.restoreState();
        }

        @Override
        public void onCloseDocument(PdfWriter writer, Document document) {
            if (totalTemplate != null) {
                totalTemplate.beginText();
                totalTemplate.setFontAndSize(base, 9);
                totalTemplate.setColorFill(Color.DARK_GRAY);
                totalTemplate.setTextMatrix(0, 0);
                // onCloseDocument 時点の pageNumber は総ページ数+1
                totalTemplate.showText(String.valueOf(writer.getPageNumber() - 1));
                totalTemplate.endText();
            }
        }
    }
}
