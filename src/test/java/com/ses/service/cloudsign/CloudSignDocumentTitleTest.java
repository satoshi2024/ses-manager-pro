package com.ses.service.cloudsign;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** #1182: 相手に届く件名は社内IDではなく契約形態＋契約番号にする。 */
class CloudSignDocumentTitleTest {

    @Test
    void 契約形態と契約番号で件名を作る() {
        assertEquals("準委任契約書 C-202701-0004",
                CloudSignDocumentTitle.of("準委任", "C-202701-0004"));
        assertEquals("派遣契約書 C-202701-0005",
                CloudSignDocumentTitle.of("派遣", "C-202701-0005"));
        assertEquals("請負契約書 C-202701-0006",
                CloudSignDocumentTitle.of("請負契約", "C-202701-0006"));
    }

    @Test
    void 形態不明時は契約書と契約番号にする() {
        assertEquals("契約書 C-202701-0004", CloudSignDocumentTitle.of(null, "C-202701-0004"));
        assertEquals("契約書 C-202701-0004", CloudSignDocumentTitle.of("  ", "C-202701-0004"));
    }
}
