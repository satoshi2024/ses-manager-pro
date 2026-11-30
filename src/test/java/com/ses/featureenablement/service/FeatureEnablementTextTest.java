package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * ENT-FE-C1b（review P3-2）: 理由と設定の値の文字の検査。日本語の改行・全角の空白・絵文字・異体字は使え、制御文字・零幅文字・双方向の制御文字・
 * 行と段落の区切り・対にならない surrogate は 400、見える文字の無い理由は入力なし。
 */
class FeatureEnablementTextTest {

    @Test
    void 日本語の改行と全角の空白と絵文字と異体字は使え改行はLFにそろい前後の空白を除く() {
        assertThat(FeatureEnablementText.requiredReason("　一行目\r\n二　行目\r三行目 ")).isEqualTo("一行目\n二　行目\n三行目");
        for (String valid : List.of("辻\uDB40\uDD00さん以外の案内", "確認済み\uD83D\uDC4D", "が", "か\u3099", "ﾊﾞｯﾁ", "①②③〜", "한국어", "简体")) {
            assertThat(FeatureEnablementText.requiredReason(valid)).as(valid).isEqualTo(valid);
        }
        assertThat(FeatureEnablementText.checked(null)).isNull();
        assertThat(FeatureEnablementText.singleLine("一行目\n二行目")).isEqualTo("一行目 二行目");
    }

    @Test
    void 制御文字と零幅文字と双方向の制御文字と行の区切りと対にならないsurrogateは拒む() {
        for (int codePoint : new int[]{0x00, 0x07, 0x09, 0x0B, 0x1B, 0x7F, 0x85, 0xAD, 0x061C, 0x180E, 0x200B, 0x200C, 0x200D, 0x200E,
                0x200F, 0x2028, 0x2029, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2060, 0x2066, 0x2067, 0x2068, 0x2069, 0xFEFF,
                0xFFF9, 0xE0001, 0xD800, 0xDFFF,
                // ENT-FE-C4（c12b P3-6）: 未割当て（表示しない領域を含む）と私用領域（外字）
                0x2065, 0xFFF0, 0xFFF8, 0xE0080, 0x0378, 0xE000, 0xF8FF, 0xF0000, 0x10FFFD}) {
            String text = "理" + (Character.isBmpCodePoint(codePoint) ? String.valueOf((char) codePoint)
                    : Character.toString(codePoint)) + "由";
            BusinessException rejected = catchThrowableOfType(() -> FeatureEnablementText.requiredReason(text),
                    BusinessException.class);
            assertThat(rejected).as("U+%04X", codePoint).isNotNull();
            assertThat(rejected.getCode()).isEqualTo(400);
            assertThat(rejected.getMessageKey()).isEqualTo("error.featureEnablement.textInvalidCharacter");
        }
    }

    @Test
    void 見える文字の無い理由は入力なしで任意の理由はnullになり長さは500文字まで() {
        for (String blank : new String[]{null, "", " ", "\u3000\n", "\u00A0\u2003", "\u3164\uFFA0", "\u115F\u1160", "\u2800",
                "\u0301\uFE0F", "\uD834\uDD59", "\uD834\uDD59\u2800"}) {
            BusinessException rejected = catchThrowableOfType(() -> FeatureEnablementText.requiredReason(blank),
                    BusinessException.class);
            assertThat(rejected).isNotNull();
            assertThat(rejected.getMessageKey()).isEqualTo("error.featureEnablement.reasonRequired");
            assertThat(FeatureEnablementText.optionalReason(blank)).isNull();
        }
        assertThat(FeatureEnablementText.requiredReason("あ".repeat(500))).hasSize(500);
        BusinessException tooLong = catchThrowableOfType(() -> FeatureEnablementText.optionalReason("あ".repeat(501)),
                BusinessException.class);
        assertThat(tooLong.getMessageKey()).isEqualTo("error.featureEnablement.reasonTooLong");
    }

    /** ENT-FE-C2b（P3-6）: 前後を除くと空になる理由（制御文字だけ・空白だけ）は、必須の検査を通らない。 */
    @Test
    void 前後を除くと空になる理由は通らない() {
        for (String text : List.of("\u0001", "\u001F ", " \u0000 ")) {
            BusinessException rejected = catchThrowableOfType(() -> FeatureEnablementText.requiredReason(text),
                    BusinessException.class);
            assertThat(rejected).isNotNull();
            assertThat(rejected.getMessageKey()).isEqualTo("error.featureEnablement.textInvalidCharacter");
        }
        for (int codePoint = 0; codePoint <= 0xFFFF; codePoint++) {
            String text = String.valueOf((char) codePoint);
            String stored;
            try {
                stored = FeatureEnablementText.requiredReason(text);
            } catch (BusinessException rejected) {
                continue;
            }
            assertThat(stored.trim()).as("U+%04X", codePoint).isNotEmpty();
        }
    }

    @Test
    void 長い文は文字を分割せずに分ける() {
        String text = "\uD83D\uDC4D".repeat(251);
        List<String> parts = FeatureEnablementText.parts(text, 250);
        assertThat(parts).hasSize(2);
        assertThat(String.join("", parts)).isEqualTo(text);
        assertThat(parts.get(0).codePointCount(0, parts.get(0).length())).isEqualTo(250);
    }
}
