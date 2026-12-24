package com.ses.common.util;

import jakarta.mail.internet.InternetAddress;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #1231: 差出人に会社の表示名を付け、アドレスだけにしない。 */
class MailFromAddressTest {

    @Test
    void 表示名付きの差出人になる() throws Exception {
        String formatted = MailFromAddress.format("noreply@example.com", "東都システム株式会社");
        InternetAddress parsed = new InternetAddress(formatted);
        assertEquals("noreply@example.com", parsed.getAddress());
        assertEquals("東都システム株式会社", parsed.getPersonal());
    }

    @Test
    void 表示名が空なら製品名で代用する() throws Exception {
        for (String name : new String[]{null, "", "  "}) {
            InternetAddress parsed = new InternetAddress(
                    MailFromAddress.format("noreply@example.com", name));
            assertEquals("SES Manager Pro", parsed.getPersonal());
            assertEquals("noreply@example.com", parsed.getAddress());
        }
    }

    @Test
    void 既に表示名付きの設定は二重に付けない() {
        String already = "Example Inc <noreply@example.com>";
        assertEquals(already, MailFromAddress.format(already, "東都システム株式会社"));
    }

    @Test
    void 表示名の改行やヘッダを壊す文字は取り除く() {
        String formatted = MailFromAddress.format(
                "noreply@example.com", "会社\r\nBcc: evil@example.com <x>");
        assertFalse(formatted.contains("\r"));
        assertFalse(formatted.contains("\n"));
        assertTrue(formatted.endsWith("<noreply@example.com>"), formatted);
    }
}
