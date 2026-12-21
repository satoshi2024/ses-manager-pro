package com.ses.dto.skillsheet;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CareerPhasesTest {

    @Test
    void 日本語表記と同義語を正規コードへ寄せる() {
        assertThat(CareerPhases.parse("要件定義、外部設計、内部設計、実装、結合テスト、保守"))
                .containsExactly("REQUIREMENT", "BASIC_DESIGN", "DETAIL_DESIGN",
                        "DEVELOPMENT", "TEST", "OPERATION");
    }

    @Test
    void 範囲表記は間の工程も含める() {
        assertThat(CareerPhases.parse("基本設計〜製造"))
                .containsExactly("BASIC_DESIGN", "DETAIL_DESIGN", "DEVELOPMENT");
        assertThat(CareerPhases.normalize("詳細設計~テスト"))
                .isEqualTo("DETAIL_DESIGN,DEVELOPMENT,TEST");
    }

    @Test
    void 対応付けできない語と空は落とす() {
        assertThat(CareerPhases.parse("PMO、環境構築")).isEmpty();
        assertThat(CareerPhases.parse(null)).isEmpty();
        assertThat(CareerPhases.normalize("")).isNull();
        assertThat(CareerPhases.normalize("DEVELOPMENT,REQUIREMENT"))
                .isEqualTo("REQUIREMENT,DEVELOPMENT");
    }
}
