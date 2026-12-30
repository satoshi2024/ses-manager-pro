package com.ses.service.gl.eltax;

import com.ses.dto.gl.GlEltaxAssetDtos.Group;
import com.ses.dto.gl.GlEltaxAssetDtos.Row;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.service.gl.etax.EtaxText;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 償却資産申告の初期値判定・1月1日判定・元号変換・51列CSV（#1580）。金額・資産は全て架空。 */
class GlEltaxAssetRulesTest {

    private static GlFixedAsset asset(String kind, String category, String treatment, String cost) {
        GlFixedAsset a = new GlFixedAsset();
        a.setAssetKind(kind);
        a.setAssetCategory(category);
        a.setDepreciationTreatment(treatment);
        a.setAcquisitionCost(new BigDecimal(cost));
        a.setStatus("ACTIVE");
        return a;
    }

    @Test
    void 出す出さないの初期値は表の全行に合う() {
        // 耐用年数で償却している資産（償却が終わった物も）→ 出す
        assertThat(GlEltaxAssetService.decision(asset("TANGIBLE", "TOOLS_EQUIPMENT", "NORMAL", "500000")).report())
                .isTrue();
        GlFixedAsset fully = asset("TANGIBLE", "TOOLS_EQUIPMENT", "NORMAL", "500000");
        fully.setStatus("FULLY_DEPRECIATED");
        assertThat(GlEltaxAssetService.decision(fully).report()).isTrue();
        // 少額の特例 20万円のPC → 出す。境界 10万円ちょうど・40万円未満も出す
        assertThat(GlEltaxAssetService.decision(asset("TANGIBLE", "TOOLS_EQUIPMENT", "SME_IMMEDIATE", "200000")).report())
                .isTrue();
        assertThat(GlEltaxAssetService.decision(asset("TANGIBLE", "TOOLS_EQUIPMENT", "SME_IMMEDIATE", "100000")).report())
                .isTrue();
        assertThat(GlEltaxAssetService.decision(asset("TANGIBLE", "TOOLS_EQUIPMENT", "SME_IMMEDIATE", "399999")).report())
                .isTrue();
        // 10万円未満で費用 → 出さない。一括償却 15万円 → 出さない
        assertThat(GlEltaxAssetService.decision(asset("TANGIBLE", "TOOLS_EQUIPMENT", "EXPENSE", "99999")).report())
                .isFalse();
        assertThat(GlEltaxAssetService.decision(asset("TANGIBLE", "TOOLS_EQUIPMENT", "LUMP_SUM_3Y", "150000")).report())
                .isFalse();
        // ソフトウェア・無形・繰延・創立費・開業費 → 出さない
        assertThat(GlEltaxAssetService.decision(asset("INTANGIBLE", "SOFTWARE", "NORMAL", "1000000")).report())
                .isFalse();
        assertThat(GlEltaxAssetService.decision(asset("INTANGIBLE", "OTHER", "NORMAL", "1000000")).report())
                .isFalse();
        assertThat(GlEltaxAssetService.decision(asset("DEFERRED", "FOUNDING_COST", "DEFERRED_ARBITRARY", "1000000")).report())
                .isFalse();
        assertThat(GlEltaxAssetService.decision(asset("DEFERRED", "OPENING_COST", "DEFERRED_ARBITRARY", "1000000")).report())
                .isFalse();
        // 車両（種類5）は初期値出さず要確認。上書きすれば出す
        GlFixedAsset vehicle = asset("TANGIBLE", "OTHER", "NORMAL", "2000000");
        vehicle.setEltDepreciableType(5);
        GlEltaxAssetService.Decision v = GlEltaxAssetService.decision(vehicle);
        assertThat(v.report()).isFalse();
        assertThat(v.vehicleConfirm()).isTrue();
        vehicle.setEltReportFlag(1);
        assertThat(GlEltaxAssetService.decision(vehicle).report()).isTrue();
        assertThat(GlEltaxAssetService.decision(vehicle).vehicleConfirm()).isFalse();
        // 上書きは初期値より優先する
        GlFixedAsset override = asset("TANGIBLE", "TOOLS_EQUIPMENT", "NORMAL", "500000");
        override.setEltReportFlag(0);
        assertThat(GlEltaxAssetService.decision(override).report()).isFalse();
        // 理由コードが返る
        assertThat(GlEltaxAssetService.decision(asset("TANGIBLE", "TOOLS_EQUIPMENT", "SME_IMMEDIATE", "200000"))
                .reasonCode()).isEqualTo("SME_IMMEDIATE");
        // 境界: 少額特例ちょうど40万円は特例の範囲（40万円未満）の外。
        // 初期値判定自体は「出す」のままで、範囲外であることは一覧の SME_RANGE の知らせで出す
        // （扱いを通常償却へ直しても出す資産のため、黙って落とさない）。
        GlEltaxAssetService.Decision atLimit =
                GlEltaxAssetService.decision(asset("TANGIBLE", "TOOLS_EQUIPMENT", "SME_IMMEDIATE", "400000"));
        assertThat(atLimit.report()).isTrue();
        assertThat(atLimit.reasonCode()).isEqualTo("SME_IMMEDIATE");
    }

    @Test
    void 一月一日の境界() {
        LocalDate jan1 = LocalDate.of(2027, 1, 1);
        GlFixedAsset inOnJan1 = asset("TANGIBLE", "TOOLS_EQUIPMENT", "NORMAL", "500000");
        inOnJan1.setAcquisitionDate(LocalDate.of(2026, 12, 20));
        inOnJan1.setInServiceDate(LocalDate.of(2027, 1, 1));
        assertThat(GlEltaxAssetService.heldOn(inOnJan1, jan1)).isTrue();

        GlFixedAsset boughtJan2 = asset("TANGIBLE", "TOOLS_EQUIPMENT", "NORMAL", "500000");
        boughtJan2.setAcquisitionDate(LocalDate.of(2027, 1, 2));
        boughtJan2.setInServiceDate(LocalDate.of(2027, 1, 2));
        assertThat(GlEltaxAssetService.heldOn(boughtJan2, jan1)).isFalse();

        // 12月31日に捨てた資産は、その1月1日には持っていない（前年出していれば減少）
        GlFixedAsset disposed = asset("TANGIBLE", "TOOLS_EQUIPMENT", "NORMAL", "500000");
        disposed.setAcquisitionDate(LocalDate.of(2024, 4, 1));
        disposed.setInServiceDate(LocalDate.of(2024, 4, 1));
        disposed.setDisposalDate(LocalDate.of(2026, 12, 31));
        assertThat(GlEltaxAssetService.heldOn(disposed, jan1)).isFalse();
        // 1月1日より後の処分は、その年はまだ持っている
        disposed.setDisposalDate(LocalDate.of(2027, 2, 1));
        assertThat(GlEltaxAssetService.heldOn(disposed, jan1)).isTrue();
        // 境界: 処分日がちょうど1月1日なら、その1月1日現在では持っていない
        disposed.setDisposalDate(LocalDate.of(2027, 1, 1));
        assertThat(GlEltaxAssetService.heldOn(disposed, jan1)).isFalse();

        // 境界: 取得は前年でも供用開始が1月1日より後（1月2日）なら、その年は持っていない
        GlFixedAsset inServiceAfterJan1 = asset("TANGIBLE", "TOOLS_EQUIPMENT", "NORMAL", "500000");
        inServiceAfterJan1.setAcquisitionDate(LocalDate.of(2026, 12, 20));
        inServiceAfterJan1.setInServiceDate(LocalDate.of(2027, 1, 2));
        assertThat(GlEltaxAssetService.heldOn(inServiceAfterJan1, jan1)).isFalse();
    }

    @Test
    void 元号変換は境界日で切り替わる() {
        assertThat(GlEltaxAssetService.era(LocalDate.of(2019, 5, 1))).containsExactly(5, 1, 5);
        assertThat(GlEltaxAssetService.era(LocalDate.of(2019, 4, 30))).containsExactly(4, 31, 4);
        assertThat(GlEltaxAssetService.era(LocalDate.of(2026, 4, 1))).containsExactly(5, 8, 4);
        assertThat(GlEltaxAssetService.era(LocalDate.of(1989, 1, 8))).containsExactly(4, 1, 1);
        assertThat(GlEltaxAssetService.era(LocalDate.of(1989, 1, 7))).containsExactly(3, 64, 1);
        assertThat(GlEltaxAssetService.era(LocalDate.of(1926, 12, 25))).containsExactly(3, 1, 12);
    }

    @Test
    void 提出先コードは半角数字だけで上書きには理由が要る() {
        // 全角数字はCSVの提出先コード（列49・50）として書けないため断る
        assertThatThrownBy(() -> GlEltaxAssetService.validateSubmission("１３１０１", "001", null))
                .hasMessageContaining("assetSubmissionInvalid");
        assertThatThrownBy(() -> GlEltaxAssetService.validateSubmission("13101", "００１", null))
                .hasMessageContaining("assetSubmissionInvalid");
        GlEltaxAssetService.validateSubmission("13101", "001", "OWN1");
        // 上書き（出す/出さない）には理由を必ず付ける
        assertThatThrownBy(() -> GlEltaxAssetService.validateReportOverride(1, null))
                .hasMessageContaining("assetReportReasonRequired");
        assertThatThrownBy(() -> GlEltaxAssetService.validateReportOverride(0, "  "))
                .hasMessageContaining("assetReportReasonRequired");
        GlEltaxAssetService.validateReportOverride(1, "架空の理由");
        GlEltaxAssetService.validateReportOverride(null, null);
    }

    @Test
    void CSVは51列で読み直して値が合う() {
        Row increase = new Row(1L, "FA-001", "架空ノートPC", 1, null, "FIRST_YEAR", "理由", 6, 2,
                LocalDate.of(2026, 4, 1), new BigDecimal("200000"), 4, List.of());
        Row decrease = new Row(2L, "FA-002", "架空モニター", 2, 2, "DISPOSED_RETIREMENT", "理由", 6, 1,
                LocalDate.of(2019, 4, 30), new BigDecimal("150000"), 5, List.of());
        Group group = new Group("13101", "001", "架空提出先", "OWN1", true, null, null, null,
                List.of(), List.of(increase, decrease), List.of());
        byte[] csv = GlEltaxAssetService.writeCsv(group, 2027);
        GlEltaxAssetService.verifyCsv(csv, 2);
        String text = new String(csv, EtaxText.CSV_CHARSET);
        String[] lines = text.split("\r\n");
        assertThat(lines).hasSize(2);
        String[] c1 = lines[0].split(",", -1);
        assertThat(c1).hasSize(51);
        assertThat(c1[0]).isEqualTo("1");
        assertThat(c1[1]).isEqualTo("1");
        assertThat(c1[18]).isEqualTo("6");
        assertThat(c1[19]).isEqualTo("FA-001");
        assertThat(c1[20]).isEqualTo("架空ノートＰＣ");
        assertThat(c1[21]).isEqualTo("2");
        assertThat(c1[22]).isEqualTo("5");
        assertThat(c1[23]).isEqualTo("08");
        assertThat(c1[24]).isEqualTo("04");
        assertThat(c1[25]).isEqualTo("200000");
        assertThat(c1[26]).isEqualTo("4");
        assertThat(c1[35]).isEmpty();
        assertThat(c1[48]).isEqualTo("13101");
        assertThat(c1[49]).isEqualTo("001");
        assertThat(c1[50]).isEqualTo("OWN1");
        String[] c2 = lines[1].split(",", -1);
        assertThat(c2).hasSize(51);
        assertThat(c2[0]).isEqualTo("2");
        assertThat(c2[22]).isEqualTo("4");
        assertThat(c2[23]).isEqualTo("31");
        assertThat(c2[35]).isEqualTo("2");
        // 見出し無し・空の列は空のまま
        assertThat(c1[4]).isEmpty();
        assertThat(c1[27]).isEmpty();
        assertThat(c1[47]).isEmpty();
    }
}
