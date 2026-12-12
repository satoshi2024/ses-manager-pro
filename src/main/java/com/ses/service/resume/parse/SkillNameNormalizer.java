package com.ses.service.resume.parse;

import org.apache.commons.text.similarity.JaroWinklerSimilarity;
import org.apache.commons.text.similarity.LevenshteinDistance;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * スキル名の表記ゆれをそろえる。
 *
 * <ol>
 *   <li>同梱の辞書（{@code resume/skill-dictionary.tsv}：正式名と別名）と、渡されたマスタのタグ名・承認済み別名で完全一致を探す。
 *       比較は NFKC・小文字・空白と {@code . - _ ・} を除いた形で行う（{@code SpringBoot} / {@code Spring Boot}、{@code Vue.js} / {@code VUE}）。</li>
 *   <li>末尾の版番号を外して再度探す（{@code Java17} → Java、{@code Vue3} → Vue.js、{@code Oracle19c} → Oracle）。</li>
 *   <li>英数字だけの 4 文字以上の名前は、Levenshtein 距離 1 以下、または距離 2 以下かつ Jaro-Winkler 0.92 以上で
 *       一意に近い名前へ補正する（{@code Jekins}・{@code Strtus2}・{@code WebShpere}・{@code Andriod}）。5 文字以下で頭文字が違うものは
 *       補正しない（{@code Jest} を REST にしない）。補正したことは結果に残し、
 *       審査画面で確認できるようにする。</li>
 * </ol>
 */
public final class SkillNameNormalizer {

    public static final String DICTIONARY_RESOURCE = "resume/skill-dictionary.tsv";

    private static final Pattern VERSION_SUFFIX = Pattern.compile("^(.*?[a-z#+])v?\\d+[a-z]?$");
    private static final Pattern FUZZY_TARGET = Pattern.compile("^[a-z0-9#+/]{4,}$");
    private static final LevenshteinDistance LEVENSHTEIN = new LevenshteinDistance(2);
    private static final JaroWinklerSimilarity JARO_WINKLER = new JaroWinklerSimilarity();

    private static volatile SkillNameNormalizer defaultInstance;

    /** 比較用の形 → 正式名 */
    private final Map<String, String> canonicalByKey;
    /** 正式名・別名の表記（自己PR等の本文から探すため） → 正式名 */
    private final Map<String, String> surfaceForms;

    private SkillNameNormalizer(Map<String, String> canonicalByKey, Map<String, String> surfaceForms) {
        this.canonicalByKey = canonicalByKey;
        this.surfaceForms = surfaceForms;
    }

    /** 解決の種類。 */
    public enum Kind {
        /** 正式名と一致 */
        EXACT,
        /** 別名と一致 */
        ALIAS,
        /** 版番号を外して一致 */
        VERSION,
        /** 綴り誤りを補正 */
        FUZZY,
        /** 辞書に無い */
        UNKNOWN
    }

    public record Resolution(String raw, String name, Kind kind) {
        public boolean known() {
            return kind != Kind.UNKNOWN;
        }
    }

    /** 同梱辞書だけの既定インスタンス。 */
    public static SkillNameNormalizer defaultInstance() {
        SkillNameNormalizer local = defaultInstance;
        if (local == null) {
            synchronized (SkillNameNormalizer.class) {
                local = defaultInstance;
                if (local == null) {
                    local = loadDefault();
                    defaultInstance = local;
                }
            }
        }
        return local;
    }

    private static SkillNameNormalizer loadDefault() {
        Map<String, String> byKey = new LinkedHashMap<>();
        Map<String, String> surfaces = new LinkedHashMap<>();
        try (InputStream in = SkillNameNormalizer.class.getClassLoader().getResourceAsStream(DICTIONARY_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("スキル辞書が見つかりません: " + DICTIONARY_RESOURCE);
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                String[] parts = trimmed.split("\t", 2);
                String canonical = parts[0].strip();
                if (canonical.isEmpty()) {
                    continue;
                }
                byKey.putIfAbsent(key(canonical), canonical);
                surfaces.putIfAbsent(canonical, canonical);
                if (parts.length > 1) {
                    for (String alias : parts[1].split("\\|")) {
                        String a = alias.strip();
                        if (!a.isEmpty()) {
                            byKey.putIfAbsent(key(a), canonical);
                            surfaces.putIfAbsent(a, canonical);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("スキル辞書を読めません", e);
        }
        return new SkillNameNormalizer(Map.copyOf(byKey), Map.copyOf(surfaces));
    }

    /**
     * マスタ（{@code m_skill_tag}）のタグ名と承認済み別名（{@code t_skill_tag_alias}）を加えた辞書を作る。
     * マスタに辞書の正式名と同じ比較形のタグがあれば、マスタの表記を正式名として使う（確定時に既存タグへ寄せ、重複タグを作らない）。
     *
     * @param masterTagNames マスタのタグ名
     * @param approvedAliases 別名 → マスタのタグ名
     */
    public SkillNameNormalizer withMaster(Collection<String> masterTagNames, Map<String, String> approvedAliases) {
        Map<String, String> byKey = new LinkedHashMap<>(canonicalByKey);
        Map<String, String> surfaces = new LinkedHashMap<>(surfaceForms);
        Map<String, String> renamed = new LinkedHashMap<>();
        if (masterTagNames != null) {
            for (String tag : masterTagNames) {
                if (tag == null || tag.isBlank()) {
                    continue;
                }
                String tagName = tag.strip();
                String k = key(tagName);
                String dictionaryCanonical = byKey.get(k);
                if (dictionaryCanonical != null && !dictionaryCanonical.equals(tagName)) {
                    renamed.put(dictionaryCanonical, tagName);
                }
                // 本文中の言及探し（findMentions）には使わない。マスタには一般語に近いタグもあり、誤検出が増えるため。
                byKey.put(k, tagName);
            }
        }
        if (!renamed.isEmpty()) {
            byKey.replaceAll((k, v) -> renamed.getOrDefault(v, v));
            surfaces.replaceAll((k, v) -> renamed.getOrDefault(v, v));
        }
        if (approvedAliases != null) {
            approvedAliases.forEach((alias, canonical) -> {
                if (alias != null && !alias.isBlank() && canonical != null && !canonical.isBlank()) {
                    byKey.put(key(alias), canonical.strip());
                    surfaces.putIfAbsent(alias.strip(), canonical.strip());
                }
            });
        }
        return new SkillNameNormalizer(Map.copyOf(byKey), Map.copyOf(surfaces));
    }

    /** 比較用の形: NFKC・小文字・空白と {@code . - _ ・} を除く。 */
    public static String key(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s._\\-・･]", "");
    }

    /** 表示用に空白を整えただけの名前。 */
    public static String clean(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("\\s+", " ").strip();
    }

    public Resolution resolve(String raw) {
        String cleaned = clean(raw);
        String current = cleaned;
        // 「.NET(C#,ASP)」のように括弧で補足が付いていることがある。末尾の括弧書きを外して引き直す。
        // 再帰にすると括弧の数だけ呼び出しが積み上がり、括弧を何千組も並べた入力で
        // StackOverflowError になるため、ループにして回数にも上限を付ける
        for (int attempt = 0; attempt <= 3; attempt++) {
            Resolution resolved = resolveOnce(raw, current);
            if (resolved.known()) {
                return attempt == 0 ? resolved : new Resolution(raw, resolved.name(), Kind.ALIAS);
            }
            if (attempt == 3) {
                break;
            }
            String withoutParen = stripTrailingParen(current);
            if (withoutParen.isEmpty() || withoutParen.equals(current)) {
                break;
            }
            current = withoutParen;
        }
        return new Resolution(raw, cleaned, Kind.UNKNOWN);
    }

    /** 括弧書きの除去を除く解決（完全一致・別名・版番号・綴り補正）。 */
    private Resolution resolveOnce(String raw, String cleaned) {
        String k = key(cleaned);
        if (k.isEmpty()) {
            return new Resolution(raw, cleaned, Kind.UNKNOWN);
        }
        String hit = canonicalByKey.get(k);
        if (hit != null) {
            return new Resolution(raw, hit, key(hit).equals(k) ? Kind.EXACT : Kind.ALIAS);
        }
        Matcher version = VERSION_SUFFIX.matcher(k);
        String base = version.matches() ? version.group(1) : null;
        if (base != null && canonicalByKey.containsKey(base)) {
            return new Resolution(raw, canonicalByKey.get(base), Kind.VERSION);
        }
        String fuzzy = fuzzy(base != null ? base : k);
        if (fuzzy == null && base != null) {
            fuzzy = fuzzy(k);
        }
        if (fuzzy != null) {
            return new Resolution(raw, fuzzy, Kind.FUZZY);
        }
        return new Resolution(raw, cleaned, Kind.UNKNOWN);
    }

    /** 末尾の括弧書きを 1 つ外す（例: {@code .NET(C#,ASP)} → {@code .NET}）。無ければそのまま返す。 */
    private static String stripTrailingParen(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        if (end == 0 || (text.charAt(end - 1) != ')' && text.charAt(end - 1) != '）')) {
            return text;
        }
        for (int i = end - 2; i >= 0; i--) {
            char ch = text.charAt(i);
            if (ch == ')' || ch == '）') {
                return text;
            }
            if (ch == '(' || ch == '（') {
                return text.substring(0, i).strip();
            }
        }
        return text;
    }

    /** 辞書・版番号の除去で一致するか（綴り補正は含めない）。 */
    public boolean isKnownExactly(String raw) {
        Resolution r = resolve(raw);
        return r.kind() == Kind.EXACT || r.kind() == Kind.ALIAS || r.kind() == Kind.VERSION;
    }

    private String fuzzy(String k) {
        if (!FUZZY_TARGET.matcher(k).matches()) {
            return null;
        }
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        double bestSimilarity = 0;
        boolean tie = false;
        for (Map.Entry<String, String> entry : canonicalByKey.entrySet()) {
            String candidate = entry.getKey();
            if (candidate.length() < 4 || Math.abs(candidate.length() - k.length()) > 2) {
                continue;
            }
            int distance = LEVENSHTEIN.apply(k, candidate);
            if (distance < 0) {
                continue;
            }
            double similarity = JARO_WINKLER.apply(k, candidate);
            boolean accepted = distance <= 1 || (distance == 2 && k.length() >= 5 && similarity >= 0.92);
            if (accepted && k.length() <= 5 && k.charAt(0) != candidate.charAt(0)) {
                // 短い名前で頭文字が違うものは別の技術のことが多い（Jest と REST）
                accepted = false;
            }
            if (!accepted) {
                continue;
            }
            if (distance < bestDistance || (distance == bestDistance && similarity > bestSimilarity)) {
                tie = best != null && distance == bestDistance && similarity == bestSimilarity
                        && !entry.getValue().equals(best);
                best = entry.getValue();
                bestDistance = distance;
                bestSimilarity = similarity;
            } else if (distance == bestDistance && similarity == bestSimilarity && !entry.getValue().equals(best)) {
                tie = true;
            }
        }
        return tie ? null : best;
    }

    /**
     * 本文（自己PR・備考）に現れるスキル名を、現れた順に正式名で返す。誤検出を避けるため 3 文字以上の英数字の表記
     * （前後が英数字でない）と、2 文字以上の日本語の表記だけを探す。
     */
    public List<String> findMentions(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        // 辞書の表記ごとに本文を走査するため、際限なく長い本文では先頭だけを見る
        if (text.length() > 60_000) {
            text = text.substring(0, 60_000);
        }
        String haystack = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        List<int[]> ranges = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, String> entry : surfaceForms.entrySet()) {
            String surface = Normalizer.normalize(entry.getKey(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            boolean ascii = surface.chars().allMatch(ch -> ch < 0x80);
            if ((ascii && surface.length() < 3) || (!ascii && surface.length() < 2)) {
                continue;
            }
            int from = 0;
            while (true) {
                int at = haystack.indexOf(surface, from);
                if (at < 0) {
                    break;
                }
                int end = at + surface.length();
                boolean boundary = !ascii || ((at == 0 || !isAsciiAlnum(haystack.charAt(at - 1)))
                        && (end >= haystack.length() || !isAsciiAlnum(haystack.charAt(end))));
                if (boundary) {
                    ranges.add(new int[]{at, end});
                    names.add(entry.getValue());
                }
                from = at + 1;
            }
        }
        // 位置の早い順、同じ位置なら長い表記（「Spring Boot」を「Spring」より）を採り、採った範囲と重なるものは捨てる
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < ranges.size(); i++) {
            order.add(i);
        }
        order.sort((a, b) -> ranges.get(a)[0] != ranges.get(b)[0]
                ? Integer.compare(ranges.get(a)[0], ranges.get(b)[0])
                : Integer.compare(ranges.get(b)[1], ranges.get(a)[1]));
        Set<String> ordered = new LinkedHashSet<>();
        int coveredUntil = -1;
        for (int i : order) {
            int[] range = ranges.get(i);
            if (range[0] < coveredUntil) {
                continue;
            }
            ordered.add(names.get(i));
            coveredUntil = range[1];
        }
        return new ArrayList<>(ordered);
    }

    private static boolean isAsciiAlnum(char ch) {
        return ch < 0x80 && Character.isLetterOrDigit(ch);
    }
}
