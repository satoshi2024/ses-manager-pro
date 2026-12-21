package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.skillsheet.CareerPhases;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #867: スキルシート出力と同じ工程見出し（「試験」を含む正式名・短縮形）の ● が
 * 履歴書取込で黙って欠落しないこと。見出し判定は完全一致のため、部分一致の
 * 「基本情報」「試験結果」等は工程列にしない。
 */
class CareerTableExtractorPhaseWordsTest {

    private final SkillNameNormalizer skills = SkillNameNormalizer.defaultInstance();

    private ResumeGridParser parser() {
        ResumeGridParser parser = new ResumeGridParser(new StationDictionary());
        LocalDate today = LocalDate.of(2026, 12, 1);
        parser.setClock(Clock.fixed(today.atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(),
                ZoneId.of("Asia/Tokyo")));
        return parser;
    }

    /** 出力側の見出し（正式名・短縮形）はすべて工程列として認識する。 */
    @Test
    void 出力側の工程見出しはすべて工程列になる() {
        for (String label : CareerPhases.LABELS.values()) {
            assertThat(CareerTableExtractor.classify(label))
                    .as("LABELS: %s", label)
                    .isEqualTo(CareerTableExtractor.ColumnType.PHASE);
        }
        for (String label : CareerPhases.SHORT_LABELS.values()) {
            assertThat(CareerTableExtractor.classify(label))
                    .as("SHORT_LABELS: %s", label)
                    .isEqualTo(CareerTableExtractor.ColumnType.PHASE);
        }
        // 同義語側（CareerPhases.parse が TEST へ寄せる語）も列見出しで読める
        assertThat(CareerTableExtractor.classify("受入試験"))
                .isEqualTo(CareerTableExtractor.ColumnType.PHASE);
    }

    /** 部分一致では工程列にしない（誤認識防止）。 */
    @Test
    void 部分一致の見出しは工程列にならない() {
        assertThat(CareerTableExtractor.classify("基本情報"))
                .isNotEqualTo(CareerTableExtractor.ColumnType.PHASE);
        assertThat(CareerTableExtractor.classify("試験結果"))
                .isNotEqualTo(CareerTableExtractor.ColumnType.PHASE);
        assertThat(CareerTableExtractor.classify("要件確認"))
                .isNotEqualTo(CareerTableExtractor.ColumnType.PHASE);
        assertThat(CareerTableExtractor.classify("詳細資料"))
                .isNotEqualTo(CareerTableExtractor.ColumnType.PHASE);
    }

    /** 正式名の見出し行（#867 の再現形）で「試験」列の ● が TEST になる。 */
    @Test
    void 試験列のマークがTEST工程になる() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "山田 太郎");
        f.row(2, "No", "期間", "業務内容", "要件定義", "基本設計", "詳細設計", "製造", "試験", "運用保守");
        f.row(3, 1, "2024/4～2025/3", "■受発注システム更改", "●", "●", "●", "●", "●");
        f.row(4, 2, "2025/4～現在", "■基幹システム保守", null, null, "●", "●", "●", "●");

        List<CareerPart> careers = parser().parse(f.grid(), skills).getCareers();

        assertThat(careers).hasSize(2);
        assertThat(careers.get(0).getPhases())
                .isEqualTo("REQUIREMENT,BASIC_DESIGN,DETAIL_DESIGN,DEVELOPMENT,TEST");
        assertThat(careers.get(1).getPhases())
                .isEqualTo("DETAIL_DESIGN,DEVELOPMENT,TEST,OPERATION");
    }

    /** 短縮形の見出し行（スキルシートExcelの列見出し）でも全工程が読める。 */
    @Test
    void 短縮形の見出しでも全工程が読める() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "山田 太郎");
        f.row(2, "No", "期間", "業務内容", "要件", "基本", "詳細", "製造", "試験", "運用");
        f.row(3, 1, "2024/4～2025/3", "■受発注システム更改", "●", "●", "●", "●", "●", "●");

        List<CareerPart> careers = parser().parse(f.grid(), skills).getCareers();

        assertThat(careers).hasSize(1);
        assertThat(careers.get(0).getPhases())
                .isEqualTo("REQUIREMENT,BASIC_DESIGN,DETAIL_DESIGN,DEVELOPMENT,TEST,OPERATION");
    }
}
