package com.ses.service.resume.parse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 最寄り駅の表記（{@code 東西線 西葛西}・{@code 中央線　武蔵小金井駅}・{@code 船堀}）から、駅名・路線・都道府県を引く。
 *
 * <p>データは要員画面の駅名入力と同じ {@code static/data/station_names.json}（駅名と「都道府県 路線」の組、約 1 万件）を使う。
 * 新しい外部データは持ち込まない。路線は要員画面と同じく「都道府県 路線」の路線部分を {@code railwayCompany} に入れる。</p>
 */
@Slf4j
@Component
public class StationDictionary {

    static final String RESOURCE = "static/data/station_names.json";

    private volatile Map<String, List<String>> index;

    /** 引いた結果。路線・都道府県は一意に決まらなければ null。 */
    public record StationMatch(String station, String prefecture, String line, boolean ambiguous) {
    }

    public Optional<StationMatch> lookup(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        Map<String, List<String>> idx = index();
        if (idx.isEmpty()) {
            return Optional.empty();
        }
        String text = stripAccessNote(stripBracketed(Normalizer.normalize(raw, Normalizer.Form.NFKC), "(（[", ")）]", " "))
                .strip();
        String[] tokens = text.split("[\\s/,、・→]+");
        List<String> hints = new ArrayList<>();
        for (String t : tokens) {
            if (t.contains("線") || t.startsWith("JR") || t.contains("メトロ") || t.contains("都営")) {
                hints.add(t);
            }
        }
        for (int i = tokens.length - 1; i >= 0; i--) {
            String station = findStation(idx, tokens[i]);
            if (station != null) {
                return Optional.of(select(station, idx.get(station), hints));
            }
        }
        // 「東西線西葛西」のように路線と駅が続けて書かれている場合
        for (String t : tokens) {
            int at = t.lastIndexOf('線');
            if (at > 0 && at < t.length() - 1) {
                String station = findStation(idx, t.substring(at + 1));
                if (station != null) {
                    List<String> withHint = new ArrayList<>(hints);
                    withHint.add(t.substring(0, at + 1));
                    return Optional.of(select(station, idx.get(station), withHint));
                }
            }
        }
        return Optional.empty();
    }

    private static String findStation(Map<String, List<String>> idx, String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String t = token.strip();
        if (t.endsWith("駅") && t.length() > 1) {
            t = t.substring(0, t.length() - 1);
        }
        if (idx.containsKey(t)) {
            return t;
        }
        for (String variant : List.of(t.replace('ヶ', 'ケ'), t.replace('ケ', 'ヶ'), t.replace('ヵ', 'ケ'))) {
            if (idx.containsKey(variant)) {
                return variant;
            }
        }
        return null;
    }

    private static StationMatch select(String station, List<String> entries, List<String> hints) {
        List<String> candidates = entries;
        if (!hints.isEmpty()) {
            List<String> matched = new ArrayList<>();
            for (String entry : entries) {
                String line = lineOf(entry);
                for (String hint : hints) {
                    String h = looseLine(hint);
                    String l = looseLine(line);
                    if (!h.isEmpty() && (l.contains(h) || h.contains(l))) {
                        matched.add(entry);
                        break;
                    }
                }
            }
            if (!matched.isEmpty()) {
                candidates = matched;
            }
        }
        Set<String> prefectures = new LinkedHashSet<>();
        for (String entry : candidates) {
            prefectures.add(prefectureOf(entry));
        }
        String prefecture = prefectures.size() == 1 ? prefectures.iterator().next() : null;
        String line = candidates.size() == 1 ? lineOf(candidates.get(0)) : null;
        boolean ambiguous = prefecture == null || line == null;
        return new StationMatch(station, prefecture, line, ambiguous);
    }

    private static String prefectureOf(String entry) {
        int sp = entry.indexOf(' ');
        return sp < 0 ? entry : entry.substring(0, sp);
    }

    private static String lineOf(String entry) {
        int sp = entry.indexOf(' ');
        return sp < 0 ? "" : entry.substring(sp + 1);
    }

    /** 路線名のゆるい比較形（JR・東京メトロ・括弧書き・「線」を外し、の/ノ・ヶ/ケをそろえる）。 */
    private static String looseLine(String line) {
        return stripBracketed(Normalizer.normalize(line, Normalizer.Form.NFKC), "(", ")", "")
                .replace("JR", "").replace("東京メトロ", "").replace("線", "")
                .replace('の', 'ノ').replace('ヶ', 'ケ')
                .strip();
    }

    /**
     * 括弧書き（開き括弧から最初の閉じ括弧まで）を置き換える。
     * 正規表現の {@code .*?} で書くと、閉じ括弧の無い開き括弧を並べた入力で二乗の時間がかかるため走査で処理する。
     */
    private static String stripBracketed(String text, String open, String close, String replacement) {
        StringBuilder sb = null;
        int i = 0;
        while (i < text.length()) {
            if (open.indexOf(text.charAt(i)) >= 0) {
                int end = -1;
                for (int j = i + 1; j < text.length(); j++) {
                    if (close.indexOf(text.charAt(j)) >= 0) {
                        end = j;
                        break;
                    }
                }
                if (end < 0) {
                    break;
                }
                if (sb == null) {
                    sb = new StringBuilder(text.length());
                    sb.append(text, 0, i);
                }
                sb.append(replacement);
                i = end + 1;
                continue;
            }
            if (sb != null) {
                sb.append(text.charAt(i));
            }
            i++;
        }
        if (sb == null) {
            return text;
        }
        sb.append(text, i, text.length());
        return sb.toString();
    }

    /** 「徒歩5分」「バス10分」以降（その行の残り）を外す。 */
    private static String stripAccessNote(String text) {
        int at = -1;
        for (String keyword : List.of("徒歩", "バス", "車", "自転車")) {
            int found = text.indexOf(keyword);
            if (found >= 0 && (at < 0 || found < at)) {
                at = found;
            }
        }
        if (at < 0) {
            return text;
        }
        int lineEnd = text.indexOf('\n', at);
        return text.substring(0, at) + " " + (lineEnd < 0 ? "" : text.substring(lineEnd));
    }

    private Map<String, List<String>> index() {
        Map<String, List<String>> local = index;
        if (local == null) {
            synchronized (this) {
                local = index;
                if (local == null) {
                    local = load();
                    index = local;
                }
            }
        }
        return local;
    }

    private static Map<String, List<String>> load() {
        try (InputStream in = StationDictionary.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                log.warn("駅名データが見つからないため最寄り駅の補完を行いません: {}", RESOURCE);
                return Collections.emptyMap();
            }
            JsonNode root = new ObjectMapper().readTree(in);
            Map<String, List<String>> result = new HashMap<>();
            for (JsonNode node : root) {
                String name = node.path("name").asText("");
                String pref = node.path("pref").asText("");
                if (!name.isBlank() && !pref.isBlank()) {
                    result.computeIfAbsent(name, k -> new ArrayList<>()).add(pref);
                }
            }
            result.replaceAll((k, v) -> List.copyOf(v));
            return Map.copyOf(result);
        } catch (IOException | RuntimeException e) {
            log.warn("駅名データを読めないため最寄り駅の補完を行いません: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }
}
