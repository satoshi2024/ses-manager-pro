package com.ses.privacy.production.dsar;

import com.ses.common.util.VisibleText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** 本人請求の設定の値の規則（ENT-FE-C3）。画面の検査・開く時の条件・業務の読取りが同じ規則を使う。 */
class PrivacyDsarRulesTest {

    @Test
    void 回答の日数は1から366までの整数だけ() {
        assertThat(PrivacyDsarRules.parseDueDays("1")).isEqualTo(1);
        assertThat(PrivacyDsarRules.parseDueDays(" 30 ")).isEqualTo(30);
        assertThat(PrivacyDsarRules.parseDueDays("366")).isEqualTo(366);
        for (String invalid : new String[]{null, "", " ", "0", "-1", "367", "14日", "1.5", "P30D", "30d", "99999999999"}) {
            assertThat(PrivacyDsarRules.parseDueDays(invalid)).as("%s", invalid).isNull();
        }
    }

    @Test
    void 開示する資料の保存期間は1時間から366日までで単位の無い数値は日数() {
        assertThat(PrivacyDsarRules.parsePackageMaxAge("30")).isEqualTo(Duration.ofDays(30));
        assertThat(PrivacyDsarRules.parsePackageMaxAge("12h")).isEqualTo(Duration.ofHours(12));
        assertThat(PrivacyDsarRules.parsePackageMaxAge("PT12H")).isEqualTo(Duration.ofHours(12));
        assertThat(PrivacyDsarRules.parsePackageMaxAge("1h")).isEqualTo(Duration.ofHours(1));
        assertThat(PrivacyDsarRules.parsePackageMaxAge("366")).isEqualTo(Duration.ofDays(366));
        for (String invalid : new String[]{null, "", "0", "59m", "367", "-1", "30日", "abc", "8785h"}) {
            assertThat(PrivacyDsarRules.parsePackageMaxAge(invalid)).as("%s", invalid).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"30", "1", "366", "1h", "36h", "90m", "PT25H30M"})
    void 保存期間の決まった書き方は同じ値に戻る(String value) {
        Duration parsed = PrivacyDsarRules.parsePackageMaxAge(value);
        assertThat(PrivacyDsarRules.parsePackageMaxAge(PrivacyDsarRules.formatPackageMaxAge(parsed))).isEqualTo(parsed);
    }

    @Test
    void 保存期間は日数と時間数にそろえる() {
        assertThat(PrivacyDsarRules.formatPackageMaxAge(Duration.ofDays(30))).isEqualTo("30");
        assertThat(PrivacyDsarRules.formatPackageMaxAge(Duration.ofHours(720))).isEqualTo("30");
        assertThat(PrivacyDsarRules.formatPackageMaxAge(Duration.ofHours(36))).isEqualTo("36h");
        assertThat(PrivacyDsarRules.formatPackageMaxAge(Duration.ofMinutes(90))).isEqualTo("PT1H30M");
    }

    @ParameterizedTest
    @ValueSource(strings = {"本人確認手順書 第3版", "DSAR-SOP-2026.1", "D06-NF07-2026-0006", "手順書１", "Identity check, v2 (2026/11)"})
    void 手順書の名称は入力した文のまま受け付ける(String value) {
        assertThat(PrivacyDsarRules.identityRule(value)).isEqualTo(value);
        assertThat(PrivacyDsarRules.identityRule("  " + value + "\u3000")).as("前後の空白だけを除く").isEqualTo(value);
    }

    @Test
    void 手順書の名称の長さと使えない文字と仮の名称を拒む() {
        assertThat(PrivacyDsarRules.identityRule("あ".repeat(64))).hasSize(64);
        assertThat(PrivacyDsarRules.identityRule("\uD867\uDE3D".repeat(64))).as("文字数で数える").isNotNull();
        for (String invalid : new String[]{null, "", "   ", "手順書", "あ".repeat(65), "手順書\n第3版", "手順書\t第3版",
                "手順書\u202E第3版", "手順書\u200B第3版", "手順書\u2028第3版", "手順書\uE000第3版", "手順書\uD800第3版",
                "----", "本人確認手順書（未定）", "手順書 TBD", "手順書 ＴＢＤ", "todo list", "手順書 draft 1", "サンプル手順書",
                "none", "NULL", "N-A"}) {
            assertThat(PrivacyDsarRules.identityRule(invalid)).as("%s", invalid).isNull();
        }
    }

    /** 見た目に何も出ない文字は、理由の検査と同じ集合（VisibleText）で拒む（開示する資料に「見えない名称」を載せない）。 */
    @Test
    void 手順書の名称は見えない文字を含めば拒む() {
        for (String invisible : new String[]{"\u115F", "\u1160", "\u3164", "\uFFA0", "\u2800", "\uD834\uDD59"}) {
            assertThat(VisibleText.isInvisible(invisible.codePointAt(0))).isTrue();
            assertThat(PrivacyDsarRules.identityRule(invisible.repeat(4))).isNull();
            assertThat(PrivacyDsarRules.identityRule("手順書" + invisible + "第3版")).isNull();
        }
        assertThat(VisibleText.isInvisible('版')).isFalse();
    }

    /** ENT-FE-C4（c3b P3-6）: 異体字の選択等の結合文字は、見た目が同じで値の違う名称を作れるため使えない。 */
    @Test
    void 手順書の名称は異体字の選択と表示に出ない結合文字を含めば拒む() {
        for (int mark : new int[]{0x034F, 0x17B4, 0x17B5, 0x180B, 0x180D, 0xFE00, 0xFE0E, 0xFE0F, 0xE0100, 0xE01EF}) {
            assertThat(VisibleText.isDefaultIgnorableMark(mark)).as("U+%04X", mark).isTrue();
            assertThat(PrivacyDsarRules.identityRule("手順書" + Character.toString(mark) + "第3版")).as("U+%04X", mark).isNull();
        }
        for (int usable : new int[]{0x0301, 0x3099, 0xFE20, '版'}) {
            assertThat(VisibleText.isDefaultIgnorableMark(usable)).as("U+%04X", usable).isFalse();
        }
        assertThat(PrivacyDsarRules.identityRule("手順書\u2065第3版")).as("未割当て").isNull();
        assertThat(PrivacyDsarRules.identityRule("手順書（\uFA10）第3版")).as("互換漢字は統合漢字になる").isEqualTo("手順書（\u585A）第3版");
    }

    /** 見た目が同じ名称を「変わった」と扱わない（NFC にそろえる。分解した濁点の入力・DB の値も同じ値になる）。 */
    @Test
    void 手順書の名称はNFCにそろえる() {
        String composed = "本人確認ガイド 第3版";
        String decomposed = java.text.Normalizer.normalize(composed, java.text.Normalizer.Form.NFD);
        assertThat(decomposed).isNotEqualTo(composed);
        assertThat(PrivacyDsarRules.identityRule(decomposed)).isEqualTo(composed);
        assertThat(PrivacyDsarRules.identityRule(composed)).isEqualTo(composed);
        assertThat(new PrivacyDsarSettings(decomposed, 30, Duration.ofDays(30)))
                .isEqualTo(new PrivacyDsarSettings(composed, 30, Duration.ofDays(30)));
        assertThat(PrivacyDsarRules.identityRule("が".repeat(64))).hasSize(64);
        assertThat(PrivacyDsarRules.identityRule(java.text.Normalizer.normalize("が".repeat(64), java.text.Normalizer.Form.NFD)))
                .as("文字数は NFC にそろえた後で数える").hasSize(64);
        assertThat(PrivacyDsarRules.identityRule("手順書１")).as("全角の数字は NFC では変わらない").isEqualTo("手順書１");
    }

    @Test
    void 使えない値は設定の組に入らず未設定になる() {
        PrivacyDsarSettings settings = new PrivacyDsarSettings("手順書 TBD", 0, Duration.ofMinutes(1));
        assertThat(settings).isEqualTo(PrivacyDsarSettings.NONE);
        assertThat(new PrivacyDsarSettings(" 本人確認手順書 第3版 ", 30, Duration.ofDays(30)))
                .isEqualTo(new PrivacyDsarSettings("本人確認手順書 第3版", 30, Duration.ofDays(30)));
    }
}
