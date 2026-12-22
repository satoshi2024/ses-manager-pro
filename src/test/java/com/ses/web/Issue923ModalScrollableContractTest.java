package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #923: 背が高い登録モーダルは高さ768pxで保存・キャンセル（フッター）が画面の下に隠れる。
 * 対象5件（要員1295px・候補者753px・契約1777px・見積911px・新規提案828px）と同型
 * （modal-lg / modal-xl、または入力項目7件以上の通常サイズ）は
 * {@code modal-dialog-scrollable} にして本文だけスクロールし、フッターを常に見える所に置く。
 *
 * <p>実際の描画（フッターが画面内に残ること）は実ブラウザ確認に任せ、ここでは
 * テンプレート全走査で同型モーダルの付け忘れと、body/footer を {@code <form>} で包む
 * モーダル向けの共通CSS（form を縦フレックスにしないとフッターが切れる）を固定する。</p>
 */
class Issue923ModalScrollableContractTest {

    private static final Path TEMPLATES = Path.of("src/main/resources/templates");
    private static final Pattern DIALOG_CLASS = Pattern.compile("class=\"([^\"]*\\bmodal-dialog\\b[^\"]*)\"");
    private static final Pattern FIELD = Pattern.compile("<(?:input|select|textarea)\\b[^>]*>");
    /** 入力項目がこの件数以上の通常サイズモーダルは背が高い同型とみなす（新規提案7件で828px）。 */
    private static final int TALL_FIELD_COUNT = 7;

    @Test
    void 対象5件の登録モーダルは本文だけスクロールする() throws IOException {
        assertThat(dialogClassOf("engineer/list.html", "engineerModal")).contains("modal-dialog-scrollable");
        assertThat(dialogClassOf("candidate/list.html", "candidateModal")).contains("modal-dialog-scrollable");
        assertThat(dialogClassOf("contract/list.html", "contractModal")).contains("modal-dialog-scrollable");
        assertThat(dialogClassOf("quotation/list.html", "quotationModal")).contains("modal-dialog-scrollable");
        assertThat(dialogClassOf("proposal/kanban.html", "proposalModal")).contains("modal-dialog-scrollable");
    }

    @Test
    void 大きいモーダルと項目の多いモーダルはすべて本文だけスクロールする() throws IOException {
        List<String> violations = new ArrayList<>();
        int checked = 0;
        try (Stream<Path> files = Files.walk(TEMPLATES)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".html")).sorted().toList()) {
                String html = Files.readString(file, StandardCharsets.UTF_8);
                Matcher matcher = DIALOG_CLASS.matcher(html);
                List<int[]> spans = new ArrayList<>();
                List<String> classes = new ArrayList<>();
                while (matcher.find()) {
                    spans.add(new int[]{matcher.start(), matcher.end()});
                    classes.add(matcher.group(1));
                }
                for (int i = 0; i < classes.size(); i++) {
                    String cls = classes.get(i);
                    int end = i + 1 < spans.size() ? spans.get(i + 1)[0] : html.length();
                    String chunk = html.substring(spans.get(i)[1], end);
                    int script = chunk.indexOf("<script");
                    if (script >= 0) {
                        chunk = chunk.substring(0, script);
                    }
                    long fields = FIELD.matcher(chunk).results()
                            .filter(r -> !r.group().contains("type=\"hidden\"")).count();
                    boolean tall = cls.contains("modal-lg") || cls.contains("modal-xl")
                            || fields >= TALL_FIELD_COUNT;
                    if (!tall) {
                        continue;
                    }
                    checked++;
                    if (!cls.contains("modal-dialog-scrollable")) {
                        violations.add(TEMPLATES.relativize(file) + " [" + cls + "] fields=" + fields);
                    }
                }
            }
        }
        assertThat(checked).as("同型モーダルを読めていること").isGreaterThanOrEqualTo(50);
        assertThat(violations)
                .as("modal-lg/xl と入力項目7件以上のモーダルは modal-dialog-scrollable にすること（#923）")
                .isEmpty();
    }

    @Test
    void フォームで包むモーダルでもフッターが切れない共通CSSがある() throws IOException {
        String css = Files.readString(Path.of("src/main/resources/static/css/common.css"),
                StandardCharsets.UTF_8);
        assertThat(css).contains(".modal-content > form {", "flex-direction: column", "min-height: 0");
    }

    private String dialogClassOf(String template, String modalId) throws IOException {
        String html = Files.readString(TEMPLATES.resolve(template), StandardCharsets.UTF_8);
        int idAt = html.indexOf("id=\"" + modalId + "\"");
        assertThat(idAt).as(template + " #" + modalId).isGreaterThanOrEqualTo(0);
        Matcher matcher = DIALOG_CLASS.matcher(html.substring(idAt));
        assertThat(matcher.find()).as(template + " #" + modalId + " の modal-dialog").isTrue();
        return matcher.group(1);
    }
}
