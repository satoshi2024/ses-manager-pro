package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.VisibleText;

import java.util.ArrayList;
import java.util.List;

/**
 * 画面で入力する文（開く・閉じる・設定を変える理由、設定の値）の検査（ENT-FE-C1b。文字ごとの規則は {@link VisibleText}）。
 *
 * <ul>
 *   <li>改行（LF・CR）のほかの制御文字、零幅文字・双方向の制御文字など書式の文字（Unicode の {@code Cf}）、行・段落の区切り
 *       （U+2028・U+2029）、対にならない surrogate、私用領域（外字）、未割当ての文字は 400。履歴・監査・通知の表示を、見た目と違う並びや
 *       見えない文字、環境で変わる文字にさせない。</li>
 *   <li>全角の空白と改行は使える（CRLF は LF にそろえる）。</li>
 *   <li>目に見える文字が1つも無い理由（空白・結合文字・見えない文字だけ）は、入力されていないものとして 400。</li>
 * </ul>
 */
public final class FeatureEnablementText {

    /** 理由の長さの上限（履歴・開放状態の列は VARCHAR(500)）。 */
    public static final int REASON_MAX = 500;

    private FeatureEnablementText() {
    }

    /** 必須の理由（前後の空白を除いて {@value #REASON_MAX} 文字以内）。 */
    public static String requiredReason(String text) {
        String value = optionalReason(text);
        if (value == null) {
            throw BusinessException.of(400, "error.featureEnablement.reasonRequired");
        }
        return value;
    }

    /** 任意の理由（入力されていなければ null）。 */
    public static String optionalReason(String text) {
        String value = checked(text);
        if (value == null || !VisibleText.hasVisible(value)) {
            return null;
        }
        value = value.strip();
        if (value.length() > REASON_MAX) {
            throw BusinessException.of(400, "error.featureEnablement.reasonTooLong", REASON_MAX);
        }
        return value;
    }

    /** 使えない文字を含む文を 400 にする（null はそのまま。CRLF・CR は LF にそろえる）。 */
    public static String checked(String text) {
        if (text == null) {
            return null;
        }
        text.codePoints().forEach(codePoint -> {
            if (!allowed(codePoint)) {
                throw BusinessException.of(400, "error.featureEnablement.textInvalidCharacter");
            }
        });
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /** 1行にした文（改行を空白にする。通知・監査に使う）。 */
    static String singleLine(String text) {
        return text.replace('\n', ' ');
    }

    /** 長い文を、文字を分割せずに max 文字ごとに分ける。 */
    static List<String> parts(String text, int max) {
        List<String> parts = new ArrayList<>();
        int from = 0;
        while (from < text.length()) {
            int remaining = text.codePointCount(from, text.length());
            int to = text.offsetByCodePoints(from, Math.min(max, remaining));
            parts.add(text.substring(from, to));
            from = to;
        }
        return parts;
    }

    private static boolean allowed(int codePoint) {
        return codePoint == '\n' || codePoint == '\r' || !VisibleText.isUnusable(codePoint);
    }
}
