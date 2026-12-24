package com.ses.service.ai;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * allowlist 外を落とし、残値へ mask を適用する。
 */
public final class AiPiiMasker {

    public static final Set<String> ALLOWED_SEND = Set.of(
            "engineer.experienceYears", "engineer.expectedUnitPrice", "engineer.availableDate",
            "engineer.status", "engineer.employmentType", "engineer.prefecture",
            "engineer.nearestStation", "engineer.railwayCompany", "engineer.initialName",
            "engineer.japaneseLevel",
            "engineerSkill.skillId", "engineerSkill.skillName", "engineerSkill.proficiency",
            "engineerSkill.experienceYears",
            "career.techStack", "career.role", "career.clientIndustry", "career.periodMonths",
            "project.unitPriceMin", "project.unitPriceMax", "project.workLocation",
            "project.remoteType", "project.startDate", "project.endDate", "project.requiredCount",
            "project.projectName",
            "projectSkill.skillId", "projectSkill.skillName", "projectSkill.isMust",
            "projectSkill.mustSkillNames", "projectSkill.niceSkillNames",
            "proposal.proposedUnitPrice",
            "bp.experienceYears", "bp.unitPrice", "bp.availableFrom", "bp.skillNames",
            "bp.initialName", "bp.bpCompany",
            "ruleScore.total", "ruleScore.mustCoverage", "ruleScore.priceScore", "ruleScore.dateScore",
            "ruleScore.priceVerdict",
            "catalog.queryId", "catalog.catalogVersion", "summary.claimKeys");

    public static final Set<String> NEVER_SEND = Set.of(
            "engineer.fullName", "engineer.fullNameKana", "engineer.gender", "engineer.birthDate",
            "engineer.nationality", "engineer.phone", "engineer.photoUrl", "engineer.resumeSummary",
            "engineer.remarks", "career.description", "career.projectName", "career.periodFrom",
            "career.periodTo", "project.description", "project.remarks", "bp.remarks");

    /**
     * 管理Copilotの外部送信で送ってよい最小field（G10 managementCopilot契約）。
     * {@link #maskCopilot} の呼出元（CopilotSummaryService）が渡す3項目に限り、氏名・会社名・案件名等を含めない。
     * 承認設定の data-categories はこの部分集合でなければ承認しない。
     */
    public static final Set<String> COPILOT_SEND_FIELDS = Set.of(
            "catalog.queryId", "catalog.catalogVersion", "summary.claimKeys");

    /** 未maskのPII種別（固定コード）。検出結果は種別だけを返し、値そのものは返さない。 */
    public static final String PII_EMAIL = "EMAIL";
    public static final String PII_PHONE = "PHONE";
    public static final String PII_POSTAL_CODE = "POSTAL_CODE";
    public static final String PII_ADDRESS = "ADDRESS";
    public static final String PII_PERSON_HONORIFIC = "PERSON_HONORIFIC";
    public static final String PII_CORPORATE_NAME = "CORPORATE_NAME";
    public static final String PII_WITHHELD_FIELD_VALUE = "WITHHELD_FIELD_VALUE";

    private static final Set<String> ROLE_WORDS = Set.of(
            "エンジニア", "リーダー", "マネージャー", "ディレクター", "コンサルタント",
            "アーキテクト", "営業", "PM", "PL", "SE", "PG", "テスター", "デザイナー");

    private static final Pattern HTML = Pattern.compile("(?i)<[^>]+>");

    /**
     * 区切り判定で吸収する空白（通常の空白・Unicode空白・ゼロ幅文字）。NFKC後の文字列へ適用する。
     * 占有量詞にして、空白の連続を複数の空白groupで分け合うbacktrack（ReDoS）を防ぐ。
     * 後続tokenは空白classに含まれないため、占有しても正規の区切りの一致は変わらない。
     */
    private static final String DELIMITER_WS = "[\\s\\p{Z}\\u200B-\\u200D\\uFEFF]*+";

    /**
     * promptの区切り（開閉・TASK）。判定はNFKC正規化後の文字列に対して行い、
     * 大文字小文字と空白の差（{@code [ /USER_QUESTION ]}、{@code [USER QUESTION]}、
     * 文字間の空白等）を吸収する。全角区切りはNFKCで半角へそろってからここで除去されるため、
     * 正規化の後で本物の区切りとして復活することはない（#724 AI-03）。
     */
    private static final Pattern PROMPT_DELIMITER = Pattern.compile(
            "(?i)\\[" + DELIMITER_WS + "/?" + DELIMITER_WS + "(?:"
                    + spacedDelimiterName("UNTRUSTED_DATA") + "|"
                    + spacedDelimiterName("USER_QUESTION") + "|"
                    + spacedDelimiterName("ALLOWLIST_CONTEXT")
                    + ")" + DELIMITER_WS + "]"
                    + "|(?i)\\[" + DELIMITER_WS + spacedDelimiterName("TASK")
                    + DELIMITER_WS + ":[^\\]]*]");

    /** 区切り名の各文字の間に空白を許し、{@code _} は空白でもよいpattern片を作る。 */
    private static String spacedDelimiterName(String name) {
        StringBuilder pattern = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            if (i > 0) {
                pattern.append(DELIMITER_WS);
            }
            char c = name.charAt(i);
            pattern.append(c == '_' ? "[_\\s\\p{Z}\\u200B-\\u200D\\uFEFF]*+" : Pattern.quote(String.valueOf(c)));
        }
        return pattern.toString();
    }

    /** NFKC正規化済みの文字列からprompt区切りを取り除く。置換先自体は区切りにならない。 */
    private static String stripPromptDelimiters(String normalized) {
        return PROMPT_DELIMITER.matcher(normalized).replaceAll("[REDACTED]");
    }

    private static String normalizeNfkc(String raw) {
        return Normalizer.normalize(raw, Normalizer.Form.NFKC);
    }

    /** NFKC正規化後の連絡先・氏名・会社名の検出pattern（外部送信の最終gate用。誤検出は拒否側に倒す）。 */
    private static final Pattern EMAIL = Pattern.compile("(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]++@[A-Za-z0-9-]++(?:\\.[A-Za-z0-9-]++)++");
    private static final String PHONE_SEPARATOR = "[-\\u2010\\u2011\\u2012\\u2013\\u2014\\u2015\\u2212\\u30FC ()]?";
    private static final Pattern PHONE = Pattern.compile("(?<![0-9])(?:\\+81" + PHONE_SEPARATOR + "|0)[0-9]{1,4}"
            + PHONE_SEPARATOR + "[0-9]{1,4}" + PHONE_SEPARATOR + "[0-9]{3,4}(?![0-9])");
    /** 「生年月日」などの見出しに続く日付、または「生まれ」「生」が付く日付（和暦・区切り無しを含む。#1273）。 */
    private static final String ANY_DATE = "(?:(?:明治|大正|昭和|平成|令和|[MTSHR])\\s?(?:[0-9]{1,2}|元)|[0-9]{4})"
            + "\\s?(?:年|[-/.])\\s?[0-9]{1,2}\\s?(?:月|[-/.])\\s?[0-9]{1,2}\\s?日?(?![0-9])|(?<![0-9])[0-9]{8}(?![0-9])";
    private static final Pattern LABELED_BIRTH_DATE = Pattern.compile(
            "(?i)((?:生年月日|誕生日|生まれ|birth\\s?date|birthday|date of birth|born|DOB|出生日期|생년월일)[^0-9\\n]{0,12}?)(?:"
                    + ANY_DATE + ")");
    /** 日付に付く「生」。生命保険・生成・生体・生データなど、別の語の頭なら経歴の日付なので含めない。 */
    private static final String BORN_SUFFIX = "生(?:(?=[男女])|(?![\\p{IsHan}\\p{IsKatakana}]))";
    private static final Pattern SUFFIXED_BIRTH_DATE = Pattern.compile(
            "(?:" + ANY_DATE + ")(?=\\s?(?:生まれ|うまれ|" + BORN_SUFFIX + ")|\\s?\\)?\\s?生まれ)");
    /** 口座番号の直後に来たら、番号ではなく日付・数量・金額とみなす文字。 */
    private static final String NOT_ACCOUNT_TAIL = "(?![0-9/年月円万千名人件本行台社個])";
    /**
     * 口座番号（#1273）。「口座番号」の見出しがあれば桁数を問わず伏せる。「口座」「普通」だけのときは、
     * 「口座管理システム 2019/04」のような経歴の日付・数量を消さないよう、番号が直後に続くか、
     * 間に銀行・支店・預金種別があるときに4桁以上（西暦を除く）を、それ以外は7桁だけを伏せる。
     */
    private static final Pattern BANK_ACCOUNT = Pattern.compile(
            "(?i)((?:口座番号|account\\s?(?:number|no\\.?)|账号|계좌(?:번호)?)[^0-9\\n]{0,16})"
                    + "[0-9]{3,8}(?:[- ][0-9]{2,8}){0,2}" + NOT_ACCOUNT_TAIL);
    private static final String DEPOSIT_TYPE = "(?:普通|当座|貯蓄)(?:預金|口座)?(?:口座)?(?:番号)?";
    private static final String ACCOUNT_SEPARATOR = "[\\s:/=はがNo.#()]{0,6}";
    private static final Pattern BANK_ACCOUNT_WITHOUT_LABEL = Pattern.compile(
            "((?:口座" + ACCOUNT_SEPARATOR
                    + "|口座[^0-9\\n]{0,24}(?:銀行|信用金庫|信金|信用組合|農協|支店|本店)" + ACCOUNT_SEPARATOR
                    + "|" + DEPOSIT_TYPE + ACCOUNT_SEPARATOR + ")(?:[0-9]{3,4}[- ])?)"
                    + "(?!(?:19|20)[0-9]{2}(?![0-9]))[0-9]{4,8}" + NOT_ACCOUNT_TAIL
                    + "|(口座[^0-9\\n]{0,16})[0-9]{7}" + NOT_ACCOUNT_TAIL);
    private static final Pattern POST_BANK_ACCOUNT = Pattern.compile(
            "(記号[^0-9\\n]{0,6})[0-9]{5}([^0-9\\n]{0,10}番号[^0-9\\n]{0,6})[0-9]{2,8}(?![0-9])");
    /** ハイフン類（U+2010等を含む。NFKCで半角化されないものも拾う。郵便番号・番地で共用）。 */
    private static final String HYPHEN_CLASS = "[-\\u2010-\\u2015\\u2212]";
    /** 〒付き（ハイフン任意）と、〒無しの3桁-4桁（#880。日付2026-09-08等とは形が違う）。 */
    private static final Pattern POSTAL_CODE = Pattern.compile(
            "\\u3012 ?[0-9]{3}" + HYPHEN_CLASS + "?[0-9]{4}(?![0-9])"
                    + "|(?<![0-9" + HYPHEN_CLASS.substring(1) + ")[0-9]{3}" + HYPHEN_CLASS
                    + "[0-9]{4}(?![0-9" + HYPHEN_CLASS.substring(1) + ")");
    /** 都道府県名（47）。住所判定の起点。都道府県名だけでは住所とみなさない（#880）。 */
    private static final String PREFECTURE = "(?:北海道|青森県|岩手県|宮城県|秋田県|山形県|福島県"
            + "|茨城県|栃木県|群馬県|埼玉県|千葉県|東京都|神奈川県|新潟県|富山県|石川県|福井県"
            + "|山梨県|長野県|岐阜県|静岡県|愛知県|三重県|滋賀県|京都府|大阪府|兵庫県|奈良県"
            + "|和歌山県|鳥取県|島根県|岡山県|広島県|山口県|徳島県|香川県|愛媛県|高知県|福岡県"
            + "|佐賀県|長崎県|熊本県|大分県|宮崎県|鹿児島県|沖縄県)";
    /**
     * 市区町村（郡含む）。「株式市場」「対象区域」等の一般語を住所と誤認しないよう後続語を除く。
     * 原子groupで最短の市区町村に確定させ、市区町村×町名の長さの組合せbacktrack（ReDoS）を断つ
     * （「大阪市北区梅田」は大阪市＋町名「北区梅田」として同じ範囲が伏せられる）。
     * 名前部分に数字を許さないことで、郵便番号と住所の連写（〒100-0001東京都…）で
     * 郵便番号の後半を市区町村が飲み込む残留を防ぎ、区も名前部分には含めない。
     */
    private static final String MUNICIPALITY =
            "(?>(?:(?![はをにへが区])[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー]){1,10}?"
                    + "(?:市(?![場況民内])|区(?![域間分別])|町|村|郡))";
    /**
     * 町名部分。文の助詞（は・を・に・へ）や読点は跨がない。先頭の助詞も町名にしない
     * （「〜区が…」の一般文を住所と誤認しないため、先頭の「が」も町名にしない）。
     * 町名内部の「が」は漢字・カタカナが続く場合だけ許す（霞が関・自由が丘・雑司が谷。
     * 助詞の「が」の後に番地や一般文が続く形は跨がない）。
     * 先頭の数字は「1番町」のような町名のため許すが、2文字目以降の数字は番地側に残す
     * （日付・件数の数字を町名が飲み込んで番地判定をすり抜けないため）。
     */
    private static final String TOWN = "(?:(?![のはをにへとがもで])"
            + "[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}0-9ー]"
            + "(?:(?:(?![はをにへが])[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー])"
            + "|が(?=[\\p{IsHan}\\p{IsKatakana}])){0,14}?)?";
    /**
     * 住所の構成要素間の空白（「東京都 千代田区 丸の内 1-1」のような空白入り表記。#880）。
     * 占有量詞にして、空白の連続を複数の空白groupで分け合う立方backtrack（ReDoS）を防ぐ。
     * 後続要素は空白で始まらないため、空白の個数によらず一致範囲は変わらない。
     */
    private static final String ADDRESS_SPACE = "[\\s\\p{Z}]*+";
    /** 漢数字（1〜99。「一丁目」「二十三番」等）。百以上・漢数字だけの単独番地は対象外。 */
    private static final String KANJI_NUMBER = "(?:[一二三四五六七八九]十[一二三四五六七八九]?"
            + "|十[一二三四五六七八九]?|[一二三四五六七八九])";
    /** 番地の数（半角数字または漢数字）。 */
    private static final String ADDRESS_DIGITS = "(?:[0-9]{1,4}|" + KANJI_NUMBER + ")";
    /** 件数・日付・金額等の助数詞・単位。直後に付く数字は番地とみなさない。 */
    private static final String ADDRESS_COUNTER =
            "(?:件|年|月|日|時|分|秒|円|万|億|%|パーセント|人|名|社|台|本|回|歳|才|時間|週|ヶ月|か月|カ月"
                    + "|割|倍|位|駅|路線|棟|戸|個|点|種|枠|つ|枚|冊|部|面|話|巻|杯|着|度|泊|拠点|店舗|校|園)";
    /**
     * 番地部分（ハイフン番地・丁目・番/号・条・単独数字）。これが無ければ住所とみなさない。
     * ハイフン番地・単独数字は、件数・期間・金額等の助数詞が直後に付く場合は番地とみなさない
     * （「大阪市3-5件」「新宿区1-2月」「大阪市北区60-70万円」「千代田区2026年」は伏せない）。
     * YYYY-MM-DD形の日付もハイフン番地とみなさない。単独数字の直後にハイフン・スラッシュ＋数字が
     * 続く形も、範囲・日付の一部として番地にしない（助数詞で弾かれたハイフン形への後退を防ぐ）。
     * 階（「丸の内13階」）は建物内の位置のため伏せる側に倒す。
     */
    private static final String ADDRESS_NUMBER = "(?:(?<![0-9])"
            + "(?![0-9]{4}" + HYPHEN_CLASS + "[0-9]{1,2}" + HYPHEN_CLASS + "[0-9]{1,2}(?![0-9]))"
            + "[0-9]{1,4}(?:" + ADDRESS_SPACE + HYPHEN_CLASS
            + ADDRESS_SPACE + "[0-9]{1,4}){1,3}(?![0-9])(?!" + ADDRESS_COUNTER + ")"
            + "|" + ADDRESS_DIGITS + "丁目(?:[\\s\\p{Z}]?+" + ADDRESS_DIGITS + "番地?)?"
            + "(?:[\\s\\p{Z}]?+" + ADDRESS_DIGITS + "号)?"
            + "|" + ADDRESS_DIGITS + "番地?(?:[\\s\\p{Z}]?+" + ADDRESS_DIGITS + "号)?"
            + "|" + ADDRESS_DIGITS + "号"
            + "|" + ADDRESS_DIGITS + "条(?:[東西南北]" + ADDRESS_DIGITS + "(?:丁目)?"
            + "(?:" + ADDRESS_SPACE + HYPHEN_CLASS + ADDRESS_SPACE + "[0-9]{1,4})?"
            + "|" + ADDRESS_DIGITS + "丁目)?"
            + "|[0-9]{1,4}(?![0-9])(?!" + HYPHEN_CLASS + "[0-9])(?!" + "/[0-9])"
            + "(?!" + ADDRESS_COUNTER + "))";
    /**
     * 住所らしい文字列（#880）。「都道府県＋市区町村＋（町名）＋番地」または
     * 「市区町村＋（町名）＋番地」の形だけを対象とし、都道府県名だけ・市区町村名だけ・
     * 番地の無い地名は伏せない（勤務地の粒度の地名は業務上必要なため）。
     * 札幌式の「北1条西2（丁目）」は市区町村が無くても住所として扱う。
     * 建物名・部屋番号までは判定できないため、入力欄の注意書きと併用する。
     */
    private static final Pattern ADDRESS = Pattern.compile(
            PREFECTURE + ADDRESS_SPACE + MUNICIPALITY + ADDRESS_SPACE + TOWN + ADDRESS_SPACE
                    + ADDRESS_NUMBER
                    + "|" + MUNICIPALITY + ADDRESS_SPACE + TOWN + ADDRESS_SPACE + ADDRESS_NUMBER
                    + "|[東西南北]" + ADDRESS_DIGITS + "条[東西南北]" + ADDRESS_DIGITS + "(?:丁目)?");

    private static final Pattern HONORIFIC_JA = Pattern.compile(
            "[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\u3005\\u3006\\u30F6\\u30FC]{1,12}"
                    + "(?:\\u69D8|\\u3055\\u3093|\\u6C0F(?!\\u540D)|\\u6BBF|\\u304F\\u3093|\\u3061\\u3083\\u3093)");
    private static final Pattern HONORIFIC_EN = Pattern.compile("\\b(?:Mr|Mrs|Ms|Miss|Dr)\\.?\\s+[A-Z][a-z]+");
    private static final Pattern CORPORATE = Pattern.compile(
            "\\u682A\\u5F0F\\u4F1A\\u793E|\\u6709\\u9650\\u4F1A\\u793E|\\u5408\\u540C\\u4F1A\\u793E"
                    + "|\\u5408\\u8CC7\\u4F1A\\u793E|\\u5408\\u540D\\u4F1A\\u793E|\\u793E\\u56E3\\u6CD5\\u4EBA"
                    + "|\\u8CA1\\u56E3\\u6CD5\\u4EBA|\\(\\u682A\\)|\\(\\u6709\\)|\\(\\u5408\\)"
                    + "|\\b(?:Inc\\.?|Ltd\\.?|LLC|Corp\\.|Co\\.,? ?Ltd\\.?)(?![A-Za-z])");
    /** 個人を指さない一般的な呼称（お客様・皆様・皆さん）。これで終わる敬称一致は人名とみなさない。 */
    private static final List<String> GENERIC_HONORIFIC_SUFFIXES = List.of(
            "\u304A\u5BA2\u69D8", "\u7686\u69D8", "\u7686\u3055\u3093");
    /** 送信対象から外したfield値の照合に使う最小長（1文字の値は誤検出が多いため照合しない）。 */
    private static final int MIN_WITHHELD_VALUE_LENGTH = 2;

    private AiPiiMasker() {
    }

    public static Map<String, Object> mask(Map<String, Object> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (input == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String id = entry.getKey();
            if (id == null || NEVER_SEND.contains(id) || !ALLOWED_SEND.contains(id)) {
                continue;
            }
            Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            if ("project.workLocation".equals(id)) {
                String grain = WorkLocationNormalizer.normalize(sanitizeAllowlistValue(String.valueOf(value)));
                if (grain != null) {
                    out.put(id, grain);
                }
                continue;
            }
            if ("career.role".equals(id)) {
                out.put(id, maskRole(sanitizeAllowlistValue(String.valueOf(value))));
                continue;
            }
            if (value instanceof String str) {
                // allow-list field値も自由文と同じ順（NFKC → 区切り除去）を通す（#724 AI-03）。
                // 全角区切りが後段のNFKC（連絡先伏せ字）で本物の区切りになる経路をここで閉じる。
                // HTML判定もNFKC後に行い、全角の＜＞で書かれたtagを素通りさせない。
                String sanitized = sanitizeAllowlistValue(str);
                if (HTML.matcher(sanitized).find()) {
                    continue;
                }
                out.put(id, sanitized);
                continue;
            }
            if (value instanceof Number || value instanceof Boolean
                    || value instanceof java.time.temporal.TemporalAccessor) {
                out.put(id, value);
                continue;
            }
            // Map/List/任意objectはtoStringがpromptへそのまま入るため、文字列化して同じ除去を通す。
            String sanitized = sanitizeAllowlistValue(String.valueOf(value));
            if (!HTML.matcher(sanitized).find()) {
                out.put(id, sanitized);
            }
        }
        return out;
    }

    /**
     * allow-list field値の正規化（NFKC → 区切り除去）。連絡先の伏せ字は用途で分けるため
     * ここでは行わず、外部送信する通常用途で {@link #maskContacts} が後段で適用する。
     */
    public static String sanitizeAllowlistValue(String raw) {
        if (raw == null) {
            return "";
        }
        return stripPromptDelimiters(normalizeNfkc(raw));
    }

    /** management copilot summary 用の allowlist（G10 managementCopilot 契約）。 */
    public static Map<String, Object> maskCopilot(Map<String, Object> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (input == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String id = entry.getKey();
            if (id == null || !ALLOWED_SEND.contains(id)) {
                continue;
            }
            Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            if (value instanceof String str) {
                String sanitized = sanitizeAllowlistValue(str);
                if (HTML.matcher(sanitized).find()) {
                    continue;
                }
                out.put(id, sanitized);
                continue;
            }
            out.put(id, value);
        }
        return out;
    }

    /**
     * 自由文の正規化（NFKC → HTML除去 → 区切り除去。#724 AI-03）。
     * 区切り除去をNFKCの後に必ずかけることで、全角・混在・空白入りの区切り
     * （{@code ［／ＵＳＥＲ＿ＱＵＥＳＴＩＯＮ］}、{@code [ /USER_QUESTION ]}、
     * {@code ［ＴＡＳＫ：Ｘ］}）が後段の正規化で本物の区切りに変わらない。
     * 連絡先の伏せ字は用途で分けるためここでは行わない（取込原文は連絡先を残す）。
     */
    public static String sanitizeUntrusted(String raw) {
        if (raw == null) {
            return "";
        }
        String text = HTML.matcher(normalizeNfkc(raw)).replaceAll("");
        // promptの区切りそのものを本文から閉じ・偽装できないようにする（#662、#724 AI-03）。
        return stripPromptDelimiters(text);
    }

    /**
     * 自由文中の連絡先（mail・電話・郵便番号）と住所らしい文字列を伏せ字にする（#657、#880）。
     * 検出は最終gateと同じpatternを使い、誤検出は伏せる側に倒す。
     * patternはNFKC正規化後を前提とするため、ここでも先にNFKCへそろえる
     * （全角数字・{@code ＠}・全角ハイフンの電話/mailがそのまま外部へ出ないようにする）。
     * 対価として本文全体の表記もNFKCになる（半角カナ・丸数字・{@code ㈱} 等）が、
     * 適用先は外部送信するprompt（チャット・マッチング・提案文）だけで、保存値は変えない。
     * <p>限界: allow-list（{@link #mask}）が落とすのは構造化fieldの氏名・会社名だけであり、
     * 自由文に書かれた氏名・会社名はここでも確実には除去できない（人名・社名の自由文検出は
     * 誤検出と取りこぼしの両方が避けられないため、伏せたことにはしない）。
     * 自由文へ氏名・会社名を書かないことが運用上の前提になる。</p>
     * 原文の解析が目的の取込用途には適用しない（用途ごとの明示許可で分ける）。
     * 順序は「NFKC → 区切り除去 → 連絡先伏せ字」にそろえる（#724 AI-03）。
     * このメソッド単体で呼んでも、全角区切りがNFKCで本物の区切りになって残ることはない。
     */
    public static String maskContacts(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String normalized = stripPromptDelimiters(normalizeNfkc(raw));
        String text = EMAIL.matcher(normalized).replaceAll("[MASKED]");
        // 生年月日・口座番号は、電話番号などの短い数字列の検出で一部だけ残らないよう先に伏せる（#1273）。
        text = LABELED_BIRTH_DATE.matcher(text).replaceAll("$1[MASKED]");
        text = SUFFIXED_BIRTH_DATE.matcher(text).replaceAll("[MASKED]");
        text = POST_BANK_ACCOUNT.matcher(text).replaceAll("$1[MASKED]$2[MASKED]");
        text = BANK_ACCOUNT.matcher(text).replaceAll("$1[MASKED]");
        text = BANK_ACCOUNT_WITHOUT_LABEL.matcher(text).replaceAll(match -> Matcher.quoteReplacement(
                (match.group(1) != null ? match.group(1) : match.group(2)) + "[MASKED]"));
        if (mayContainAddress(text)) {
            text = ADDRESS.matcher(text).replaceAll("[MASKED]");
        }
        // 電話番号（090-1111-2222）の前半を郵便番号と誤認しないよう電話を先に伏せる。
        text = PHONE.matcher(text).replaceAll("[MASKED]");
        return POSTAL_CODE.matcher(text).replaceAll("[MASKED]");
    }

    /**
     * 自由文のメールアドレスと電話番号だけを伏せる（匿名のスキルシート用。#1273）。
     * 該当が無ければ原文をそのまま返し、表記（半角カナ・丸数字など）を変えない。
     */
    public static String maskEmailAndPhone(String raw, String replacement) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String normalized = normalizeNfkc(raw);
        if (!EMAIL.matcher(normalized).find() && !PHONE.matcher(normalized).find()) {
            return raw;
        }
        String safe = Matcher.quoteReplacement(replacement);
        return PHONE.matcher(EMAIL.matcher(normalized).replaceAll(safe)).replaceAll(safe);
    }

    /** 顧客名マスクの置換先（#879）。 */
    public static final String CUSTOMER_MASK = "[顧客]";

    /** 法人格（前株・後株の両方に現れる）。長い順に剥がす。 */
    private static final List<String> CORPORATE_FORMS = List.of(
            "特定非営利活動法人", "地方独立行政法人", "独立行政法人", "国立大学法人", "公立大学法人",
            "公益社団法人", "公益財団法人", "一般社団法人", "一般財団法人",
            "社会福祉法人", "医療法人社団", "医療法人財団", "株式会社", "有限会社", "合同会社",
            "合資会社", "合名会社", "特定目的会社", "投資法人", "農業協同組合", "生活協同組合",
            "社団法人", "財団法人", "医療法人", "学校法人", "宗教法人", "信用金庫", "信用組合",
            "協同組合", "相互会社",
            "NPO法人", "(株)", "(有)", "(合)", "(資)", "(名)", "(社)", "(財)", "(医)", "(学)", "(宗)", "(特)",
            "カブシキガイシャ", "ユウゲンガイシャ", "ゴウドウガイシャ");

    /**
     * 英字法人格（前後どちらにも現れる）。長い形を先に置く（Pte. Ltd. を Ltd. より先に剥がす）。
     * Limited・Company・Co.・GmbH 等が剥がれないと核に残り、裸の社名表記が漏れる。
     */
    private static final String CORPORATE_FORM_EN_BODY =
            "Pte\\.? ?Ltd\\.?|Pty\\.? ?Ltd\\.?|Sdn\\.? ?Bhd\\.?|Co\\.,? ?Ltd\\.?"
                    + "|Inc\\.?|Limited|Ltd\\.?|LLC|L\\.L\\.C\\.|LLP|L\\.L\\.P\\.|PLC|P\\.L\\.C\\."
                    + "|Corp\\.?|Corporation|Company|Co\\.?|GmbH|B\\.V\\.|N\\.V\\.|S\\.A\\.|A\\.G\\.|AG"
                    + "|K\\.K\\.|G\\.K\\.|KK|GK";
    private static final Pattern CORPORATE_FORM_EN = Pattern.compile(
            "(?i)(?:^|[\\s,]+)(?:" + CORPORATE_FORM_EN_BODY + ")(?:$|[\\s,]+)");

    /**
     * 核の文字間・法人格との間に許す区切り（空白・中点・読点・カンマ・ハイフン類・スラッシュ・長音）。
     * 「Tsukimi, Inc.」のカンマ区切りも吸収する。個数を有界にして、区切りの連続を
     * 核の文字間のgroupで分け合うbacktrack（ReDoS）を防ぐ。
     */
    private static final String CUSTOMER_SEPARATOR = "[\\s\\p{Z}・,、\\-\\u2010-\\u2015\\u2212/_ー]{0,3}";

    /**
     * 案件名に含まれる顧客（取引先）名を {@code [顧客]} へ伏せる（#879）。
     *
     * <p>案件名はallow-list送信項目だが、SESでは案件名に取引先名を書くことが多く、
     * そのままでは「どの取引先の案件か」が外部AIへ出る。要員側をイニシャルへ伏せるのと
     * 同じ方針で、案件に紐づく顧客名（会社名・フリガナ）が案件名に含まれていたら伏せる。
     * 表記ゆれとして、法人格の前後（株式会社X／X株式会社／(株)X／X Inc.）、
     * 区切り文字（空白・「・」・「-」・「/」）の有無、敬称（様・御中）の付随、
     * かな表記（カタカナ／ひらがなの混在・小書き／大書き・長音とハイフンの置換）、
     * 英字の大文字小文字を吸収する。
     * 法人格を剥がした核が2文字未満の顧客名は一般語と区別できないため伏せない。
     * 顧客名が解決できない（null・空。要素のnull・空文字を含む）場合は案件名をそのまま返す。</p>
     *
     * <p>過剰マスクとの取舍: 英字・数字で始まる／終わる核は、その側に英数字が
     * 隣接しない場合だけ伏せる（「IT」が「GitHub」の内部で一致して壊さないため。
     * 対価として「AIX案件」のような英字が続く表記は伏せられない）。
     * 一方、核が2文字の一般語（「東京」「情報」等）は、日本語には単語境界が無く、
     * 境界条件を付けると「東京向け開発」のような通常の表記が漏れるため、
     * 過剰に伏せる側を維持する（案件名の意味が一部失われても顧客名は出ない）。
     * 略称（「架空月見ソリューションズ」を「月見」とだけ書く等）は、登録名から
     * 機械的に導けず一般語との区別も付かないため対象外として残る。</p>
     */
    public static String maskCustomerName(String projectName, Collection<String> customerNames) {
        if (projectName == null || projectName.isBlank()
                || customerNames == null || customerNames.isEmpty()) {
            return projectName;
        }
        String text = normalizeNfkc(projectName);
        // 長い核から先に伏せ、短い核が長い顧客名の一部だけを先に置換しないようにする。
        // フリガナ未登録等のnull・空文字要素は核を作らず読み飛ばす。
        List<String> cores = new ArrayList<>();
        for (String customerName : customerNames) {
            String core = customerNameCore(customerName);
            if (core != null && !cores.contains(core)) {
                cores.add(core);
            }
        }
        cores.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String core : cores) {
            text = customerNamePattern(core).matcher(text).replaceAll(CUSTOMER_MASK);
        }
        return text;
    }

    /** 顧客名から法人格・区切りを剥がした核を作る。核が2文字未満ならnull（伏せない）。 */
    private static String customerNameCore(String customerName) {
        if (customerName == null || customerName.isBlank()) {
            return null;
        }
        String core = normalizeNfkc(customerName).strip();
        core = CORPORATE_FORM_EN.matcher(core).replaceAll(" ").strip();
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String form : CORPORATE_FORMS) {
                // 法人格そのものだけの登録名（「株式会社」等）も剥がし切り、核を空にして
                // 法人格自体を核として過剰に伏せない（下の長さ判定でnullになる）。
                if (core.startsWith(form)) {
                    core = core.substring(form.length()).strip();
                    stripped = true;
                }
                if (!core.isEmpty() && core.endsWith(form)) {
                    core = core.substring(0, core.length() - form.length()).strip();
                    stripped = true;
                }
            }
        }
        // 登録名側の区切り（「月見・ソリューションズ」「Tsukimi-Solutions」）も剥がし、
        // 区切り無し・別の区切りの案件名表記と一致させる。長音「ー」は名前の一部として残す。
        core = core.replaceAll("[\\s\\p{Z}・,、\\-\\u2010-\\u2015\\u2212/_]+", "");
        // 区切り入りで書かれた法人格だけの登録名（「株 式 会 社」等）も核にしない。
        if (CORPORATE_FORMS.contains(core)) {
            return null;
        }
        return core.codePointCount(0, core.length()) >= 2 ? core : null;
    }

    /** 小書きかなと大書きかなの対応（同順）。 */
    private static final String SMALL_KANA = "ァィゥェォッャュョヮヵヶぁぃぅぇぉっゃゅょゎゕゖ";
    private static final String LARGE_KANA = "アイウエオツヤユヨワカケあいうえおつやゆよわかけ";
    /** 同音で表記が揺れるかなの組。 */
    private static final List<String> KANA_SOUND_GROUPS = List.of("づずヅズ", "ぢじヂジ", "をおヲオ");

    /**
     * 核の1文字分のpattern片。かなは文字単位でカタカナ／ひらがな・小書き／大書き・
     * 同音表記のいずれでも一致させ、混在表記（「つきみソリューションズ」）の漏れを防ぐ。
     * 長音「ー」はハイフン類・波線で書かれた表記にも一致させる。
     */
    private static String kanaCharPattern(char c) {
        if (c == 'ー') {
            return "[ー\\-\\u2010-\\u2015\\u2212~\\u301C]";
        }
        java.util.Set<Character> variants = new java.util.LinkedHashSet<>();
        variants.add(c);
        if (c >= '\u30A1' && c <= '\u30F6') {
            variants.add((char) (c - 0x60));
        } else if (c >= '\u3041' && c <= '\u3096') {
            variants.add((char) (c + 0x60));
        }
        for (char variant : List.copyOf(variants)) {
            int small = SMALL_KANA.indexOf(variant);
            if (small >= 0) {
                variants.add(LARGE_KANA.charAt(small));
            }
            int large = LARGE_KANA.indexOf(variant);
            if (large >= 0) {
                variants.add(SMALL_KANA.charAt(large));
            }
        }
        for (String group : KANA_SOUND_GROUPS) {
            if (group.indexOf(c) >= 0) {
                group.chars().forEach(cp -> variants.add((char) cp));
            }
        }
        if (variants.size() == 1) {
            return Pattern.quote(String.valueOf(c));
        }
        StringBuilder pattern = new StringBuilder("[");
        variants.forEach(v -> pattern.append(Pattern.quote(String.valueOf(v))));
        return pattern.append(']').toString();
    }

    /**
     * 核に法人格（前後）・敬称が付随した形もまとめて伏せるpattern。
     * 核の文字間には区切り文字を許す（「月見・ソリューションズ」のような表記ゆれ）。
     * 英字・数字で始まる／終わる核は、その側で英数字と隣接しないことを条件にする
     * （短い英字核が英単語の内部で一致する過剰マスクの防止。法人格・敬称が付随する場合は
     * その外側で判定し、条件を満たさなければ核だけの一致へ後退する）。
     */
    private static Pattern customerNamePattern(String core) {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < core.length(); i++) {
            if (i > 0) {
                body.append(CUSTOMER_SEPARATOR);
            }
            char c = core.charAt(i);
            // サロゲートペアは1文字として引用する（かな判定はBMP内だけ）。
            if (Character.isHighSurrogate(c) && i + 1 < core.length()
                    && Character.isLowSurrogate(core.charAt(i + 1))) {
                body.append(Pattern.quote(core.substring(i, i + 2)));
                i++;
            } else {
                body.append(kanaCharPattern(c));
            }
        }
        // 英字法人格は裸のKK・GKも含める（英字核では前後の英数字境界で、法人格の一部でない
        // KK・GKの誤一致を防ぐ）。法人格の後に敬称が付く形（「株式会社様」「Inc.様」）も
        // まとめて伏せ、敬称だけを残さない。
        String forms = String.join("|", CORPORATE_FORMS.stream().map(Pattern::quote).toList())
                + "|" + CORPORATE_FORM_EN_BODY;
        boolean headAscii = isAsciiAlphanumeric(core.codePointAt(0));
        boolean tailAscii = isAsciiAlphanumeric(core.codePointBefore(core.length()));
        return Pattern.compile("(?i)"
                + (headAscii ? "(?<![A-Za-z0-9])" : "")
                + "(?:(?:" + forms + ")" + CUSTOMER_SEPARATOR + ")?"
                + body
                + "(?:" + CUSTOMER_SEPARATOR
                + "(?:(?:" + forms + ")" + CUSTOMER_SEPARATOR + "(?:様|御中)?|様|御中))?"
                + (tailAscii ? "(?![A-Za-z0-9])" : ""));
    }

    private static boolean isAsciiAlphanumeric(int codePoint) {
        return codePoint >= '0' && codePoint <= '9'
                || codePoint >= 'A' && codePoint <= 'Z'
                || codePoint >= 'a' && codePoint <= 'z';
    }

    /**
     * 住所patternの前段判定。市区町村郡・条のいずれかと、番地の数字（半角数字・漢数字）の
     * 両方が無ければ住所はあり得ない（長文・空白連続の走査をpatternに渡さない。ReDoS対策）。
     */
    private static boolean mayContainAddress(String text) {
        boolean suffix = false;
        boolean number = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '市' || c == '区' || c == '町' || c == '村' || c == '郡' || c == '条') {
                suffix = true;
            } else if (c >= '0' && c <= '9' || "一二三四五六七八九十".indexOf(c) >= 0) {
                number = true;
            }
            if (suffix && number) {
                return true;
            }
        }
        return false;
    }

    public static String stripHtml(String raw) {
        if (raw == null) {
            return "";
        }
        return HTML.matcher(raw).replaceAll("");
    }

    /**
     * 管理Copilotの送信契約外として送信しなかったfield（NEVER_SEND・allow-list外・legacy allow-listの氏名/会社名等）を返す。
     * 外部送信の最終gateで、これらの値がuntrusted textや送信field値へ紛れ込んでいないかの照合に使う。
     * 契約内のfield（{@link #COPILOT_SEND_FIELDS}。HTMLを含むため送らなかった値を含む）はPIIの分類ではないため含めない。
     */
    public static Map<String, Object> withheldFields(Map<String, Object> input, Collection<String> sentKeys) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (input == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String key = entry.getKey();
            if (key != null && entry.getValue() != null && !COPILOT_SEND_FIELDS.contains(key)
                    && (sentKeys == null || !sentKeys.contains(key))) {
                out.put(key, entry.getValue());
            }
        }
        return out;
    }

    /**
     * 未maskのPIIを検出し、種別の固定コード（{@code PII_*}）だけを昇順で返す。値そのものは返さない。
     * <p>対象はNFKC正規化後の文字列（Map/Listは要素を再帰的に検査）。検出するのは、連絡先（mail・電話・郵便番号）、住所、
     * 敬称付きの人名、法人格付きの会社名、および送信対象から外したfield値（氏名・会社名・電話等）の再出現である。
     * 伏せ字（例: {@code ***}、イニシャル）は検出しない。外部送信の最終gate用であり、誤検出は拒否側に倒す。</p>
     */
    public static List<String> findUnmaskedPii(Object value, Map<String, Object> withheld) {
        Set<String> found = new TreeSet<>();
        List<String> withheldValues = normalizedWithheldValues(withheld);
        collectPii(value, withheldValues, found, 0);
        return List.copyOf(found);
    }

    private static void collectPii(Object value, List<String> withheldValues, Set<String> found, int depth) {
        if (value == null || depth > 8) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            map.values().forEach(v -> collectPii(v, withheldValues, found, depth + 1));
            return;
        }
        if (value instanceof Collection<?> list) {
            list.forEach(v -> collectPii(v, withheldValues, found, depth + 1));
            return;
        }
        if (!(value instanceof CharSequence)) {
            return;
        }
        String text = Normalizer.normalize(value.toString(), Normalizer.Form.NFKC);
        if (text.isBlank()) {
            return;
        }
        if (EMAIL.matcher(text).find()) {
            found.add(PII_EMAIL);
        }
        if (PHONE.matcher(text).find()) {
            found.add(PII_PHONE);
        }
        if (POSTAL_CODE.matcher(text).find()) {
            found.add(PII_POSTAL_CODE);
        }
        if (mayContainAddress(text) && ADDRESS.matcher(text).find()) {
            found.add(PII_ADDRESS);
        }
        if (CORPORATE.matcher(text).find()) {
            found.add(PII_CORPORATE_NAME);
        }
        if (HONORIFIC_EN.matcher(text).find() || containsPersonalHonorific(text)) {
            found.add(PII_PERSON_HONORIFIC);
        }
        String compact = compact(text);
        for (String withheldValue : withheldValues) {
            if (compact.contains(withheldValue)) {
                found.add(PII_WITHHELD_FIELD_VALUE);
                break;
            }
        }
    }

    private static boolean containsPersonalHonorific(String text) {
        Matcher matcher = HONORIFIC_JA.matcher(text);
        while (matcher.find()) {
            String token = matcher.group();
            if (GENERIC_HONORIFIC_SUFFIXES.stream().noneMatch(token::endsWith)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> normalizedWithheldValues(Map<String, Object> withheld) {
        List<String> values = new ArrayList<>();
        if (withheld == null) {
            return values;
        }
        for (Object value : withheld.values()) {
            collectWithheld(value, values, 0);
        }
        return values;
    }

    private static void collectWithheld(Object value, List<String> values, int depth) {
        if (value == null || depth > 8) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            map.values().forEach(v -> collectWithheld(v, values, depth + 1));
            return;
        }
        if (value instanceof Collection<?> list) {
            list.forEach(v -> collectWithheld(v, values, depth + 1));
            return;
        }
        if (value instanceof CharSequence) {
            // HTMLを含むため送信しなかった値も、HTML除去後の本文で照合する。
            String compact = compact(Normalizer.normalize(stripHtml(value.toString()), Normalizer.Form.NFKC));
            if (compact.codePointCount(0, compact.length()) >= MIN_WITHHELD_VALUE_LENGTH) {
                values.add(compact);
            }
        }
    }

    /** 照合用の正規化（空白除去・小文字化）。NFKC後の文字列を渡す。 */
    private static String compact(String normalized) {
        return normalized.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    public static boolean containsCanary(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Map<?, ?> map) {
            return map.values().stream().anyMatch(AiPiiMasker::containsCanary);
        }
        if (value instanceof List<?> list) {
            return list.stream().anyMatch(AiPiiMasker::containsCanary);
        }
        return String.valueOf(value).contains(AiGatewayRequest.CANARY);
    }

    static String maskRole(String role) {
        StringBuilder out = new StringBuilder();
        for (String token : role.split("[\\s　・/]+")) {
            if (token.isBlank()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            if (token.matches("[\\p{Alnum}._\\-]+")
                    || ROLE_WORDS.contains(token)
                    || ROLE_WORDS.contains(token.toUpperCase(Locale.ROOT))) {
                out.append(token);
            } else {
                out.append("***");
            }
        }
        return out.toString();
    }
}
