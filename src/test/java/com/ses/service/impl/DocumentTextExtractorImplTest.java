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

    /** #1703: base64 本文と符号化された件名・差出人を復号して抽出する（架空データ）。 */
    @Test
    void extract_eml_decodesBase64BodyAndEncodedHeaders() {
        String eml = """
                From: =?UTF-8?B?5p6256m6IOWkqumDjg==?= <taro@example.invalid>
                To: sales@example.invalid
                Subject: =?UTF-8?B?44CQ5p6256m65qGI5Lu244CRSmF2YemWi+eZuuOBruOBlOe0ueS7iw==?=
                MIME-Version: 1.0
                Content-Type: text/plain; charset=UTF-8
                Content-Transfer-Encoding: base64

                44GK5LiW6Kmx44Gr44Gq44Gj44Gm44GK44KK44G+44GZ44CCCuaetuepuuOBruahiOS7tuOB
                p+OBmeOAgkphdmEgLyBTcHJpbmcgQm9vdOOAgeaciOmhjTgw5LiH5YaG44CB5Yuk5YuZ5Zyw
                44Gv5p6256m65biC44Gn44GZ44CCCg==
                """;
        String text = extractBytes("project.eml", "eml", eml);
        assertTrue(text.contains("件名: 【架空案件】Java開発のご紹介"), text);
        assertTrue(text.contains("差出人: 架空 太郎 <taro@example.invalid>"), text);
        assertTrue(text.contains("架空の案件です。Java / Spring Boot、月額80万円、勤務地は架空市です。"), text);
        assertFalse(text.contains("=?UTF-8"), text);
        assertFalse(text.contains("44GK5LiW"), text);
    }

    /** #1703: ISO-2022-JP の件名・差出人・本文を復号する（架空データ）。 */
    @Test
    void extract_eml_decodesIso2022Jp() {
        String eml = """
                From: =?ISO-2022-JP?B?GyRCMk02dRsoQiAbJEIyVjtSGyhC?= <hanako@example.invalid>
                Subject: =?ISO-2022-JP?B?GyRCTVcwdyQ0PlIycCFKMk02dSFLGyhC?=
                MIME-Version: 1.0
                Content-Type: text/plain; charset=ISO-2022-JP
                Content-Transfer-Encoding: base64

                GyRCMk02dSROTVcwdyRHJDkhIxsoQkphdmEbJEI3UDgzGyhCNRskQkcvISJCKEZ8MlRGLzJE
                Rz0kRyQ5ISMbKEIK
                """;
        String text = extractBytes("bp.eml", "eml", eml);
        assertTrue(text.contains("件名: 要員ご紹介（架空）"), text);
        assertTrue(text.contains("差出人: 架空 花子 <hanako@example.invalid>"), text);
        assertTrue(text.contains("架空の要員です。Java経験5年、即日稼働可能です。"), text);
        assertFalse(text.contains("=?ISO-2022-JP"), text);
    }

    /** #1703: multipart は text/plain を優先し、html 版と添付は本文に含めない（架空データ）。 */
    @Test
    void extract_eml_multipartPrefersPlainTextAndSkipsAttachment() {
        String eml = """
                From: sender@example.invalid
                Subject: multipart sample
                MIME-Version: 1.0
                Content-Type: multipart/mixed; boundary="MIX"

                --MIX
                Content-Type: multipart/alternative; boundary="ALT"

                --ALT
                Content-Type: text/plain; charset=UTF-8
                Content-Transfer-Encoding: base64

                44OX44Os44O844Oz5pys5paH44Gn44GZ44CC5p6256m65qGI5Lu244Gu6Kmz57Sw44Gv44GT
                44Gh44KJ44Gn44GZ44CCCg==
                --ALT
                Content-Type: text/html; charset=UTF-8
                Content-Transfer-Encoding: base64

                PGh0bWw+PGJvZHk+PHA+SFRNTOOBoOOBkeOBruaWh+iogDwvcD48L2JvZHk+PC9odG1sPg==
                --ALT--
                --MIX
                Content-Type: text/plain; charset=UTF-8; name="note.txt"
                Content-Disposition: attachment; filename="note.txt"
                Content-Transfer-Encoding: base64

                5re75LuY44OV44Kh44Kk44Or44Gu5Lit6Lqr44Gv5ZCr44KB44Gq44GE
                --MIX--
                """;
        String text = extractBytes("multi.eml", "eml", eml);
        assertTrue(text.contains("プレーン本文です。架空案件の詳細はこちらです。"), text);
        assertFalse(text.contains("HTMLだけの文言"), text);
        assertFalse(text.contains("添付ファイルの中身は含めない"), text);
    }

    /** #1703: html しか無い本文は quoted-printable を復号し、タグ・script を除去する（架空データ）。 */
    @Test
    void extract_eml_htmlOnly_stripsTags() {
        String eml = """
                From: sender@example.invalid
                Subject: html sample
                MIME-Version: 1.0
                Content-Type: text/html; charset=UTF-8
                Content-Transfer-Encoding: quoted-printable

                <html><head><style>.x{color:red}</style><script>alert(1)</script></head><bo=
                dy><p>=E6=9E=B6=E7=A9=BA=E6=A1=88=E4=BB=B6 &amp; =E8=A9=B3=E7=B4=B0</p><p>=
                =E5=8D=98=E4=BE=A1=EF=BC=9A80=E4=B8=87=E5=86=86<br>=E5=8B=A4=E5=8B=99=E5=9C=
                =B0=EF=BC=9A=E6=9E=B6=E7=A9=BA=E5=B8=82</p></body></html>
                """;
        String text = extractBytes("html.eml", "eml", eml);
        assertTrue(text.contains("架空案件 & 詳細"), text);
        assertTrue(text.contains("単価：80万円"), text);
        assertTrue(text.contains("勤務地：架空市"), text);
        assertFalse(text.contains("<p>"), text);
        assertFalse(text.contains("alert"), text);
        assertFalse(text.contains("color:red"), text);
    }

    /** #1703: ヘッダの無いプレーンテキストを .eml としたもの・通常の txt は従来どおり読む。txt の中身が MIME なら復号する。 */
    @Test
    void extract_plainTextEmlAndTxt_unchanged_butMimeTxtDecoded() {
        String plain = "架空案件の本文です。\n単価は80万円です。\n";
        assertEquals(plain, extractBytes("plain.eml", "eml", plain));
        assertEquals(plain, extractBytes("plain.txt", "txt", plain));

        String mimeTxt = """
                Subject: =?UTF-8?B?44CQ5p6256m65qGI5Lu244CRSmF2YemWi+eZuuOBruOBlOe0ueS7iw==?=
                MIME-Version: 1.0
                Content-Type: text/plain; charset=UTF-8
                Content-Transfer-Encoding: base64

                44GK5LiW6Kmx44Gr44Gq44Gj44Gm44GK44KK44G+44GZ44CCCuaetuepuuOBruahiOS7tuOB
                p+OBmeOAgkphdmEgLyBTcHJpbmcgQm9vdOOAgeaciOmhjTgw5LiH5YaG44CB5Yuk5YuZ5Zyw
                44Gv5p6256m65biC44Gn44GZ44CCCg==
                """;
        String text = extractBytes("mail.txt", "txt", mimeTxt);
        assertTrue(text.contains("件名: 【架空案件】Java開発のご紹介"), text);
        assertTrue(text.contains("架空の案件です。"), text);
    }

    /** #1708: charset 未宣言の 8bit UTF-8 本文と、生 UTF-8 の件名・差出人を文字化けさせない（架空データ）。 */
    @Test
    void extract_eml_noCharsetRawUtf8_notMojibake() {
        String eml = """
                From: 架空 太郎 <taro@example.invalid>
                Subject: 【架空案件】charset無しのご紹介
                MIME-Version: 1.0
                Content-Type: text/plain
                Content-Transfer-Encoding: 8bit

                架空の案件です。単価は80万円、勤務地は架空市です。
                """;
        String text = extractBytes("nocharset.eml", "eml", eml);
        assertTrue(text.contains("件名: 【架空案件】charset無しのご紹介"), text);
        assertTrue(text.contains("差出人: 架空 太郎 <taro@example.invalid>"), text);
        assertTrue(text.contains("架空の案件です。単価は80万円、勤務地は架空市です。"), text);

        // charset 未宣言でも base64 本文は転送符号化を解いてから UTF-8 として読む。
        String base64Eml = """
                From: sender@example.invalid
                Subject: no charset base64
                MIME-Version: 1.0
                Content-Type: text/plain
                Content-Transfer-Encoding: base64

                44GK5LiW6Kmx44Gr44Gq44Gj44Gm44GK44KK44G+44GZ44CCCuaetuepuuOBruahiOS7tuOB
                p+OBmeOAgkphdmEgLyBTcHJpbmcgQm9vdOOAgeaciOmhjTgw5LiH5YaG44CB5Yuk5YuZ5Zyw
                44Gv5p6256m65biC44Gn44GZ44CCCg==
                """;
        String base64Text = extractBytes("nocharset-b64.eml", "eml", base64Eml);
        assertTrue(base64Text.contains("架空の案件です。Java / Spring Boot、月額80万円、勤務地は架空市です。"), base64Text);
    }

    /** #1708: html はタグ除去の後に上限を適用し、巨大な style で本文が欠けたり CSS が残ったりしない。 */
    @Test
    void extract_eml_htmlOnly_hugeStyle_stillReachesBody() {
        String eml = "From: sender@example.invalid\n"
                + "Subject: html huge style\n"
                + "MIME-Version: 1.0\n"
                + "Content-Type: text/html; charset=UTF-8\n"
                + "\n"
                + "<html><head><style>" + ".x{color:red}".repeat(6_000) + "</style></head>"
                + "<body><p>架空案件の本文です。単価は80万円です。</p></body></html>\n";
        String text = extractBytes("huge-style.eml", "eml", eml);
        assertTrue(text.contains("架空案件の本文です。単価は80万円です。"), text);
        assertFalse(text.contains("color:red"), text);
    }

    /** #1708: 「Skill: Java」のような英字+コロンの行で始まるプレーンテキストはメールと誤認せず原文を返す。 */
    @Test
    void extract_colonLinesPlainText_returnedAsIs() {
        String plain = "Skill: Java\nExperience: 5 years\n\n架空の本文です。単価は80万円です。\n";
        assertEquals(plain, extractBytes("skill.eml", "eml", plain));
        assertEquals(plain, extractBytes("skill.txt", "txt", plain));
    }

    /**
     * html 本文の通常ケース: コメント・head・style・script の中身を捨て、本文と実体参照を残す（架空データ）。
     */
    @Test
    void extract_eml_htmlOnly_removesCommentHeadStyleScriptKeepsBody() {
        String eml = "From: sender@example.invalid\n"
                + "Subject: html normal\n"
                + "MIME-Version: 1.0\n"
                + "Content-Type: text/html; charset=UTF-8\n"
                + "\n"
                + "<HTML><HEAD><TITLE>題名は捨てる</TITLE><STYLE>.x{color:red}</STYLE></HEAD>"
                + "<BODY><!-- コメントは捨てる --><P>架空案件 &amp; 詳細</P>"
                + "<DIV>単価：80万円<BR>勤務地：架空市</DIV>"
                + "<SCRIPT>alert(1)</SCRIPT><p>&lt;注意&gt; &#65;&#x42; &unknown;</p></BODY></HTML>\n";
        String text = extractBytes("html-normal.eml", "eml", eml);
        assertTrue(text.contains("架空案件 & 詳細"), text);
        assertTrue(text.contains("単価：80万円"), text);
        assertTrue(text.contains("勤務地：架空市"), text);
        assertTrue(text.contains("<注意> AB &unknown;"), text);
        assertFalse(text.contains("題名は捨てる"), text);
        assertFalse(text.contains("コメントは捨てる"), text);
        assertFalse(text.contains("color:red"), text);
        assertFalse(text.contains("alert"), text);
    }

    /** #1708: head の閉じタグが省略された html でも、body 以降の本文が消えない（架空データ）。 */
    @Test
    void extract_eml_htmlOnly_headCloseOmitted_keepsBody() {
        String eml = "From: sender@example.invalid\n"
                + "Subject: html head close omitted\n"
                + "MIME-Version: 1.0\n"
                + "Content-Type: text/html; charset=UTF-8\n"
                + "\n"
                + "<html><head><title>題名は捨てる</title>"
                + "<body><p>案件の本文です</p></body></html>\n";
        String text = extractBytes("html-head-close-omitted.eml", "eml", eml);
        assertTrue(text.contains("案件の本文です"), text);
        assertFalse(text.contains("題名は捨てる"), text);
        assertFalse(text.contains("<head"), text);
        assertFalse(text.contains("<body"), text);
    }

    /**
     * #1708: head の閉じタグも body 開始タグも無い html では、head タグだけを除去して
     * 以降を本文として残す（打ち切って本文を全て失わない。架空データ）。
     */
    @Test
    void extract_eml_htmlOnly_headCloseOmittedWithoutBody_keepsBody() {
        String eml = "From: sender@example.invalid\n"
                + "Subject: html head close omitted without body\n"
                + "MIME-Version: 1.0\n"
                + "Content-Type: text/html; charset=UTF-8\n"
                + "\n"
                + "<html><head><style>.x{color:red}</style>"
                + "<p>案件の本文です</p></html>\n";
        String text = extractBytes("html-head-close-omitted-no-body.eml", "eml", eml);
        assertTrue(text.contains("案件の本文です"), text);
        assertFalse(text.contains("color:red"), text);
        assertFalse(text.contains("<head"), text);
    }

    /**
     * 閉じていないコメント・style・{@code <} が各100万字あっても二次方にならず、
     * そこまでの本文は残して以降を打ち切る。上限は flaky 回避のため緩く取る。
     * 閉じの無い head の大量繰り返し（body 開始タグの有無どちらも）もここで見る:
     * head の閉じ・body の不在を覚えずに探索し直すと二次方になって時間切れになる。
     */
    @Test
    void extract_eml_htmlOnly_unclosedMarkupMillionChars_returnsQuickly() {
        String head = "From: sender@example.invalid\n"
                + "Subject: html unclosed\n"
                + "MIME-Version: 1.0\n"
                + "Content-Type: text/html; charset=UTF-8\n"
                + "\n"
                + "<html><body><p>架空案件の本文です。</p>";
        String[] payloads = {
                "<!--".repeat(250_000),
                "<style>".repeat(150_000),
                "<script>".repeat(125_000),
                "<head>".repeat(170_000),
                "<head><body>".repeat(80_000),
                "<".repeat(1_000_000)};
        for (int i = 0; i < payloads.length; i++) {
            String eml = head + payloads[i] + "\n";
            String storedName = "html-unclosed-" + i + ".eml";
            String text = assertTimeoutPreemptively(java.time.Duration.ofSeconds(10),
                    () -> extractBytes(storedName, "eml", eml));
            assertTrue(text.contains("架空案件の本文です。"), text);
            assertFalse(text.contains("<!--"), text);
            assertFalse(text.contains("<style"), text);
            assertFalse(text.contains("<head"), text);
            assertFalse(text.contains("<<"), text);
        }

        // 閉じていない style・コメントの中身は本文へ漏らさない。
        String unclosedStyle = extractBytes("html-unclosed-style.eml", "eml",
                head + "<style>.x{color:red}\n");
        assertTrue(unclosedStyle.contains("架空案件の本文です。"), unclosedStyle);
        assertFalse(unclosedStyle.contains("color:red"), unclosedStyle);
        String unclosedComment = extractBytes("html-unclosed-comment.eml", "eml",
                head + "<!-- 未閉鎖コメント\n");
        assertTrue(unclosedComment.contains("架空案件の本文です。"), unclosedComment);
        assertFalse(unclosedComment.contains("未閉鎖コメント"), unclosedComment);
    }

    private String extractBytes(String storedName, String ext, String content) {
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.load(storedName)).thenReturn(
                new ByteArrayResource(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        extractor.setFileStorageService(storage);
        return extractor.extract(storedName, ext);
    }
}
