package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.FieldNote;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「案件ごとに見出し行がある」形の職務経歴書（Word に多い）を読む。
 *
 * <pre>
 * | 2020年5月～2021年6月 ／ 車両通信システム開発 | 開発環境            | 規模・役割 |
 * | 【プロジェクト概要】…【担当フェーズ】…        | 【言語】Java【OS】… | 全30名 PG  |
 * </pre>
 *
 * <p>見出し行の最初のセルが「期間 ／ 案件名」で、ほかのセルが短い見出し（開発環境・規模・役割など）の行を案件の始まりとし、
 * 次の見出し行・空行・「■」で始まる節見出しまでを本文として、見出しの列ごとに内容・使用技術・規模と役割を読む。</p>
 */
final class ProjectBlockExtractor {

    private static final Pattern PERIOD_AND_NAME = Pattern.compile("^(.{4,40}?)\\s*[／/｜|]\\s*(.+)$", Pattern.DOTALL);
    /**
     * 「■案件1　2022年1月～現在　EC事業者 注文基盤」のように、印と番号のあとに期間と案件名が空白で並ぶ見出し。
     * 期間は西暦の年月と「～」（終わりは年月か現在）に限る。
     */
    // 空白は所有量指定子で受ける。空白を取り合う量指定子を並べると、空白を何百個も並べたセルで
    // 空白の分け方を総当たりし、解析が数分止まる（呼び出し側でも空白の連続を 1 つにまとめる）
    private static final Pattern MARKED_PERIOD_AND_NAME = Pattern.compile(
            "^[■□◆◇●【\\[]?\\s*+(?:(?:案件|プロジェクト|PJ|No\\.?)\\s*+)?(?:\\d{1,3}\\s*+)?(?:[】\\]]\\s*+)?[:：.]*+\\s*+"
                    + "(\\d{4}\\s*+[年/.\\-]\\s*+\\d{1,2}(?:\\s*+月)?\\s*+[~～〜\\-]\\s*+(?:現在|継続中|\\d{4}\\s*+[年/.\\-]\\s*+\\d{1,2}(?:\\s*+月)?)?)"
                    + "\\s++(\\S.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENV_HEADER = Pattern.compile("開発環境|使用技術|環境|言語|技術|ツール");
    private static final Pattern TEAM_ROLE_HEADER = Pattern.compile("規模|役割|体制|人数|役職|ポジション");
    private static final Pattern SECTION = Pattern.compile("【([^】]{1,20})】");
    private static final Pattern PHASE_SECTION = Pattern.compile("担当フェーズ|担当工程|工程|フェーズ|作業工程");
    private static final Pattern TECH_SECTION = Pattern.compile("言語|os|db|データベース|fw|フレームワーク|ツール|ミドルウェア|サーバ|クラウド|環境|ライブラリ|その他",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TEAM_SIZE = Pattern.compile("(?:全|総|計)?\\s*(?<!\\d)(\\d{1,4})\\s*(?:名|人)(?:\\s*(?:規模|体制))?");
    private static final Pattern NOTE = Pattern.compile("^[■□◆◇]");

    private ProjectBlockExtractor() {
    }

    /** {@code skipRows}（業務経歴の表として読んだ行）は見ない。 */
    static List<CareerTableExtractor.Table> extract(SheetGrid sheet, Set<Integer> skipRows, SkillNameNormalizer skills,
                                                    List<String> warnings, int firstIndex) {
        List<CareerTableExtractor.Table> tables = new ArrayList<>();
        int index = firstIndex;
        int r = 0;
        while (r < sheet.rowCount()) {
            Header header = skipRows.contains(r) ? null : header(sheet, r);
            if (header == null) {
                r++;
                continue;
            }
            int last = r;
            List<Integer> body = new ArrayList<>();
            for (int row = sheet.lastRow(r, header.col) + 1; row < sheet.rowCount(); row++) {
                if (skipRows.contains(row) || sheet.isRowBlank(row) || header(sheet, row) != null || isNote(sheet, row)) {
                    break;
                }
                body.add(row);
                last = row;
            }
            CareerPart part = read(sheet, r, header, body, skills, warnings, index);
            if (part != null) {
                tables.add(new CareerTableExtractor.Table(sheet, r, last, List.of(part)));
                index++;
            }
            r = last + 1;
        }
        return tables;
    }

    private record Header(int col, String period, String projectName, Map<Integer, String> columns) {
    }

    /** 「期間 ／ 案件名」で始まり、ほかのセルが短い見出しだけの行。 */
    private static Header header(SheetGrid sheet, int r) {
        Header result = null;
        Map<Integer, String> columns = new LinkedHashMap<>();
        int c = 0;
        while (c < sheet.colCount()) {
            int next = Math.max(c + 1, sheet.lastCol(r, c) + 1);
            if (!sheet.isOwner(r, c) || sheet.isBlank(r, c)) {
                c = next;
                continue;
            }
            String text = sheet.text(r, c).strip();
            if (result == null) {
                // 見出しは 1 行だけ。改行のあるセルは正規表現にかける前に除く
                if (text.contains("\n")) {
                    return null;
                }
                // 空白の連続を 1 つにまとめてから照合する（空白の多いセルで照合が膨らまないように）
                String normalized = ResumeText.nfkc(text).replaceAll("\\s+", " ").strip();
                Matcher m = PERIOD_AND_NAME.matcher(normalized);
                if (!m.matches()) {
                    m = MARKED_PERIOD_AND_NAME.matcher(normalized);
                    if (!m.matches()) {
                        return null;
                    }
                }
                JapaneseDateParser.Period period = JapaneseDateParser.parsePeriod(m.group(1));
                if (period.from() == null) {
                    return null;
                }
                result = new Header(c, m.group(1).strip(), m.group(2).strip(), columns);
            } else {
                String t = ResumeText.compact(text);
                if (t.length() > 12) {
                    return null;
                }
                columns.put(c, t);
            }
            c = next;
        }
        return result;
    }

    private static boolean isNote(SheetGrid sheet, int r) {
        for (String t : sheet.rowTexts(r)) {
            return NOTE.matcher(t.strip()).find();
        }
        return false;
    }

    private static CareerPart read(SheetGrid sheet, int headerRow, Header header, List<Integer> body,
                                   SkillNameNormalizer skills, List<String> warnings, int index) {
        List<String> content = new ArrayList<>();
        List<String> env = new ArrayList<>();
        List<String> teamRole = new ArrayList<>();
        Set<Integer> seen = new java.util.HashSet<>();
        for (int r : body) {
            int c = 0;
            while (c < sheet.colCount()) {
                int next = Math.max(c + 1, sheet.lastCol(r, c) + 1);
                if (!sheet.isOwner(r, c) || sheet.isBlank(r, c) || !seen.add(sheet.ownerKey(r, c))) {
                    c = next;
                    continue;
                }
                String text = sheet.text(r, c);
                String column = columnOf(header, c);
                if (column != null && TEAM_ROLE_HEADER.matcher(column).find()) {
                    teamRole.add(text);
                } else if (column != null && ENV_HEADER.matcher(column).find()) {
                    env.add(text);
                } else {
                    content.add(text);
                }
                c = next;
            }
        }
        String where = "業務経歴 " + index + " 件目（" + sheet.address(headerRow, header.col) + " 付近）";
        JapaneseDateParser.Period period = JapaneseDateParser.parsePeriod(header.period);
        CareerPart part = new CareerPart();
        String loc = sheet.location(headerRow, header.col);
        CareerTableExtractor.applyPeriod(part, period, header.period, loc, where, warnings);
        part.setProjectName(ResumeText.truncate(ResumeText.tidy(header.projectName).replace('\n', ' '), 100));

        // 内容の欄に【言語】【OS】などが混ざっている（列が分かれていない）こともある
        String contentText = ResumeText.tidy(String.join("\n", content));
        Map<String, String> sections = sections(contentText);
        List<String> techSources = new ArrayList<>();
        StringBuilder rest = new StringBuilder();
        String phases = null;
        if (sections.isEmpty()) {
            rest.append(contentText);
        } else {
            String lead = contentText.substring(0, Math.max(0, contentText.indexOf('【'))).strip();
            if (!lead.isEmpty()) {
                rest.append(lead).append('\n');
            }
            for (Map.Entry<String, String> s : sections.entrySet()) {
                String key = ResumeText.compact(s.getKey());
                if (phases == null && PHASE_SECTION.matcher(key).find()) {
                    // 説明の先頭の【担当工程】に移す
                    phases = String.join("、", splitPhases(s.getValue()));
                    continue;
                } else if (TECH_SECTION.matcher(key).matches()) {
                    techSources.add(s.getValue());
                    continue;
                } else if (TEAM_ROLE_HEADER.matcher(key).find()) {
                    // 【体制】15名（PL）
                    teamRole.add(s.getValue());
                }
                rest.append('【').append(s.getKey()).append("】\n").append(s.getValue()).append('\n');
            }
        }
        part.setPhases(com.ses.dto.skillsheet.CareerPhases.normalize(phases));
        StringBuilder description = new StringBuilder();
        if (phases != null && !phases.isEmpty()) {
            description.append("【担当工程】").append(phases).append('\n');
        }
        description.append(rest.toString().strip());
        part.setDescription(ResumeText.truncate(description.toString().strip(), 2000));

        for (String e : env) {
            Map<String, String> envSections = sections(ResumeText.tidy(e));
            if (envSections.isEmpty()) {
                techSources.add(e);
            } else {
                techSources.addAll(envSections.values());
            }
        }
        List<String> tech = techTokens(techSources, skills);
        if (tech.isEmpty()) {
            tech = skills.findMentions(contentText);
            if (!tech.isEmpty()) {
                part.note(FieldNote.inferred("techStack", null, loc, "使用技術の欄が無いため、業務内容の文中に出てくる技術名を拾いました"));
            }
        }
        part.setTechStack(tech.isEmpty() ? null : ResumeText.truncate(String.join(", ", tech), 500));

        String teamText = ResumeText.nfkc(String.join("\n", teamRole));
        Matcher team = TEAM_SIZE.matcher(teamText);
        if (team.find()) {
            part.setTeamSize(Integer.parseInt(team.group(1)));
            teamText = teamText.substring(0, team.start()) + " " + teamText.substring(team.end());
        }
        String role = teamText.replaceAll("[\\s　/／・、,()（）]+", " ").strip();
        if (!role.isEmpty() && role.length() <= 30) {
            part.setRole(role);
        }
        return part;
    }

    private static String columnOf(Header header, int c) {
        String found = null;
        for (Map.Entry<Integer, String> e : header.columns.entrySet()) {
            if (e.getKey() <= c) {
                found = e.getValue();
            }
        }
        return c < firstHeaderCol(header) ? null : found;
    }

    private static int firstHeaderCol(Header header) {
        return header.columns.isEmpty() ? Integer.MAX_VALUE : header.columns.keySet().iterator().next();
    }

    /** 「【見出し】本文【見出し】本文…」を見出しごとに分ける（見出しの前の文は含めない）。 */
    static Map<String, String> sections(String text) {
        Map<String, String> result = new LinkedHashMap<>();
        Matcher m = SECTION.matcher(text);
        String key = null;
        int start = -1;
        while (m.find()) {
            if (key != null) {
                result.merge(key, text.substring(start, m.start()).strip(), (a, b) -> a + "\n" + b);
            }
            key = m.group(1).strip();
            start = m.end();
        }
        if (key != null) {
            result.merge(key, text.substring(start).strip(), (a, b) -> a + "\n" + b);
        }
        return result;
    }

    private static List<String> splitPhases(String text) {
        Set<String> phases = new LinkedHashSet<>();
        for (String p : ResumeText.nfkc(text).split("[\\n、,，/／・;；]+|\\s{2,}")) {
            String t = p.strip();
            if (!t.isEmpty() && t.length() <= 30) {
                phases.add(t);
            }
        }
        return new ArrayList<>(phases);
    }

    /**
     * 使用技術の欄を語に分ける。改行・読点などで区切り、空白を含む語は辞書にそのままあれば 1 語（「Spring Boot」）、
     * 無ければ空白でも区切る（Word では「JAVA HTML CSS」のように空白で並べることが多い）。
     */
    static List<String> techTokens(List<String> values, SkillNameNormalizer skills) {
        Map<String, Boolean> tokens = new LinkedHashMap<>();
        for (String v : values) {
            for (String piece : splitTech(v, "[\\n,、/／;；|]+", skills)) {
                String t = piece.replaceAll("^(?:言語|OS|DB|FW|ツール|環境|その他)\\s*[:：]", "").replaceAll("\\s+", " ").strip();
                if (t.isEmpty()) {
                    continue;
                }
                // 長い語は辞書を引かない（括弧書きの多い長文で解決が膨らまないように。add 側の上限と同じ 60 文字）
                if (!t.contains(" ") || (t.length() <= 60 && skills.isKnownExactly(t))) {
                    add(tokens, t);
                    continue;
                }
                for (String word : t.split(" ")) {
                    add(tokens, word);
                }
            }
        }
        return new ArrayList<>(tokens.keySet());
    }

    /**
     * 使用技術の文字列を区切る。「PL/SQL」「TCP/IP」のように斜線を含む名前が辞書にあれば、その斜線では区切らない。
     */
    static List<String> splitTech(String value, String delimiters, SkillNameNormalizer skills) {
        // 「PL/SQL」のように斜線を含めて一つの技術名になるものは、斜線の両側の語を合わせて辞書と照らし、区切らない
        char[] chars = ResumeText.nfkc(value).replace('／', '/').toCharArray();
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] != '/' || skills == null) {
                continue;
            }
            int from = i;
            while (from > 0 && isWordChar(chars[from - 1])) {
                from--;
            }
            int to = i + 1;
            while (to < chars.length && isWordChar(chars[to])) {
                to++;
            }
            if (from < i && to > i + 1 && to - from <= 60 && skills.isKnownExactly(new String(chars, from, to - from))) {
                chars[i] = '\u0000';
            }
        }
        String protectedText = new String(chars);
        List<String> pieces = new ArrayList<>();
        for (String piece : protectedText.split(delimiters)) {
            pieces.add(piece.replace('\u0000', '/'));
        }
        return pieces;
    }

    private static boolean isWordChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '.' || ch == '#' || ch == '+';
    }

    private static void add(Map<String, Boolean> tokens, String t) {
        String s = t.replaceAll("^[・*※]+", "").strip();
        if (!s.isEmpty() && s.length() <= 60) {
            tokens.putIfAbsent(s, Boolean.TRUE);
        }
    }
}
