package com.ses.service.resume.parse;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * スキル表（記号で習熟度を付ける表）を読む。
 *
 * <p>凡例（{@code ◎：指導可能 ○：独力で可能 △：経験あり} や {@code A：… B：…}）をシートから探して記号の意味を決め、
 * 記号の付いたセルだけを数える。スキル名は記号の左（ラベルが左にある表）か、上（見出しが上にある表）から取る。
 * 凡例が無いときは ◎=上級・○=中級・△=初級 とみなす。列の見出しが「上級／中級／初級」の表では、記号の列の見出しを習熟度とする。</p>
 */
final class SkillMatrixExtractor {

    static final String ADVANCED = "上級";
    static final String INTERMEDIATE = "中級";
    static final String BEGINNER = "初級";
    static final String NONE = "NONE";

    /**
     * 読み取った 1 件。{@code months} は経験月数（不明は -1）。{@code address} は確認者に見せる原文の場所。
     * {@code levelNote} は習熟度を推定したときの理由（凡例が無い、凡例の説明から決められず並び順で決めた等）。
     * 凡例どおりに決めたときは null。
     */
    record Mark(String rawName, String proficiency, int months, String address, String levelNote) {
        Mark(String rawName, String proficiency, int months, String address) {
            this(rawName, proficiency, months, address, null);
        }
    }

    /** 凡例の無いシートで記号の意味をみなしたときの説明。 */
    static final String ASSUMED_LEGEND = "凡例が無いため、◎＝上級・○＝中級・△＝初級とみなしました";

    private static final String SYMBOLS = "◎○〇◯△▲●×✕";
    private static final Pattern LEGEND_ENTRY = Pattern.compile(
            "([" + SYMBOLS + "])\\s*[:：=＝]?\\s*|(?<![A-Za-z])([A-D])\\s*[:：=＝、,]\\s*");
    /** 「スキルレベル｜A｜熟練｜B｜経験がある」のように、英字と説明が別のセルに並ぶ凡例。見出し語のある行だけで使う。 */
    private static final Pattern LEGEND_ENTRY_SPACED = Pattern.compile("(?<![A-Za-z0-9])([A-D])\\s+(?=[^\\x00-\\x7F])");
    private static final Pattern LEGEND_ROW_WORD = Pattern.compile("レベル|凡例|習熟|評価|ランク|スキル");
    /** 語学の凡例（「A：ネイティブ」「◎：問題なし」）。記号の意味には使わず、行を読み飛ばすだけにする。 */
    private static final Pattern LANGUAGE_LEGEND = Pattern.compile("ネイティブ|ビジネス|会話|問題なし|不足|弱い|難し|言語能力|語学");
    /** 語学の表や得意工程の欄に付いた記号。スキルとしては読まない。 */
    private static final Set<String> NOT_SKILLS = Set.of(
            "日本語", "英語", "中国語", "韓国語", "その他", "読み", "書き", "会話", "聞く", "話す", "聞き取り", "読解", "読解能力",
            "業務会話", "日常会話", "設計書作成", "仕様書解読", "仕様書作成", "会話レベル", "日本語等級", "英語等級", "言語種別",
            "スキルレベル", "語学", "設計", "pg作成", "バグ修正", "分析・提案", "分析", "提案", "得意分野");
    private static final Pattern UNDERSTANDING = Pattern.compile("理解度[(（]?(高|中|低)");
    private static final Pattern EXPERIENCE_ONLY = Pattern.compile("^(?:業務|実務)?経験(?:あり|有り?|がある)$");
    private static final Pattern NONE_WORDS = Pattern.compile("未経験|経験なし|経験無し|知識なし|^なし$|^無し$|できない");
    private static final Pattern BEGINNER_STRONG = Pattern.compile("指導.{0,4}(受け|もと|下)|指示.{0,4}(受け|もと|下)|サポート|補助|フォロー|学習|勉強|基礎|少し|触った|調べながら|初級|知識のみ|知識あり");
    private static final Pattern ADVANCED_WORDS = Pattern.compile("指導|教え|リード|精通|熟練|エキスパート|上級|十分|高度|有識|リーダー|設計から");
    private static final Pattern INTERMEDIATE_WORDS = Pattern.compile("独力|一人で|1人で|単独|自力|中級|問題なく|実務|業務|実践|できる|出来る");
    private static final Pattern BEGINNER_WEAK = Pattern.compile("経験あり|経験有|使用経験|参考");
    private static final Pattern ROW_LABEL = Pattern.compile("レベル|習熟|評価|経験|スキル|ランク|level|rank", Pattern.CASE_INSENSITIVE);
    private static final Pattern NAME_WITH_YEARS = Pattern.compile("^(.+?)\\s*[(（]\\s*(\\d+(?:\\.\\d)?\\s*年[^)）]*)[)）]\\s*$");
    private static final Set<String> STOP_NAMES = Set.of(
            "経験年数", "年数", "期間", "備考", "合計", "言語", "os", "db", "ツール", "フレームワーク", "fw", "カテゴリ", "分類",
            "種別", "項目", "名称", "スキル", "その他", "上級", "中級", "初級", "凡例", "開発言語", "ミドルウェア", "データベース",
            "クラウド", "インフラ", "環境", "自己評価", "使用経験", "業務経験", "技術", "技術名");

    private SkillMatrixExtractor() {
    }

    static List<Mark> extract(SheetGrid sheet, Set<Integer> excludedRows) {
        Map<Integer, Map<String, String>> legendRows = new LinkedHashMap<>();
        Set<Integer> skipRows = new java.util.HashSet<>();
        for (int r = 0; r < sheet.rowCount(); r++) {
            String rowText = String.join(" ", sheet.rowTexts(r));
            Map<String, String> legend = legendOfRow(rowText);
            if (!legend.isEmpty()) {
                skipRows.add(r);
                if (!LANGUAGE_LEGEND.matcher(ResumeText.compact(rowText)).find()) {
                    legendRows.put(r, legend);
                }
            }
        }
        // 凡例が複数あるとき（技術スキルと語学で別の凡例など）は、記号にいちばん近い凡例を使う
        Map<Integer, Map<String, String>> legends = new LinkedHashMap<>();
        Map<Integer, Map<String, String>> descriptions = new LinkedHashMap<>();
        // 凡例の説明から決められず、並び順で決めた記号（凡例ごと）
        Map<Integer, Set<String>> guessed = new LinkedHashMap<>();
        if (legendRows.isEmpty()) {
            Map<String, String> legend = new HashMap<>();
            legend.put("◎", ADVANCED);
            legend.put("○", INTERMEDIATE);
            legend.put("△", BEGINNER);
            legend.put("▲", BEGINNER);
            // ● は「上級｜中級｜初級」の列に付けて使うことが多い。列の見出しが無ければ中級とみなす
            legend.put("●", INTERMEDIATE);
            legend.put("×", NONE);
            addLevelWords(legend);
            legends.put(-1, legend);
            descriptions.put(-1, Map.of());
        } else {
            for (Map.Entry<Integer, Map<String, String>> e : legendRows.entrySet()) {
                Map<String, String> legend = new HashMap<>();
                Map<String, String> legendDescriptions = new HashMap<>();
                Set<String> byOrder = new java.util.HashSet<>();
                for (Map.Entry<String, String> m : e.getValue().entrySet()) {
                    String[] levelAndDescription = m.getValue().split("\t", 2);
                    legend.putIfAbsent(m.getKey(), levelAndDescription[0]);
                    if (levelAndDescription.length > 1 && classifyDescription(levelAndDescription[1]) == null) {
                        byOrder.add(m.getKey());
                    }
                    if (levelAndDescription.length > 1) {
                        legendDescriptions.putIfAbsent(ResumeText.compact(levelAndDescription[1]), levelAndDescription[0]);
                    }
                }
                addLevelWords(legend);
                legends.put(e.getKey(), legend);
                guessed.put(e.getKey(), byOrder);
                descriptions.put(e.getKey(), legendDescriptions);
            }
        }

        List<Mark> marks = new ArrayList<>();
        for (int r = 0; r < sheet.rowCount(); r++) {
            if (excludedRows.contains(r) || skipRows.contains(r)) {
                continue;
            }
            int nearest = nearestLegend(legends.keySet(), r);
            Map<String, String> legend = legends.get(nearest);
            Map<String, String> legendDescriptions = descriptions.get(nearest);
            int c = 0;
            while (c < sheet.colCount()) {
                int next = sheet.lastCol(r, c) + 1;
                if (sheet.isOwner(r, c)) {
                    String level = legend.get(normalizeMark(sheet.text(r, c)));
                    if (level != null && isLetter(sheet.text(r, c)) && nextIsMark(sheet, r, c, legend) && !nameAbove(sheet, r, c)) {
                        // 「C | B」のように英字 1 文字の右に記号がある。英字はスキル名（C 言語など）として扱う。
                        level = null;
                    }
                    if (level != null && !NONE.equals(level)) {
                        String symbol = normalizeMark(sheet.text(r, c));
                        String note = null;
                        boolean levelWord = symbol.equals(ADVANCED) || symbol.equals(INTERMEDIATE) || symbol.equals(BEGINNER);
                        if (!levelWord && nearest == -1) {
                            note = ASSUMED_LEGEND;
                        } else if (!levelWord && guessed.getOrDefault(nearest, Set.of()).contains(symbol)) {
                            note = "凡例の「" + symbol + "」の説明からレベルを決められず、並び順で" + level + "とみなしました";
                        }
                        Mark mark = readMark(sheet, r, c, level, note, legend, legendDescriptions);
                        if (mark != null) {
                            marks.add(mark);
                        }
                    }
                }
                c = Math.max(next, c + 1);
            }
        }
        return marks;
    }

    private static void addLevelWords(Map<String, String> legend) {
        legend.putIfAbsent(ADVANCED, ADVANCED);
        legend.putIfAbsent(INTERMEDIATE, INTERMEDIATE);
        legend.putIfAbsent(BEGINNER, BEGINNER);
    }

    private static int nearestLegend(Set<Integer> legendRows, int r) {
        int best = -1;
        for (int row : legendRows) {
            if (best == -1 || Math.abs(row - r) < Math.abs(best - r)) {
                best = row;
            }
        }
        return best;
    }

    /** 行が凡例なら「記号 → 習熟度\t説明」を返す。凡例でなければ空。 */
    static Map<String, String> legendOfRow(String rowText) {
        String text = ResumeText.nfkc(rowText).replace('〇', '○').replace('◯', '○').replace('✕', '×');
        Matcher m = LEGEND_ENTRY.matcher(text);
        if (countMatches(LEGEND_ENTRY, text) < 2 && LEGEND_ROW_WORD.matcher(text).find()
                && countMatches(LEGEND_ENTRY_SPACED, text) >= 2) {
            m = LEGEND_ENTRY_SPACED.matcher(text);
        }
        List<int[]> starts = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        List<Boolean> explicit = new ArrayList<>();
        while (m.find()) {
            starts.add(new int[]{m.start(), m.end()});
            boolean spaced = m.groupCount() < 2;
            keys.add(m.group(1) != null ? m.group(1).toUpperCase(Locale.ROOT) : m.group(2).toUpperCase(Locale.ROOT));
            explicit.add(spaced || m.group(2) != null || m.group().matches(".*[:：=＝].*"));
        }
        if (starts.size() < 2) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        int classified = 0;
        int explicitCount = 0;
        String previous = null;
        for (int i = 0; i < starts.size(); i++) {
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] : text.length();
            String description = text.substring(starts.get(i)[1], end).replaceAll("[,、/／]+$", "").strip();
            if (description.isEmpty() || description.length() > 40) {
                continue;
            }
            String level = classifyDescription(description);
            if (level != null) {
                classified++;
            }
            if (explicit.get(i)) {
                explicitCount++;
            }
            if (level == null) {
                // 説明から決められないときは、並び順で一つ前の記号より一段下とする
                level = previous == null ? ADVANCED : ADVANCED.equals(previous) ? INTERMEDIATE : BEGINNER;
            }
            previous = level;
            result.putIfAbsent(keys.get(i), level + "\t" + description);
        }
        if (result.size() >= 2 && (classified >= 2 || explicitCount >= 2)) {
            return result;
        }
        return Map.of();
    }

    private static int countMatches(Pattern p, String text) {
        Matcher m = p.matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    static String classifyDescription(String description) {
        String d = ResumeText.compact(description);
        Matcher understanding = UNDERSTANDING.matcher(d);
        if (understanding.find()) {
            return switch (understanding.group(1)) {
                case "高" -> ADVANCED;
                case "中" -> INTERMEDIATE;
                default -> BEGINNER;
            };
        }
        if (EXPERIENCE_ONLY.matcher(d).matches()) {
            return null;
        }
        if (NONE_WORDS.matcher(d).find()) {
            return NONE;
        }
        if (BEGINNER_STRONG.matcher(d).find()) {
            return BEGINNER;
        }
        if (ADVANCED_WORDS.matcher(d).find()) {
            return ADVANCED;
        }
        if (INTERMEDIATE_WORDS.matcher(d).find()) {
            return INTERMEDIATE;
        }
        if (BEGINNER_WEAK.matcher(d).find()) {
            return BEGINNER;
        }
        return null;
    }

    static String normalizeMark(String text) {
        String t = ResumeText.compact(text).replace('〇', '○').replace('◯', '○').replace('✕', '×');
        return t.length() == 1 ? t.toUpperCase(Locale.ROOT) : t;
    }

    private static boolean isMarkText(String text, Map<String, String> legend) {
        return legend.containsKey(normalizeMark(text)) || "-".equals(ResumeText.compact(text));
    }

    /** 1 文字の言語名（C 言語・R 言語）。「C｜B」のように右に記号があれば、この英字はスキル名として扱う。 */
    private static boolean isLetter(String text) {
        return ResumeText.compact(text).matches("^[CRcr]$");
    }

    private static int nextOwnerCol(SheetGrid sheet, int r, int c) {
        int col = sheet.lastCol(r, c) + 1;
        while (sheet.inRange(r, col) && sheet.isBlank(r, col)) {
            col = sheet.lastCol(r, col) + 1;
        }
        return sheet.inRange(r, col) ? sheet.ownerCol(r, col) : -1;
    }

    /** 真上のセルにスキル名か記号がある（見出しが上にある表や記号の並ぶ列で、この英字は記号）。 */
    private static boolean nameAbove(SheetGrid sheet, int r, int c) {
        if (r == 0) {
            return false;
        }
        String t = sheet.text(r - 1, c);
        return !t.isBlank() && !STOP_NAMES.contains(ResumeText.compact(t).toLowerCase(Locale.ROOT));
    }

    /** 左のセルが分類名の形（上の行から縦に結合している、または真上が空いている）か。 */
    private static boolean isCategoryCell(SheetGrid sheet, int r, int c) {
        int top = sheet.ownerRow(r, c);
        return top < r || (top > 0 && sheet.isBlank(top - 1, c));
    }

    /** 真上のセルが記号のセルと同じ列幅で、スキル名らしい文字を持つか。 */
    private static boolean nameDirectlyAbove(SheetGrid sheet, int r, int c, Map<String, String> legend) {
        int above = sheet.ownerRow(r, c) - 1;
        if (above < 0) {
            return false;
        }
        int oc = sheet.ownerCol(r, c);
        if (sheet.ownerCol(above, oc) != oc || sheet.lastCol(above, oc) != sheet.lastCol(r, oc)) {
            return false;
        }
        String t = sheet.text(above, oc);
        String compact = ResumeText.compact(t);
        return !t.isBlank() && !isMarkText(t, legend) && !ResumeText.isYearsText(t)
                && !ROW_LABEL.matcher(compact).find()
                && !STOP_NAMES.contains(compact.toLowerCase(Locale.ROOT))
                && isPlausibleName(cleanName(t));
    }

    private static boolean nextIsMark(SheetGrid sheet, int r, int c, Map<String, String> legend) {
        int next = nextOwnerCol(sheet, r, c);
        return next >= 0 && isMarkText(sheet.text(r, next), legend);
    }

    private static Mark readMark(SheetGrid sheet, int r, int c, String level, String levelNote, Map<String, String> legend,
                                 Map<String, String> legendDescriptions) {
        int months = -1;
        String name = null;
        boolean fromLeft = false;
        int col = c - 1;
        int nameCol = -1;
        while (col >= 0) {
            int oc = sheet.ownerCol(r, col);
            String t = sheet.text(r, oc);
            if (!t.isBlank()) {
                if (ResumeText.isYearsText(t)) {
                    months = Math.max(months, ResumeText.parseMonths(t));
                } else if (isLetter(t) && name == null && months < 0 && nextOwnerCol(sheet, r, oc) == c && !nameAbove(sheet, r, oc)) {
                    name = t;
                    nameCol = oc;
                    fromLeft = true;
                    break;
                } else if (isMarkText(t, legend) || ROW_LABEL.matcher(ResumeText.compact(t)).find()) {
                    break;
                } else {
                    name = t;
                    nameCol = oc;
                    fromLeft = true;
                    break;
                }
            }
            col = oc - 1;
        }
        if (fromLeft && nameDirectlyAbove(sheet, r, c, legend) && isCategoryCell(sheet, r, nameCol)) {
            // 名前の行と記号の行が交互に並ぶ表。左にあるのは分類名（上の行にまたがるか上が空いている）で、
            // 記号の真上の同じ幅のセルがスキル名
            name = null;
            fromLeft = false;
            months = -1;
        }
        if (name == null) {
            for (int up = r - 1; up >= Math.max(0, r - 3); up--) {
                String t = sheet.text(up, c);
                if (t.isBlank() || isMarkText(t, legend) || ResumeText.isYearsText(t)) {
                    continue;
                }
                if (ROW_LABEL.matcher(ResumeText.compact(t)).find() && ResumeText.compact(t).length() <= 6) {
                    break;
                }
                name = t;
                break;
            }
            // 見出しが上にある表では、経験年数が記号の下の行に書かれることがある
            int below = sheet.lastRow(r, c) + 1;
            if (name != null && sheet.inRange(below, c) && ResumeText.isYearsText(sheet.text(below, c))) {
                months = Math.max(months, ResumeText.parseMonths(sheet.text(below, c)));
            }
        }
        if (name == null) {
            return null;
        }
        int right = sheet.lastCol(r, c) + 1;
        if (sheet.inRange(r, right) && ResumeText.isYearsText(sheet.text(r, right))) {
            months = Math.max(months, ResumeText.parseMonths(sheet.text(r, right)));
        }
        // マーク自体が「上級／中級／初級」の語なら、その行のレベルが正。列見出しで上書きすると
        // 1 行上のスキルのレベルセルを見出しと誤認して 1 行ずれる（#273）
        String markText = ResumeText.compact(sheet.text(r, c));
        boolean levelWordMark = markText.equals(ADVANCED) || markText.equals(INTERMEDIATE)
                || markText.equals(BEGINNER);
        if (fromLeft && !levelWordMark) {
            String columnLevel = columnLevel(sheet, r, c, legend, legendDescriptions);
            if (columnLevel != null) {
                level = columnLevel;
                levelNote = null;
            }
        }
        String cleaned = cleanName(name);
        Matcher withYears = NAME_WITH_YEARS.matcher(cleaned);
        if (withYears.matches()) {
            cleaned = withYears.group(1).strip();
            int m = ResumeText.parseMonths(withYears.group(2));
            if (m >= 0) {
                months = Math.max(months, m);
            }
        }
        if (!isPlausibleName(cleaned)) {
            return null;
        }
        return new Mark(cleaned, NONE.equals(level) ? null : level, months, sheet.location(r, c), levelNote);
    }

    /** 記号の列の見出しが「上級／中級／初級」や凡例の説明なら、その列の意味を習熟度とする。 */
    private static String columnLevel(SheetGrid sheet, int r, int c, Map<String, String> legend,
                                      Map<String, String> legendDescriptions) {
        for (int up = r - 1; up >= Math.max(0, r - 40); up--) {
            String t = sheet.text(up, c);
            String compact = ResumeText.compact(t);
            if (compact.equals(ADVANCED) || compact.equals(INTERMEDIATE) || compact.equals(BEGINNER)) {
                return compact;
            }
            if (t.isBlank() || isMarkText(t, legend)) {
                continue;
            }
            return legendDescriptions.get(compact);
        }
        return null;
    }

    private static String cleanName(String raw) {
        String t = ResumeText.nfkc(raw);
        String[] lines = t.split("\\R");
        boolean vertical = lines.length > 1;
        for (String line : lines) {
            if (line.strip().length() > 1) {
                vertical = false;
                break;
            }
        }
        t = vertical ? ResumeText.compact(t) : t.replaceAll("\\s+", " ").strip();
        return t.replaceAll("^[■□◆◇●・*※]+", "").strip();
    }

    private static boolean isPlausibleName(String name) {
        if (name.isEmpty() || name.length() > 40 || name.contains("。") || name.contains(":") || name.contains("：")) {
            return false;
        }
        String key = ResumeText.compact(name).toLowerCase(Locale.ROOT);
        if (STOP_NAMES.contains(key) || NOT_SKILLS.contains(key) || key.matches("^[\\d.,]+$") || JapaneseDateParser.parseDate(name).isPresent()) {
            return false;
        }
        for (String phase : CareerTableExtractor.PHASE_WORDS) {
            if (phase.equalsIgnoreCase(key)) {
                return false;
            }
        }
        return true;
    }
}
