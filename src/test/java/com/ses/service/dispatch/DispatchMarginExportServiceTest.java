package com.ses.service.dispatch;

import com.ses.entity.DispatchMarginSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * マージン率CSVの数式化防止（#1114）: 空欄の代わりにプログラムが入れた「-」には
 * 「'」を付けず、入力された「=」「-」で始まる文には付け続ける。
 */
class DispatchMarginExportServiceTest {

    private final DispatchMarginExportService exportService =
            new DispatchMarginExportService(null);

    private DispatchMarginSnapshot snapshot() {
        DispatchMarginSnapshot snapshot = new DispatchMarginSnapshot();
        snapshot.setOfficeName("架空本社事業所1114");
        snapshot.setFiscalYear(2026);
        snapshot.setPeriodStartMonth("2026-04");
        snapshot.setPeriodEndMonth("2027-03");
        snapshot.setWorkerCount(0);
        snapshot.setWorkerCountAsOf(LocalDate.of(2027, 6, 1));
        snapshot.setClientCount(0);
        snapshot.setNoResultFlag(1);
        snapshot.setFeeTaxIncludedFlag(1);
        snapshot.setAgreementFlag(1);
        snapshot.setAgreementScope(null);
        snapshot.setAgreementValidTo(null);
        snapshot.setTrainingContent(null);
        snapshot.setConsultationContact("=2+5");
        snapshot.setOtherNote("-2+5");
        return snapshot;
    }

    @Test
    void 空欄の代わりのハイフンにはアポストロフィが付かない() {
        String csv = new String(exportService.csv(snapshot()), StandardCharsets.UTF_8);
        assertThat(csv).contains("教育訓練の内容,-\n");
        assertThat(csv).contains("労使協定の対象の範囲,-\n");
        assertThat(csv).contains("労使協定の有効期間の末日,-\n");
        assertThat(csv).doesNotContain(",'-\n");
    }

    @Test
    void 入力された数式らしい文にはアポストロフィが付く() {
        String csv = new String(exportService.csv(snapshot()), StandardCharsets.UTF_8);
        assertThat(csv).contains("キャリアコンサルティングの相談窓口,'=2+5\n");
        assertThat(csv).contains("その他参考になる事項,'-2+5\n");
    }
}
