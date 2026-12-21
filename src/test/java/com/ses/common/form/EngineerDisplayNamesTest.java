package com.ses.common.form;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** #864: イニシャル未設定時の要員表示名フォールバック（全帳票共通）。 */
class EngineerDisplayNamesTest {

    @Test
    void イニシャルがあればそのまま使う() {
        assertEquals("K.Y", EngineerDisplayNames.of(" K.Y ", "コバヤシ ナナミ", "小林 七海"));
    }

    @Test
    void イニシャル未設定はカナ先頭1文字にドットを付ける() {
        assertEquals("コ.", EngineerDisplayNames.of(null, "コバヤシ ナナミ", "小林 七海"));
        assertEquals("コ.", EngineerDisplayNames.of("  ", "コバヤシ ナナミ", "小林 七海"));
    }

    @Test
    void カナも未設定は氏名先頭1文字にドットを付ける() {
        assertEquals("小.", EngineerDisplayNames.of(null, null, "小林 七海"));
    }

    @Test
    void すべて未設定はnullでフルネームを漏らさない() {
        assertNull(EngineerDisplayNames.of(null, null, null));
        assertNull(EngineerDisplayNames.of("", " ", ""));
    }
}
