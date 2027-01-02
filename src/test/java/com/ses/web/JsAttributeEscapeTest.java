package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 画面の JS が組み立てる HTML の属性に、エスケープしていない項目（{@code x.y}）が入っていないことを確かめる。
 * テンプレートリテラル（{@code attr="${x.y}"}）と文字列の連結（{@code attr="' + x.y + '"}）の両方を見る。
 *
 * <p>自由入力の値を属性へそのまま入れると、二重引用符で属性を閉じて要素を足せる（格納型 XSS）。
 * ID・版・ページ番号と、{@link #ALLOWED} に挙げた「サーバーの型か検査で形が決まる値・画面の定数」だけを許す。</p>
 *
 * <p>見ないもの: いったん変数に入れた値（{@code attr="${label}"}）、配列の要素（{@code o[0]}）、
 * {@code onclick} の中の JS の文字列（HTML のエスケープは復号されるため、そこでは守りにならない）。</p>
 */
class JsAttributeEscapeTest {

    private static final Path JS_ROOT = Path.of("src/main/resources/static/js");

    /** 名前だけで、数値の ID・版・ページ番号と分かる項目。 */
    private static final Pattern SAFE_FIELD = Pattern.compile("(?:id|\\w+Id|version|current|pages|length|total)");

    /**
     * エスケープしなくてよい値。「ファイル: 式」。自由入力の文字列は足さず、escapeHtml を通すこと。
     */
    private static final Set<String> ALLOWED = Set.of(
            // 画面の JS にある定数・一覧・関数名（値で引くだけのものを含む）
            "common.js: meta.color",
            "common.js: meta.icon",
            "modules/bp-availability-ingestion.js: callback.name",
            "modules/bp-availability.js: callback.name",
            "modules/project-ingestion.js: callback.name",
            "modules/resume-ingestion.js: callback.name",
            "modules/compliance-gate.js: k.kind",
            "modules/compliance-gate.js: k.required",
            "modules/contract-compliance.js: f.value",
            "modules/contract-compliance.js: statusMeta.cls",
            "modules/contract-renewal-calendar.js: meta.badgeClass",
            "modules/file-quarantine.js: status.style",
            "modules/interview.js: type.value",
            "modules/labor-condition.js: f.name",
            "modules/lifecycle.js: s.class",
            "modules/lifecycle.js: t.class",
            "modules/my-lifecycle.js: s.class",
            "modules/my-lifecycle.js: t.class",
            "modules/my-profile.js: p.code",
            "modules/sales-order.js: meta.cls",
            "modules/bp-company.js: b.approvalStatus",
            "modules/candidate.js: c.currentStage",
            "modules/compliance-gate.js: m.status",
            "modules/compliance-gate.js: r.status",
            "modules/document.js: row.status",
            "modules/privacy-policies.js: row.registrationStatus",
            // サーバーの型が数値・真偽値・日付
            "modules/ai-matching.js: match.score",
            "modules/project.js: match.score",
            "modules/compliance-gate.js: t.enabled",
            "modules/contract.js: c.endDate",
            "modules/document.js: v.versionNo",
            "modules/gl-etax-details.js: c.maxLength",
            "modules/gl-etax-details.js: c.no",
            "modules/gl-etax.js: r.level",
            "modules/gl-fixed-assets.js: it.depreciationAmount",
            "modules/gl-fixed-assets.js: it.openingBookValue",
            "modules/invoice.js: bp.layerOrder",
            "modules/invoice.js: inv.effectiveTotal",
            "modules/resume-ingestion.js: career.periodFrom",
            "modules/resume-ingestion.js: career.periodTo",
            "modules/resume-ingestion.js: career.teamSize",
            "modules/resume-ingestion.js: s.experienceYears",
            "modules/sales-order.js: line.overUnitPrice",
            "modules/sales-order.js: line.periodFrom",
            "modules/sales-order.js: line.periodTo",
            "modules/sales-order.js: line.settlementMax",
            "modules/sales-order.js: line.settlementMin",
            "modules/sales-order.js: line.underUnitPrice",
            "modules/sales-order.js: line.unitPrice",
            "modules/staffing-scenario.js: a.allocationPercent",
            "modules/staffing-scenario.js: a.endDate",
            "modules/staffing-scenario.js: a.startDate",
            "modules/todo.js: t.dueDate",
            "modules/user.js: user.selfAccount",
            "modules/user.js: user.status",
            "modules/work-record.js: item.actualHours",
            // サーバーが決める区分・年月・コード・ハッシュ（利用者は自由に書けない）
            "modules/acceptance.js: r.workMonth",
            "modules/asset-inventory.js: r.status",
            "modules/contract-price-revision.js: h.applyFromMonth",
            "modules/contract.js: c.status",
            "modules/dispatch-report.js: deadline.reportKind",
            "modules/document.js: v.sha256",
            "modules/gl-bank-statements.js: c.type",
            "modules/gl-closing.js: m.workMonth",
            "modules/gl-etax-details.js: c.type",
            "modules/gl-etax-details.js: f.code",
            "modules/gl-etax-details.js: s.code",
            "modules/profile-calendar.js: r.provider",
            "modules/staffing-heatmap.js: cell.month",
            "modules/todo.js: t.priority"
    );

    private static final Pattern TEMPLATE_ATTRIBUTE = Pattern.compile("(?<![\\w:\\[-])[\\w:-]+=\"");
    private static final Pattern CONCAT_ATTRIBUTE =
            Pattern.compile("(?<![\\w:\\[-])[\\w:-]+=\"(?:[^\"'\\\\\\n<>]|\\\\.)*'\\s*\\+");
    private static final Pattern STRING_LITERAL = Pattern.compile("'(?:[^'\\\\\\n]|\\\\.)*'|\"(?:[^\"\\\\\\n]|\\\\.)*\"");
    private static final Pattern SAFE_CALL = Pattern.compile(
            "(?<![\\w$])(?:[\\w$]+\\.)*(?:escapeHtml|escapeAttr|esc|encodeURIComponent|Number|parseInt)\\(");
    private static final Pattern MESSAGE_CALL =
            Pattern.compile("(?<![\\w$.])(?:SES\\.i18n\\.)?tt?\\(\\s*''(?:\\s*,\\s*'')*\\s*\\)");
    private static final Pattern TERNARY_CONDITION = Pattern.compile("[^?:,(]*(?<!\\?)\\?(?![.?])");
    private static final Pattern MEMBER = Pattern.compile("(?<![\\w$.])[A-Za-z_$][\\w$]*(?:\\??\\.[\\w$]+)+(?![\\w$]|\\s*\\()");

    @Test
    void 属性に入れる項目はエスケープするか許可した値だけにする() throws IOException {
        Set<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(JS_ROOT)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".js")).sorted().toList()) {
                String name = JS_ROOT.relativize(file).toString().replace('\\', '/');
                for (String member : unescapedMembers(Files.readString(file, StandardCharsets.UTF_8))) {
                    found.add(name + ": " + member);
                }
            }
        }
        assertThat(found).as("エスケープせずに属性へ入れている項目（escapeHtml を通すか、属性に入れず id で引く）")
                .isSubsetOf(ALLOWED);
        assertThat(ALLOWED).as("もう使っていない許可は消す").isSubsetOf(found);
    }

    @Test
    void エスケープの漏れをどの書き方でも見つける() {
        // 直す前の資産棚卸しの形（入れ子のテンプレートの中の属性）
        assertThat(unescapedMembers("`<td>${done ? '' : `<button data-obs-loc=\"${it.observedLocation || ''}\" "
                + "data-reason=\"${escapeHtml(it.reason || '')}\">`}</td>`")).containsExactly("it.observedLocation");
        assertThat(unescapedMembers("`<a title=\"${r.name ? r.name : '-'}\">`")).containsExactly("r.name");
        assertThat(unescapedMembers("`<a title=\"${esc(r.code) + r.name}\">`")).containsExactly("r.name");
        assertThat(unescapedMembers("`<a title=\"${r.name.trim()}\">`")).containsExactly("r.name");
        assertThat(unescapedMembers("'<a title=\"' + r.name + '\">'")).containsExactly("r.name");
        assertThat(unescapedMembers("'<a title=\"' + esc(r.code) + ' ' + r.name + '\">'")).containsExactly("r.name");
        assertThat(unescapedMembers("'<a href=\"/x/' + r.path + '\">'")).containsExactly("r.path");
    }

    @Test
    void エスケープ済みの値とIDは見つけない() {
        assertThat(unescapedMembers("`<a data-id=\"${r.id}\" title=\"${r.name ? SES.escapeHtml(r.name) : ''}\" "
                + "aria-label=\"${SES.i18n.t('common.edit', '編集')}\" class=\"${r.status === 'A' ? 'x' : 'y'}\">${r.name}</a>`"))
                .isEmpty();
        assertThat(unescapedMembers("'<a title=\"' + esc(r.name) + '\" data-id=\"' + r.id + '\">' + r.name + '</a>'")).isEmpty();
        // jQuery のセレクタは HTML ではない
        assertThat(unescapedMembers("$('[data-code=\"' + r.code + '\"]')")).isEmpty();
    }

    private static List<String> unescapedMembers(String js) {
        List<String> members = new ArrayList<>();
        Matcher template = TEMPLATE_ATTRIBUTE.matcher(js);
        while (template.find()) {
            int i = template.end();
            while (i < js.length() && "\"\n`".indexOf(js.charAt(i)) < 0) {
                if (js.startsWith("${", i)) {
                    int end = skipExpression(js, i + 2, false);
                    collect(js.substring(i + 2, end), members);
                    i = end;
                }
                i++;
            }
        }
        Matcher concat = CONCAT_ATTRIBUTE.matcher(js);
        while (concat.find()) {
            int i = concat.end();
            while (i < js.length()) {
                int end = skipExpression(js, i, true);
                String part = js.substring(i, end).strip();
                // 属性を閉じる二重引用符を含む文字列まで来たら、この属性は終わり
                if (part.startsWith("'") && part.contains("\"")) {
                    break;
                }
                collect(part, members);
                if (end >= js.length() || js.charAt(end) != '+') {
                    break;
                }
                i = end + 1;
            }
        }
        return members;
    }

    private static void collect(String expression, List<String> members) {
        String rest = STRING_LITERAL.matcher(expression).replaceAll("''");
        for (Matcher call = SAFE_CALL.matcher(rest); call.find(); call = SAFE_CALL.matcher(rest)) {
            int end = Math.min(skipExpression(rest, call.end(), false) + 1, rest.length());
            rest = rest.substring(0, call.start()) + "0" + rest.substring(end);
        }
        rest = MESSAGE_CALL.matcher(rest).replaceAll("0");
        rest = TERNARY_CONDITION.matcher(rest).replaceAll(" ");
        Matcher member = MEMBER.matcher(rest);
        while (member.find()) {
            String path = member.group();
            if (!SAFE_FIELD.matcher(path.substring(path.lastIndexOf('.') + 1)).matches()) {
                members.add(path);
            }
        }
    }

    /** 式の終わり（対応する閉じ括弧、または連結の区切り）の位置。文字列と入れ子のテンプレートは読み飛ばす。 */
    private static int skipExpression(String js, int from, boolean stopAtPlus) {
        int depth = 0;
        int i = from;
        while (i < js.length()) {
            char c = js.charAt(i);
            if (c == '\'' || c == '"') {
                i++;
                while (i < js.length() && js.charAt(i) != c && js.charAt(i) != '\n') {
                    i += js.charAt(i) == '\\' ? 2 : 1;
                }
            } else if (c == '`') {
                i = skipTemplate(js, i + 1);
            } else if (c == '(' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']') {
                if (depth-- == 0) {
                    return i;
                }
            } else if (stopAtPlus && depth == 0 && (c == '+' || c == ';')) {
                return i;
            }
            i++;
        }
        return js.length();
    }

    private static int skipTemplate(String js, int from) {
        int i = from;
        while (i < js.length() && js.charAt(i) != '`') {
            if (js.charAt(i) == '\\') {
                i++;
            } else if (js.startsWith("${", i)) {
                i = skipExpression(js, i + 2, false);
            }
            i++;
        }
        return i;
    }
}
