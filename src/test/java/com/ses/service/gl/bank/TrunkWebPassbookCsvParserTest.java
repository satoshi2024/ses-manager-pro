package com.ses.service.gl.bank;

import com.ses.service.gl.bank.BankStatementParser.ParsedStatement;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Trunk Web通帳CSV読み取りの単体テスト（#1573）。
 * 公式見本の形式で、名前・口座番号・金額は架空のものを使う。
 */
class TrunkWebPassbookCsvParserTest {

    private final TrunkWebPassbookCsvParser parser = new TrunkWebPassbookCsvParser();

    private static final String HEADER = String.join(",",
            "顧客名１", "顧客名２", "顧客名３", "顧客名４", "顧客名５",
            "店名", "店番号", "代表電話番号", "科目名", "口座番号",
            "対象日（自）_年", "対象日（自）_月", "対象日（自）_日",
            "対象日（至）_年", "対象日（至）_月", "対象日（至）_日",
            "月", "日", "ご入金", "ご出金", "金種内訳", "摘要", "残高");

    /** 見本形式の1行を作る（架空の名前・口座）。 */
    private static String row(String from, String to, String month, String day,
                              String deposit, String withdrawal, String description, String balance) {
        String[] f = from.split("-");
        String[] t = to.split("-");
        List<String> cols = new ArrayList<>(List.of(
                "", "", "", "", "架空商事　様", "東京営業部", "211", "00-0000-0000", "普通預金", "7654321",
                f[0], f[1], f[2], t[0], t[1], t[2],
                month, day, quote(deposit), quote(withdrawal), "おはじめ", description, quote(balance)));
        return String.join(",", cols);
    }

    private static String quote(String amount) {
        return amount == null || amount.isEmpty() ? "" : "\"" + amount + "\"";
    }

    private static byte[] csv(boolean bom, String lineBreak, String... rows) {
        String text = HEADER + lineBreak + String.join(lineBreak, rows) + lineBreak;
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        if (!bom) {
            return body;
        }
        byte[] withBom = new byte[body.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(body, 0, withBom, 3, body.length);
        return withBom;
    }

    /** 公式見本と同じ形（始まり残高＋入金1件＋出金1件）。 */
    private static byte[] sample() {
        return csv(true, "\r\n",
                row("2026-8-21", "2026-8-31", "", "", "", "", "　　　　　　　　　　", "¥0"),
                row("2026-8-21", "2026-8-31", "8", "21", "¥10,000", "", "　　　　　　　　　　", "¥10,000"),
                row("2026-8-21", "2026-8-31", "8", "31", "", "¥10,000", "振込　　　　　　　トウキヨウ", "¥0"));
    }

    @Test
    void 見本形式を取り込め始まり残高と2件の明細になり終わりの残高が一致する() {
        ParsedStatement parsed = parser.parse(sample());
        assertThat(parsed.branchNumber()).isEqualTo("211");
        assertThat(parsed.accountNumber()).isEqualTo("7654321");
        assertThat(parsed.openingBalance()).isEqualByComparingTo("0");
        assertThat(parsed.closingBalance()).isEqualByComparingTo("0");
        assertThat(parsed.lines()).hasSize(2);
        assertThat(parsed.lines().get(0).direction()).isEqualTo("DEPOSIT");
        assertThat(parsed.lines().get(0).txDate()).isEqualTo(LocalDate.of(2026, 8, 21));
        assertThat(parsed.lines().get(1).direction()).isEqualTo("WITHDRAWAL");
        assertThat(parsed.lines().get(1).counterpartyName()).isEqualTo("トウキヨウ");
    }

    @Test
    void 一円変えたfileは残高がつながらず行を出して拒む() {
        byte[] tampered = csv(true, "\r\n",
                row("2026-8-21", "2026-8-31", "", "", "", "", "", "¥0"),
                row("2026-8-21", "2026-8-31", "8", "21", "¥10,001", "", "", "¥10,000"),
                row("2026-8-21", "2026-8-31", "8", "31", "", "¥10,000", "振込　トウキヨウ", "¥0"));
        assertThatThrownBy(() -> parser.parse(tampered))
                .isInstanceOf(BankStatementParseException.class)
                .satisfies(e -> {
                    var errors = ((BankStatementParseException) e).errors();
                    assertThat(errors).anySatisfy(err -> {
                        assertThat(err.code()).isEqualTo("BALANCE_DISCONTINUITY");
                        assertThat(err.fileRow()).isEqualTo(3);
                    });
                });
    }

    @Test
    void 途中の行を消したfileは残高がつながらず拒む() {
        byte[] deleted = csv(true, "\r\n",
                row("2026-8-21", "2026-8-31", "", "", "", "", "", "¥0"),
                row("2026-8-21", "2026-8-31", "8", "31", "", "¥10,000", "振込　トウキヨウ", "¥0"));
        assertThatThrownBy(() -> parser.parse(deleted))
                .isInstanceOf(BankStatementParseException.class);
    }

    @Test
    void 年またぎのfileで12月は前の年1月は次の年になる() {
        byte[] content = csv(true, "\r\n",
                row("2026-12-15", "2027-1-15", "", "", "", "", "", "¥100,000"),
                row("2026-12-15", "2027-1-15", "12", "20", "¥10,000", "", "振込　カ）カクウ", "¥110,000"),
                row("2026-12-15", "2027-1-15", "1", "10", "", "¥5,000", "家賃", "¥105,000"));
        ParsedStatement parsed = parser.parse(content);
        assertThat(parsed.lines().get(0).txDate()).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(parsed.lines().get(1).txDate()).isEqualTo(LocalDate.of(2027, 1, 10));
    }

    @Test
    void うるう日と明細0件の期間を取り込める() {
        byte[] leap = csv(true, "\r\n",
                row("2028-2-1", "2028-2-29", "", "", "", "", "", "¥1,000"),
                row("2028-2-1", "2028-2-29", "2", "29", "¥500", "", "", "¥1,500"));
        assertThat(parser.parse(leap).lines().get(0).txDate()).isEqualTo(LocalDate.of(2028, 2, 29));

        byte[] empty = csv(true, "\r\n",
                row("2026-9-1", "2026-9-30", "", "", "", "", "", "¥123,456"));
        ParsedStatement parsed = parser.parse(empty);
        assertThat(parsed.lines()).isEmpty();
        assertThat(parsed.openingBalance()).isEqualByComparingTo("123456");
        assertThat(parsed.closingBalance()).isEqualByComparingTo("123456");
    }

    @Test
    void 知らない見出しと文字コード違いは取り込まない() {
        byte[] unknown = "日付,入金,出金,残高\r\n2026-8-21,10000,,10000\r\n".getBytes(StandardCharsets.UTF_8);
        assertThat(parser.supports(unknown)).isFalse();
        assertThatThrownBy(() -> parser.parse(unknown))
                .isInstanceOf(BankStatementParseException.class);

        String text = new String(sample(), StandardCharsets.UTF_8);
        byte[] shiftJis = text.getBytes(Charset.forName("Shift_JIS"));
        assertThat(parser.supports(shiftJis)).isFalse();
        assertThatThrownBy(() -> parser.parse(shiftJis))
                .isInstanceOf(BankStatementParseException.class);
    }

    @Test
    void 表計算ソフトで保存し直した形も同じ結果になる() {
        // BOMなし・LF・¥なし・桁区切りなし
        byte[] resaved = csv(false, "\n",
                row("2026-8-21", "2026-8-31", "", "", "", "", "", "0"),
                row("2026-8-21", "2026-8-31", "8", "21", "10000", "", "", "10000"),
                row("2026-8-21", "2026-8-31", "8", "31", "", "10000", "振込 トウキヨウ", "0"));
        ParsedStatement parsed = parser.parse(resaved);
        assertThat(parsed.lines()).hasSize(2);
        assertThat(parsed.closingBalance()).isEqualByComparingTo("0");
        assertThat(parsed.lines().get(1).counterpartyName()).isEqualTo("トウキヨウ");
    }

    @Test
    void 途中で切れたfileと対象日範囲外の日付は拒む() {
        String truncated = HEADER + "\r\n,,,,架空商事　様,東京営業部,211";
        assertThatThrownBy(() -> parser.parse(truncated.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BankStatementParseException.class);

        byte[] outOfRange = csv(true, "\r\n",
                row("2026-8-21", "2026-8-31", "", "", "", "", "", "¥0"),
                row("2026-8-21", "2026-8-31", "9", "1", "¥100", "", "", "¥100"));
        assertThatThrownBy(() -> parser.parse(outOfRange))
                .isInstanceOf(BankStatementParseException.class)
                .satisfies(e -> assertThat(((BankStatementParseException) e).errors())
                        .anySatisfy(err -> assertThat(err.code()).isEqualTo("TX_DATE_OUT_OF_PERIOD")));
    }
}
