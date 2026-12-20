package com.ses.common.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** #795: LIKEワイルドカードのエスケープ。 */
class LikeEscapeTest {

    @Test
    void escapesWildcardsAndEscapeCharacter() {
        assertThat(LikeEscape.escape("%")).isEqualTo("\\%");
        assertThat(LikeEscape.escape("_")).isEqualTo("\\_");
        assertThat(LikeEscape.escape("a\\b%c_d")).isEqualTo("a\\\\b\\%c\\_d");
        assertThat(LikeEscape.escape("山田")).isEqualTo("山田");
        assertThat(LikeEscape.escape(null)).isNull();
    }
}
