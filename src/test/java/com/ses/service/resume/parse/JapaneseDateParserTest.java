package com.ses.service.resume.parse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class JapaneseDateParserTest {

    @ParameterizedTest
    @CsvSource({
            "2025/3～現在, 2025-03-01, , true",
            "2024.7～現在, 2024-07-01, , true",
            "2020.9-2021.1, 2020-09-01, 2021-01-31, false",
            "2019年4月～2020年3月, 2019-04-01, 2020-03-31, false",
            "令和2年4月～令和3年3月, 2020-04-01, 2021-03-31, false",
            "平成31年4月～令和元年9月, 2019-04-01, 2019-09-30, false",
            "H30.4 - R2.3, 2018-04-01, 2020-03-31, false",
            "2021-06-15 ～ 2022-01-10, 2021-06-15, 2022-01-10, false",
            "２０２２年１０月〜継続中, 2022-10-01, , true"
    })
    void 期間の表記を読む(String text, LocalDate from, LocalDate to, boolean ongoing) {
        JapaneseDateParser.Period period = JapaneseDateParser.parsePeriod(text);
        assertThat(period.from()).isEqualTo(from);
        assertThat(period.to()).isEqualTo(to);
        assertThat(period.ongoing()).isEqualTo(ongoing);
    }

    @Test
    void 日付のシリアル値は他に日付が無いときだけ読む() {
        assertThat(JapaneseDateParser.parseDate("45017")).contains(LocalDate.of(2023, 4, 1));
        assertThat(JapaneseDateParser.parseDate("昭和60年1月15日")).contains(LocalDate.of(1985, 1, 15));
        assertThat(JapaneseDateParser.parseDate("経験 3 年")).isEmpty();
    }

    @Test
    void 範囲の区切りで終わる期間を見分ける() {
        assertThat(JapaneseDateParser.endsWithRangeSeparator("2020.9-")).isTrue();
        assertThat(JapaneseDateParser.endsWithRangeSeparator("2020年9月～")).isTrue();
        assertThat(JapaneseDateParser.startsWithRangeSeparator("～2021年1月")).isTrue();
        assertThat(JapaneseDateParser.endsWithRangeSeparator("2020年9月")).isFalse();
    }
}
