package com.ses.common.form;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfTemplate;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import org.springframework.util.StringUtils;

import java.awt.Color;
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

        Locale localeOrDefault() {
            return locale == null ? Locale.JAPANESE : locale;
        }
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

    // ---- Document 生成 ----

    /** A4・共通余白の Document を作る。 */
    public static Document newDocument() {
        return new Document(PageSize.A4, 40, 40, 50, 50);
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
        Paragraph title = new Paragraph(nz(header.title()), titleFont(base));
        title.setAlignment(Element.ALIGN_CENTER);
        document.add(title);
        document.add(new Paragraph(" ", smallFont(base)));

        PdfPTable top = new PdfPTable(2);
        top.setWidthPercentage(100);
        top.setWidths(new float[]{1.15f, 1f});

        PdfPCell left = borderlessCell();
        for (String line : addresseeLines(header.addressee(), locale)) {
            left.addElement(new Paragraph(line, normalFont(base)));
        }
        if (StringUtils.hasText(header.subject())) {
            left.addElement(new Paragraph(" ", smallFont(base)));
            left.addElement(new Paragraph(subjectLabel(locale) + header.subject(), boldFont(base)));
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
            meta.add(reissueLabel(locale) + FormFormats.date(header.reissueDate(), locale) + "\n");
        }
        right.addElement(meta);
        Image logo = imageOrNull(header.logoPng(), 120, 40);
        if (logo != null) {
            logo.setAlignment(Element.ALIGN_RIGHT);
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
            issuerPara.add(new Phrase(issuerLines.get(i),
                    i == 0 ? boldFont(base) : normalFont(base)));
        }
        right.addElement(issuerPara);
        Image seal = imageOrNull(header.sealPng(), 56, 56);
        if (seal != null) {
            seal.setAlignment(Element.ALIGN_RIGHT);
            right.addElement(seal);
        }
        top.addCell(right);
        document.add(top);

        if (header.amount() != null) {
            document.add(new Paragraph(" ", smallFont(base)));
            addAmountBox(document, header, base);
        }
    }

    /** 金額強調枠（税込金額・末尾「-」）と右側の期限表示。 */
    public static void addAmountBox(Document document, Header header, BaseFont base) throws DocumentException {
        Locale locale = header.localeOrDefault();
        PdfPTable table = new PdfPTable(2);
        table.setWidthPercentage(100);
        table.setWidths(new float[]{1.4f, 1f});

        PdfPCell box = new PdfPCell(new Phrase(
                nz(header.amountLabel()) + "  " + FormFormats.yen(header.amount(), locale) + "-",
                new Font(base, 14, Font.BOLD)));
        box.setBorder(Rectangle.BOX);
        box.setBorderWidth(1.5f);
        box.setPadding(8);
        table.addCell(box);

        PdfPCell due = borderlessCell();
        if (header.dueDate() != null && StringUtils.hasText(header.dueLabel())) {
            Paragraph p = new Paragraph(header.dueLabel() + " " + FormFormats.date(header.dueDate(), locale),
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
            PdfPCell cell = new PdfPCell(new Phrase(nz(h), headerFont));
            cell.setBackgroundColor(new Color(52, 58, 64));
            cell.setHorizontalAlignment(Element.ALIGN_CENTER);
            cell.setPadding(6);
            table.addCell(cell);
        }
        return table;
    }

    /** 明細セル（左寄せ）。 */
    public static PdfPCell textCell(String text, Font font) {
        PdfPCell cell = new PdfPCell(new Phrase(nz(text), font));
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
        boolean en = isEnglish(locale);
        boolean hasContact = StringUtils.hasText(addressee.contactName());
        if (StringUtils.hasText(addressee.companyName())) {
            lines.add(addressee.companyName().trim() + (hasContact || en ? "" : " 御中"));
        }
        if (StringUtils.hasText(addressee.department())) {
            lines.add(addressee.department().trim() + (hasContact || en ? "" : " 御中"));
        }
        if (hasContact) {
            lines.add(addressee.contactName().trim() + (en ? "" : " 様"));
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
        boolean en = isEnglish(locale);
        if (StringUtils.hasText(issuer.legalName())) {
            lines.add(issuer.legalName().trim());
        }
        String address = issuer.addressLine();
        if (StringUtils.hasText(address)) {
            String postal = StringUtils.hasText(issuer.postalCode())
                    ? "〒" + issuer.postalCode().trim() + " " : "";
            lines.add(postal + address.trim());
        } else if (StringUtils.hasText(issuer.postalCode())) {
            lines.add("〒" + issuer.postalCode().trim());
        }
        if (StringUtils.hasText(issuer.phone())) {
            lines.add("TEL " + issuer.phone().trim());
        }
        if (StringUtils.hasText(issuer.fax())) {
            lines.add("FAX " + issuer.fax().trim());
        }
        if (StringUtils.hasText(issuer.registrationNumber())) {
            lines.add((en ? "Registration No. " : "登録番号 ") + issuer.registrationNumber().trim());
        }
        if (StringUtils.hasText(issuer.staffName())) {
            lines.add((en ? "Contact: " : "担当: ") + issuer.staffName().trim());
        }
        return lines;
    }

    // ---- 内部 ----

    private static boolean isEnglish(Locale locale) {
        return locale != null && "en".equals(locale.getLanguage());
    }

    private static String subjectLabel(Locale locale) {
        return isEnglish(locale) ? "Subject: " : "件名: ";
    }

    private static String issueDateLabel(Locale locale) {
        return isEnglish(locale) ? "Issue Date: " : "発行日: ";
    }

    private static String reissueLabel(Locale locale) {
        return isEnglish(locale) ? "Reissued: " : "再発行: ";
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
            float x = page.getWidth() / 2 - footerWidth / 2 - 10;
            cb.beginText();
            cb.setTextMatrix(x, 28);
            cb.showText(footer);
            cb.endText();
            cb.addTemplate(totalTemplate, x + footerWidth, 28);

            if (pageNo >= 2 && StringUtils.hasText(header.documentNo())) {
                ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT,
                        new Phrase(header.documentNo(), new Font(base, 9, Font.NORMAL, Color.DARK_GRAY)),
                        page.getWidth() - 40, page.getHeight() - 32, 0);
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
