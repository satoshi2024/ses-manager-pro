package com.ses.service.gl.etax;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 電子申告のCSVで使う文字。Shift-JIS で、使える漢字は JIS X 0208 の第1・第2水準だけ
 * （e-Tax「CSV形式データ作成に当たっての留意事項」）。丸数字や「髙」などの拡張文字は使えない。
 */
public final class EtaxText {

    /** Excel と e-Tax が読む Shift-JIS。拡張文字は {@link #unusable} で除く。 */
    public static final Charset CSV_CHARSET = Charset.forName("windows-31j");

    private static final Pattern HALF_KANA = Pattern.compile("[\\uFF61-\\uFF9F]+");

    private EtaxText() {
    }

    /** 使えない文字を、出てきた順に重ならないよう返す。 */
    public static List<String> unusable(String value) {
        List<String> result = new ArrayList<>();
        if (value == null) {
            return result;
        }
        value.codePoints().forEach(cp -> {
            String ch = new String(Character.toChars(cp));
            if (!usable(ch) && !result.contains(ch)) {
                result.add(ch);
            }
        });
        return result;
    }

    private static boolean usable(String ch) {
        byte[] bytes;
        try {
            ByteBuffer buffer = CSV_CHARSET.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(ch));
            bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
        } catch (CharacterCodingException e) {
            return false;
        }
        if (bytes.length == 1) {
            int b = bytes[0] & 0xFF;
            return b >= 0x20 && b <= 0x7E;
        }
        int lead = bytes[0] & 0xFF;
        int trail = bytes[1] & 0xFF;
        int row = (lead <= 0x9F ? lead - 0x81 : lead - 0xC1) * 2 + 1 + (trail >= 0x9F ? 1 : 0);
        // 1〜8区=記号・英数・かな・罫線、16〜47区=第1水準、48〜84区=第2水準。13区と89区以上は機種依存文字。
        return row <= 8 || (row >= 16 && row <= 84);
    }

    /** 文字の値を、中身を変えずにCSVへ書ける形へそろえる（改行→全角空白、半角カナ→全角、「,」「"」「'」→全角）。 */
    public static String cell(String value) {
        if (value == null) {
            return "";
        }
        String s = value.strip().replaceAll("\\s*[\\r\\n]+\\s*", "　").replace('\t', '　');
        s = HALF_KANA.matcher(s).replaceAll(m -> Normalizer.normalize(m.group(), Normalizer.Form.NFKC));
        return variants(s).replace(',', '，').replace('"', '”');
    }

    /** 全角で書く欄の値。半角の英数・記号・空白も全角にする。 */
    public static String fullWidth(String value) {
        StringBuilder sb = new StringBuilder();
        for (char c : cell(value).toCharArray()) {
            if (c == ' ') {
                sb.append('　');
            } else if (c > 0x20 && c <= 0x7E) {
                sb.append((char) (c + 0xFEE0));
            } else {
                sb.append(c);
            }
        }
        return variants(sb.toString());
    }

    /** 同じ字の別のcode pointを、Shift-JIS に書けるほうへそろえる。 */
    private static String variants(String s) {
        return s.replace('\u301C', '\uFF5E').replace('\u2212', '\uFF0D').replace('\u2014', '\u2015')
                .replace('\u2016', '\u2225').replace('\u00A2', '\uFFE0').replace('\u00A3', '\uFFE1')
                .replace('\'', '\u2019').replace('\uFF07', '\u2019')
                .replace('\u00AC', '\uFFE2').replace('\u00A5', '\uFFE5').replace('\u00A0', '　');
    }

    public static int length(String value) {
        return value == null ? 0 : value.codePointCount(0, value.length());
    }
}
