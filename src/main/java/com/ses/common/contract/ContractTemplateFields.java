package com.ses.common.contract;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 契約書テンプレートの差し込み項目カタログ（#829）。
 *
 * <p>項目の正本はここに置き、テンプレート保存時の検証（種別で使える金額項目の分離・
 * 未知項目の拒否）、生成時の未入力検出、編集画面の一覧表示はすべてこの定義を使う。
 * ラベルは {@code contractTemplate.field.<key>}、区分は
 * {@code contractTemplate.category.<category>} の文言keyで引く。
 *
 * <p>金額項目はテンプレート種別（audience）で分ける。顧客向け（CUSTOMER）では
 * 支払単価（{@code costPrice}）を使えず、BP向け（BP）では売単価
 * （{@code sellingPrice}）を使えない。超過・控除単価は種別に応じた単価から
 * 上下割（超過=単価÷精算上限、控除=単価÷精算下限、円未満切捨て）で算出するため
 * 両種別で使える。
 */
public final class ContractTemplateFields {

    public static final String AUDIENCE_CUSTOMER = "CUSTOMER";
    public static final String AUDIENCE_BP = "BP";

    /** 用紙サイズの許容値。未指定は A4。 */
    public static final Set<String> PAPER_SIZES = Set.of("A4", "A5", "B5");
    public static final String DEFAULT_PAPER_SIZE = "A4";

    /**
     * 差し込み項目1件。
     *
     * @param key      {@code {{key}}} のキー（camelCase）
     * @param category 区分（contract / amount / party / engineer / other）
     * @param audience 使える種別。null は両種別
     */
    public record Field(String key, String category, String audience) {
        public String labelKey() {
            return "contractTemplate.field." + key;
        }

        public boolean allowedFor(String templateAudience) {
            return audience == null || audience.equals(templateAudience);
        }
    }

    private static Field f(String key, String category) {
        return new Field(key, category, null);
    }

    private static final List<Field> FIELDS = List.of(
            // 契約
            f("contractNo", "contract"),
            f("contractType", "contract"),
            f("contractDate", "contract"),
            f("startDate", "contract"),
            f("endDate", "contract"),
            f("workPeriod", "contract"),
            f("autoRenew", "contract"),
            f("renewalUnit", "contract"),
            f("jobDescription", "contract"),
            f("workLocation", "contract"),
            f("settlementRange", "contract"),
            f("settlementHoursMin", "contract"),
            f("settlementHoursMax", "contract"),
            f("settlementUnit", "contract"),
            f("overUnitPrice", "contract"),
            f("deductionUnitPrice", "contract"),
            f("paymentDueDate", "contract"),
            f("paymentMethod", "contract"),
            f("inspectionDueDate", "contract"),
            // 金額（種別で分離）
            new Field("sellingPrice", "amount", AUDIENCE_CUSTOMER),
            new Field("costPrice", "amount", AUDIENCE_BP),
            // 当事者（甲: 顧客向け=顧客 / BP向け=当社、乙: 顧客向け=当社 / BP向け=BP）
            f("partyAName", "party"),
            f("partyAAddress", "party"),
            f("partyARepresentativeTitle", "party"),
            f("partyARepresentativeName", "party"),
            f("partyARegistrationNumber", "party"),
            f("partyBName", "party"),
            f("partyBAddress", "party"),
            f("partyBRepresentativeTitle", "party"),
            f("partyBRepresentativeName", "party"),
            f("partyBRegistrationNumber", "party"),
            // 要員（イニシャル／フルネームはテンプレートで選択）
            f("engineerInitialName", "engineer"),
            f("engineerFullName", "engineer"),
            // その他
            f("issueDate", "other"),
            f("basicContractName", "other"),
            f("basicContractDate", "other"));

    private static final Map<String, Field> BY_KEY = FIELDS.stream()
            .collect(Collectors.toUnmodifiableMap(Field::key, field -> field));

    private static final Pattern DOUBLE_BRACE = Pattern.compile("\\{\\{(\\w+)\\}\\}");
    private static final Pattern SINGLE_BRACE = Pattern.compile("(?<!\\{)\\{(\\w+)\\}(?!\\})");

    private ContractTemplateFields() {
    }

    public static List<Field> all() {
        return FIELDS;
    }

    public static Field byKey(String key) {
        return BY_KEY.get(key);
    }

    public static boolean isKnownKey(String key) {
        return BY_KEY.containsKey(key);
    }

    /** 種別で使える項目だけをカタログ順に返す。 */
    public static List<Field> allowedFor(String audience) {
        String normalized = normalizeAudience(audience);
        return FIELDS.stream().filter(field -> field.allowedFor(normalized)).toList();
    }

    /**
     * 種別の正規化。未指定・空は顧客向け（既存テンプレート・旧クライアント互換）。
     * 許容値以外は null を返し、呼び出し側で入力エラーにする。
     */
    public static String normalizeAudience(String audience) {
        if (audience == null || audience.isBlank()) {
            return AUDIENCE_CUSTOMER;
        }
        String upper = audience.trim().toUpperCase(Locale.ROOT);
        return AUDIENCE_CUSTOMER.equals(upper) || AUDIENCE_BP.equals(upper) ? upper : null;
    }

    /** 用紙サイズの正規化。未指定は A4、許容値以外は null。 */
    public static String normalizePaperSize(String paperSize) {
        if (paperSize == null || paperSize.isBlank()) {
            return DEFAULT_PAPER_SIZE;
        }
        String upper = paperSize.trim().toUpperCase(Locale.ROOT);
        return PAPER_SIZES.contains(upper) ? upper : null;
    }

    /**
     * テンプレート本文で使われている差し込み項目キー（カタログ順・重複なし）。
     * {@code {{key}}} と、既知キーに限る {@code {key}}} の両記法を見る
     * （TemplateRenderer の後方互換記法に合わせる）。snake_case 記法は camelCase へ寄せる。
     */
    public static List<String> usedKeys(String html) {
        if (html == null) {
            return List.of();
        }
        Set<String> found = new LinkedHashSet<>();
        Matcher doubleMatcher = DOUBLE_BRACE.matcher(html);
        while (doubleMatcher.find()) {
            String key = canonicalKey(doubleMatcher.group(1));
            if (key != null) {
                found.add(key);
            }
        }
        Matcher singleMatcher = SINGLE_BRACE.matcher(html);
        while (singleMatcher.find()) {
            String key = canonicalKey(singleMatcher.group(1));
            if (key != null) {
                found.add(key);
            }
        }
        return FIELDS.stream().map(Field::key).filter(found::contains).toList();
    }

    /** {@code {{key}}} で書かれた未知キー（typo等）。保存時に拒否する対象。 */
    public static List<String> unknownDoubleBraceKeys(String html) {
        if (html == null) {
            return List.of();
        }
        Set<String> unknown = new LinkedHashSet<>();
        Matcher matcher = DOUBLE_BRACE.matcher(html);
        while (matcher.find()) {
            if (canonicalKey(matcher.group(1)) == null) {
                unknown.add(matcher.group(1));
            }
        }
        return new ArrayList<>(unknown);
    }

    /** 種別で使えない項目が本文にあれば、そのキー一覧を返す（顧客向けの支払単価など）。 */
    public static List<String> forbiddenKeys(String audience, String html) {
        String normalized = normalizeAudience(audience);
        return usedKeys(html).stream()
                .filter(key -> !BY_KEY.get(key).allowedFor(normalized))
                .toList();
    }

    /** allowed_fields_json に保存する形（使用項目のJSON配列）。 */
    public static String allowedFieldsJson(String html) {
        return usedKeys(html).stream()
                .map(key -> "\"" + key + "\"")
                .collect(Collectors.joining(",", "[", "]"));
    }

    /** 完全一致 → snake_case→camelCase の順でカタログキーへ寄せる。無ければ null。 */
    private static String canonicalKey(String raw) {
        if (BY_KEY.containsKey(raw)) {
            return raw;
        }
        String camel = snakeToCamel(raw);
        return BY_KEY.containsKey(camel) ? camel : null;
    }

    private static String snakeToCamel(String s) {
        if (s.indexOf('_') < 0) {
            return s;
        }
        StringBuilder out = new StringBuilder(s.length());
        boolean upper = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_') {
                upper = true;
            } else if (upper) {
                out.append(Character.toUpperCase(c));
                upper = false;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
