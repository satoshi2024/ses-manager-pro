package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.common.form.FormLayout;
import com.ses.config.PdfProperties;
import com.ses.dto.bporder.BpOrderIssueRequest;
import com.ses.dto.bporder.BpOrderSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.service.DocumentService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BP注文書PDF（#827）: 内容モデル（宛名規約・未定明示・補充の明示）と
 * 生成PDFに顧客名・売単価が現れないこと。
 */
class BpOrderPdfServiceImplTest {

    private BpOrderSnapshot snapshot(int versionNo, List<BpOrderIssueRequest.UndecidedItem> undecided) {
        return snapshot(versionNo, undecided, LocalDate.of(2026, 4, 20), LocalDate.of(2026, 10, 31));
    }

    private BpOrderSnapshot snapshot(int versionNo, List<BpOrderIssueRequest.UndecidedItem> undecided,
                                     LocalDate contractDate, LocalDate endDate) {
        return snapshot(versionNo, undecided, contractDate, endDate, null);
    }

    private BpOrderSnapshot snapshot(int versionNo, List<BpOrderIssueRequest.UndecidedItem> undecided,
                                     LocalDate contractDate, LocalDate endDate, String basicContractText) {
        IssuerSnapshot issuer = new IssuerSnapshot(
                1L, "株式会社自社", "100-0001", "東京都千代田区2-2-2", null, "03-0000-0000", null,
                "代表取締役", "自社 花子", "T1234567890123", null, null, null, null, null, null,
                null, null, null, null);
        return new BpOrderSnapshot(
                "PO-2026-0001", versionNo, LocalDate.of(2026, 4, 20), contractDate,
                "株式会社BPテスト", "代表 太郎", "東京都千代田区1-1-1",
                "山田太郎", "システム開発支援", "東京都内（リモート併用）",
                LocalDate.of(2026, 5, 1), endDate,
                new BigDecimal("600000"), new BigDecimal("140"), new BigDecimal("180"),
                new BigDecimal("3333"), new BigDecimal("4285"), "30分単位",
                undecided == null ? LocalDate.of(2026, 6, 10) : null,
                undecided == null ? "2026年6月10日" : null,
                "作業月の1か月後の30日（例: 2026年5月分 → 2026年6月30日）",
                LocalDate.of(2026, 6, 30),
                "銀行振込", "振込手数料は発注者（当社）負担",
                "準委任", basicContractText, null, undecided, issuer);
    }

    @Test
    void buildModel_宛名と金額枠と明細() {
        BpOrderPdfServiceImpl.Model model = BpOrderPdfServiceImpl.buildModel(snapshot(1, null));

        assertEquals("注 文 書", model.header().title());
        assertEquals("委託料（月額・税抜）", model.header().amountLabel());
        assertEquals(new BigDecimal("600000"), model.header().amount());
        assertNull(model.supplementText());

        List<String> addressee = FormLayout.addresseeLines(model.header().addressee(), Locale.JAPANESE);
        assertEquals("株式会社BPテスト", addressee.get(0));
        assertEquals("代表 太郎 様", addressee.get(1));

        assertEquals(11, model.rows().size());
        assertEquals("委託日", model.rows().get(0).label());
        assertEquals("2026年4月20日", model.rows().get(0).value());
        assertEquals("システム開発支援", model.rows().get(1).value());
        assertEquals("山田太郎", model.rows().get(2).value());
        assertTrue(model.rows().get(5).value().contains("¥600,000"));
        assertTrue(model.rows().get(5).value().contains("超過単価 ¥3,333/h"));
        assertTrue(model.rows().get(7).value().contains("作業月の1か月後の30日"));
    }

    @Test
    void buildModel_基本契約行が契約形態に出る() {
        BpOrderPdfServiceImpl.Model model = BpOrderPdfServiceImpl.buildModel(snapshot(
                1, null, LocalDate.of(2026, 4, 20), LocalDate.of(2026, 10, 31),
                "2025年4月1日付 業務委託基本契約に基づく"));

        assertEquals("契約形態", model.rows().get(9).label());
        assertTrue(model.rows().get(9).value().contains("準委任"));
        assertTrue(model.rows().get(9).value().contains("2025年4月1日付 業務委託基本契約に基づく"));
    }

    @Test
    void buildModel_未定事項と補充の明示() {
        List<BpOrderIssueRequest.UndecidedItem> undecided = List.of(
                new BpOrderIssueRequest.UndecidedItem(
                        "inspectionDueDate", "検査体制を調整中", LocalDate.of(2026, 5, 15)));
        BpOrderPdfServiceImpl.Model model = BpOrderPdfServiceImpl.buildModel(snapshot(2, undecided));

        assertTrue(model.supplementText().contains("補充の明示（第2版）"));
        assertTrue(model.rows().get(6).value().contains(
                "未定（検査体制を調整中。2026年5月15日までに決定し通知します）"));
        // 備考の未定事項は内部キーでなく画面と同じ表示名で印字する。
        assertTrue(model.rows().get(10).value().contains("未定事項（検査完了期日）"));
        assertTrue(model.rows().stream().noneMatch(r -> r.value().contains("inspectionDueDate")));
    }

    @Test
    void buildModel_終了日なしで期間未定なら終了日側も未定明示() {
        List<BpOrderIssueRequest.UndecidedItem> undecided = List.of(
                new BpOrderIssueRequest.UndecidedItem(
                        "period", "契約期間を調整中", LocalDate.of(2026, 5, 15)));
        BpOrderPdfServiceImpl.Model model = BpOrderPdfServiceImpl.buildModel(
                snapshot(1, undecided, LocalDate.of(2026, 4, 20), null));

        String period = model.rows().get(3).value();
        assertTrue(period.startsWith("2026年5月1日 〜 未定（契約期間を調整中。"), period);
        assertFalse(period.contains("期間の定めなし"), period);
        assertTrue(model.rows().get(10).value().contains("未定事項（役務の提供期間）"));
    }

    @Test
    void buildModel_終了日なしで未定でなければ期間の定めなし() {
        BpOrderPdfServiceImpl.Model model = BpOrderPdfServiceImpl.buildModel(
                snapshot(1, null, LocalDate.of(2026, 4, 20), null));
        assertEquals("2026年5月1日 〜（期間の定めなし）", model.rows().get(3).value());
    }

    @Test
    void buildModel_委託日未定は発行日と別に未定明示() {
        List<BpOrderIssueRequest.UndecidedItem> undecided = List.of(
                new BpOrderIssueRequest.UndecidedItem(
                        "contractDate", "委託日を調整中", LocalDate.of(2026, 5, 15)));
        BpOrderPdfServiceImpl.Model model = BpOrderPdfServiceImpl.buildModel(
                snapshot(1, undecided, null, LocalDate.of(2026, 10, 31)));

        // 見出しは発行日（注文日）のまま、委託日行で未定が読める。
        assertEquals(LocalDate.of(2026, 4, 20), model.header().issueDate());
        assertEquals("委託日", model.rows().get(0).label());
        assertTrue(model.rows().get(0).value().contains(
                "未定（委託日を調整中。2026年5月15日までに決定し通知します）"));
        assertTrue(model.rows().get(10).value().contains("未定事項（委託日）"));
        assertTrue(model.rows().stream().noneMatch(r -> r.value().contains("contractDate")));
    }

    @Test
    void generate_顧客名と売単価が現れない() throws Exception {
        ObjectProvider<DocumentService> provider = Mockito.mock(ObjectProvider.class);
        BpOrderPdfServiceImpl service = new BpOrderPdfServiceImpl(
                new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);

        byte[] pdf = service.generate(snapshot(1, null));

        try (PdfReader reader = new PdfReader(pdf)) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("株式会社BPテスト"), text);
            assertTrue(text.contains("山田太郎"), text);
            assertTrue(text.contains("600,000"), text);
            assertFalse(text.contains("900,000"), text);
            assertFalse(text.contains("秘密顧客"), text);
        }
    }
}
