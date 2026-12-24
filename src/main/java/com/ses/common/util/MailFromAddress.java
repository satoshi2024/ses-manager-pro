package com.ses.common.util;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import java.nio.charset.StandardCharsets;

/**
 * メールの差出人（From）の組み立て（#1231）。
 *
 * <p>アドレスだけだと受け取る人にどの会社からのメールか開くまで分からないため、
 * 表示名（発行法人の名前／会社名設定）を付けて {@code 表示名 <アドレス>} の形にする。
 * 表示名はヘッダへ入る値なので、改行・制御文字を取り除いてヘッダ注入を防ぐ。
 * 差出人設定自体が既に表示名付き（{@code 名前 <アドレス>}）の場合はそのまま使う。</p>
 */
public final class MailFromAddress {

    /** 会社名が未設定の環境での表示名（ポータルメール・帳票の既定と揃える）。 */
    public static final String FALLBACK_DISPLAY_NAME = "SES Manager Pro";

    private MailFromAddress() {
    }

    /**
     * 表示名付きの差出人を返す。表示名が空なら {@link #FALLBACK_DISPLAY_NAME} を使う。
     * アドレスとして読めない設定値は、送信自体を止めないようそのまま返す
     * （不正な差出人はSMTP側のエラーとして配信履歴に残る）。
     */
    public static String format(String fromAddress, String displayName) {
        if (fromAddress == null || fromAddress.isBlank()) {
            return fromAddress;
        }
        String address = fromAddress.trim();
        if (address.contains("<")) {
            // 既に表示名付きで設定されている場合は二重に付けない。
            return address;
        }
        String name = sanitizeDisplayName(displayName);
        if (name.isEmpty()) {
            name = FALLBACK_DISPLAY_NAME;
        }
        try {
            return new InternetAddress(address, name, StandardCharsets.UTF_8.name()).toString();
        } catch (AddressException | java.io.UnsupportedEncodingException e) {
            return address;
        }
    }

    /** 表示名から改行・制御文字・ヘッダを壊す文字を取り除く。 */
    public static String sanitizeDisplayName(String displayName) {
        if (displayName == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(displayName.length());
        for (int i = 0; i < displayName.length(); i++) {
            char c = displayName.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '"' || c == '<' || c == '>' || c == '\\') {
                out.append(' ');
            } else {
                out.append(c);
            }
        }
        return out.toString().trim().replaceAll("\\s+", " ");
    }
}
