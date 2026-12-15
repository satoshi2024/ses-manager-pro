package com.ses.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** CRM 重複候補照合キーの規則（#538）。 */
class CrmNormalizeTest {

    @Test
    void emailKeyは前後空白と全角と大文字小文字だけを同一視する() {
        assertEquals("qa11-lead@example.com", CrmNormalize.emailKey("  QA11-Lead@Example.com "));
        assertEquals("test@example.com", CrmNormalize.emailKey("ｔｅｓｔ＠example.com"));
        // ハイフンの有無は別アドレスとして区別する
        assertNotEquals(CrmNormalize.emailKey("qa11-lead@example.com"),
                CrmNormalize.emailKey("qa11lead@example.com"));
    }

    @Test
    void emailKeyは内部の空白を除去せず別アドレスとして区別する() {
        // 仕様は「前後空白のみ同一視」。内部空白を含むアドレスは @Email を通らないため、
        // 除去して空白なしアドレスと同一視しない。
        assertEquals("a b@example.com", CrmNormalize.emailKey(" a b@example.com "));
        assertNotEquals(CrmNormalize.emailKey("a b@example.com"),
                CrmNormalize.emailKey("ab@example.com"));
    }

    @Test
    void emailKeyは空ならnullになる() {
        assertNull(CrmNormalize.emailKey(null));
        assertNull(CrmNormalize.emailKey("  "));
    }
}
