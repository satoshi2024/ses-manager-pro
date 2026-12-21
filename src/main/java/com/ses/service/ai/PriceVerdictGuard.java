package com.ses.service.ai;

import com.ses.dto.ai.MatchScore;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI説明の単価表現が規則判定と矛盾していないかを確かめる後処理（#834）。
 *
 * <p>プロンプトへ規則判定の事実文を渡しても、AIが「上限を超える案件を範囲内」と
 * 誤説明することがあった。判定はAIの自由記述に委ねず、矛盾する説明は採用せず
 * 規則の理由へ倒すための検査。否定形（「範囲内に収まっていない」等）は
 * 正しい説明なので矛盾にしない。検出漏れはあり得るため、事実文の提示と併用する。</p>
 */
public final class PriceVerdictGuard {

    /** 単価・金額の文脈語。「収ま」「超過」単体は期間・経験年数等にも当たるため近傍必須（#834）。 */
    private static final String PRICE_CONTEXT = "(?:単価|金額|予算|上限|下限|レンジ|範囲|円)";
    /** 範囲内である旨の表現。 */
    private static final Pattern IN_CLAIM = Pattern.compile(
            "範囲内|レンジ内|想定範囲|単価帯[^。]{0,12}(?:整合|合致|一致)"
                    + "|単価[^。]{0,12}(?:整合|合致)"
                    + "|" + PRICE_CONTEXT + "[^。]{0,16}収ま");
    /** 範囲外である旨の表現。 */
    private static final Pattern OUT_CLAIM = Pattern.compile("レンジ外|範囲外");
    /** 上限・予算を上回る旨の表現（単価と無関係な「経験が上回る」等は拾わない）。 */
    private static final Pattern ABOVE_CLAIM = Pattern.compile(
            "上限を(?:上回|超え)|予算を(?:上回|超え)|単価を(?:上回|超え)|円を(?:上回|超え)|やや上回"
                    + "|" + PRICE_CONTEXT + "[^。]{0,16}超過");
    /** 下限を下回る旨の表現。 */
    private static final Pattern BELOW_CLAIM = Pattern.compile(
            "下限を(?:下回|割)|下限未満|円を下回|やや下回");
    /** 直後に続く否定形。 */
    private static final Pattern NEGATION = Pattern.compile(
            "^(?:っていない|っておらず|ってない|ていない|ておらず|てない|ておりません|ません|ではない|でない|らない|らず|ずに|ず|ない)");
    /** 「範囲内に収まっていない」「範囲内かは判定できない」のように少し離れて否定・留保される形。 */
    private static final Pattern NEARBY_NEGATION = Pattern.compile(
            "収まっていない|収まっておらず|収まらない|ではない|でない|判定できない|判定できません");

    private PriceVerdictGuard() {
    }

    /** 説明文が規則判定と矛盾するか。判定・文が無い場合は矛盾なしとして扱う。 */
    public static boolean contradicts(MatchScore.PriceVerdict verdict, String... texts) {
        if (verdict == null || texts == null) {
            return false;
        }
        for (String text : texts) {
            if (text == null || text.isBlank()) {
                continue;
            }
            boolean inClaim = hasClaim(IN_CLAIM, text);
            boolean outClaim = hasClaim(OUT_CLAIM, text);
            boolean aboveClaim = hasClaim(ABOVE_CLAIM, text);
            boolean belowClaim = hasClaim(BELOW_CLAIM, text);
            boolean contradiction = switch (verdict) {
                case ABOVE_MAX -> inClaim || belowClaim;
                case BELOW_MIN -> inClaim || aboveClaim;
                case IN_RANGE -> outClaim || aboveClaim || belowClaim;
                case UNREGISTERED -> inClaim || outClaim || aboveClaim || belowClaim;
            };
            if (contradiction) {
                return true;
            }
        }
        return false;
    }

    /** 否定形を伴わない主張が1つでもあるか。 */
    private static boolean hasClaim(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            String rest = text.substring(matcher.end(),
                    Math.min(text.length(), matcher.end() + 14));
            if (!NEGATION.matcher(rest).find() && !NEARBY_NEGATION.matcher(rest).find()) {
                return true;
            }
        }
        return false;
    }
}
