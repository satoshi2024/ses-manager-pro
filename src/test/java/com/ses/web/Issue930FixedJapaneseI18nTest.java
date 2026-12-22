package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #930: 固定日本語が英・韓・中の画面に残らないことの契約と守衛。
 *
 * <ul>
 *   <li>資産棚卸し画面（template / JS）は message key 経由で表示する。</li>
 *   <li>#930 で足した key は4言語すべてに実訳があり、ko / zh_CN に仮名・中黒・「要员」が残らない。</li>
 *   <li>守衛: 全 template の placeholder / title / aria-label / alt 属性に仮名を含む固定値があり、
 *       対応する {@code th:} 属性が無いものを検出する（natural template の既定値は
 *       {@code th:} 属性と併記すれば許す）。</li>
 * </ul>
 */
class Issue930FixedJapaneseI18nTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Pattern KANA = Pattern.compile("[\\u3040-\\u30ff]");
    private static final Pattern KANJI = Pattern.compile("[\\u4e00-\\u9fff]");
    /** 言語名そのものと、DBの実ロール値を例示する placeholder は翻訳対象外。 */
    private static final List<String> ALLOWED_FIXED_TEXT = List.of("日本語", "简体中文");
    private static final String ALLOWED_PLACEHOLDER = "{\"roles\":[\"管理者\",\"マネージャー\"]}";
    private static final Pattern HTML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]+>", Pattern.DOTALL);
    private static final List<String> TEXT_ATTRIBUTES = List.of("placeholder", "title", "aria-label", "alt");

    /** #930 で新規追加した代表 key（全件は MessageBundleConsistencyTest が key 集合を守る）。 */
    private static final List<String> NEW_KEYS = List.of(
            "asset.inventory.pageTitle", "asset.inventory.subtitle", "asset.inventory.startNew",
            "asset.inventory.history", "asset.inventory.col.code", "asset.inventory.detailTitle",
            "asset.inventory.completeButton", "asset.inventory.modal.namePlaceholder",
            "asset.inventory.checkModal.title", "asset.inventory.observedStatus.LOST",
            "asset.inventory.discrepancyOption.MATCH", "asset.inventory.msg.started",
            "asset.inventory.confirm.completeTitle", "asset.inventory.emptyHistory",
            "auditLog.table.confirmationSource", "auditLog.actorType.HUMAN",
            "engineer.lifecycle.empty", "cpp.document.previewTitle",
            "quotation.modal.paymentTermsPlaceholder", "quotation.modal.renewalNotePlaceholder",
            "quotation.modal.remoteNotePlaceholder", "error.processFailed",
            "salesOrder.msg.saveFailed", "invoice.msg.listFetchFailed",
            // 追記: 漢字だけの固定文言
            "projectDetail.opportunityId", "projectDetail.unitPriceMin",
            "projectDetail.unitPriceMax", "projectDetail.requiredCount",
            "projectDetail.period", "projectDetail.description",
            "auditLog.table.actorType", "engineer.salesRep.pastBadge",
            "engineer.salesRep.release");

    @Test
    void 資産棚卸し画面はmessage_keyで表示する() throws Exception {
        String template = read("templates/asset/inventory.html");
        assertThat(template).contains("#{asset.inventory.pageTitle}", "#{asset.inventory.subtitle}",
                "#{asset.inventory.startNew}", "#{asset.inventory.history}",
                "#{asset.inventory.checkModal.title}", "#{common.cancel}", "#{common.close}");
        String js = read("static/js/modules/asset-inventory.js");
        assertThat(js).contains("SES.i18n.t('asset.inventory.msg.started')",
                "SES.i18n.t('asset.inventory.confirm.completeTitle')",
                "SES.i18n.t('asset.inventory.emptyHistory')");
        // JS のコメント外に仮名の固定文言が無いこと。
        String code = js.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//.*", "");
        assertThat(KANA.matcher(code).find()).as("asset-inventory.js のコメント外の仮名").isFalse();
    }

    @Test
    void 指摘箇所がmessage_key参照になっている() throws Exception {
        assertThat(read("templates/audit-log/list.html")).contains("#{auditLog.table.confirmationSource}");
        assertThat(read("templates/project/detail.html")).contains("#{project.table.remote}",
                "#{project.commercialFlow}", "#{projectDetail.opportunityId}",
                "#{projectDetail.unitPriceMin}", "#{projectDetail.unitPriceMax}",
                "#{projectDetail.requiredCount}", "#{project.workLocation}",
                "#{projectDetail.period}", "#{projectDetail.description}", "#{project.remarks}");
        assertThat(read("static/js/modules/project-detail.js"))
                .contains("SES.i18n.e('priority', p.priority)");
        assertThat(read("templates/audit-log/list.html"))
                .contains("#{auditLog.table.actorType}", "#{common.export.csv}");
        assertThat(read("static/js/modules/engineer-detail.js"))
                .contains("SES.i18n.t('engineerSales.primary')",
                        "SES.i18n.t('engineer.salesRep.pastBadge')",
                        "SES.i18n.t('engineer.salesRep.release')");
        assertThat(read("templates/contract/detail.html")).contains("th:title=\"#{cpp.document.previewTitle}\"");
        String quotation = read("templates/quotation/list.html");
        assertThat(quotation).contains("#{quotation.modal.paymentTermsPlaceholder}",
                "#{quotation.modal.renewalNotePlaceholder}", "#{quotation.modal.remoteNotePlaceholder}");
        assertThat(read("static/js/modules/engineer-detail.js"))
                .contains("SES.i18n.t('engineer.lifecycle.empty')");
        // モーダルの閉じるボタンは th:aria-label で common.close を引く（固定 aria-label だけの箇所を残さない）。
        try (Stream<Path> stream = Files.walk(RESOURCES.resolve("templates"))) {
            for (Path template : stream.filter(p -> p.toString().endsWith(".html")).toList()) {
                String html = Files.readString(template, StandardCharsets.UTF_8);
                Matcher buttons = Pattern.compile("<button[^>]*aria-label=\"(?:閉じる|Close)\"[^>]*>").matcher(html);
                while (buttons.find()) {
                    assertThat(buttons.group()).as(template + " の閉じるボタン")
                            .containsAnyOf("th:aria-label=\"#{common.close}\"",
                                    "th:attr=\"aria-label=#{common.close}\"");
                }
            }
        }
    }

    @Test
    void 新規keyは4言語に実訳がありko_zhCNに日本語残留が無い() throws Exception {
        Properties ja = load("");
        for (String lang : List.of("_en", "_ko", "_zh_CN")) {
            Properties bundle = load(lang);
            for (String key : NEW_KEYS) {
                assertThat(bundle.getProperty(key)).as(lang + " " + key).isNotBlank();
                assertThat(bundle.getProperty(key)).as(lang + " " + key + " が日本語のコピー")
                        .isNotEqualTo(ja.getProperty(key));
                if (!lang.equals("_en")) {
                    assertThat(bundle.getProperty(key)).as(lang + " " + key)
                            .doesNotContain("・").doesNotContain("要员");
                    assertThat(KANA.matcher(bundle.getProperty(key)).find())
                            .as(lang + " " + key + " の仮名").isFalse();
                }
            }
        }
    }

    @Test
    void templateの表示属性にth属性の無い固定日本語が無い() throws Exception {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(RESOURCES.resolve("templates"))) {
            for (Path template : stream.filter(p -> p.toString().endsWith(".html")).toList()) {
                String html = HTML_COMMENT.matcher(Files.readString(template, StandardCharsets.UTF_8))
                        .replaceAll("");
                Matcher tags = TAG.matcher(html);
                while (tags.find()) {
                    String tag = tags.group();
                    for (String attribute : TEXT_ATTRIBUTES) {
                        Matcher value = Pattern.compile("(?<![\\w:-])" + attribute + "=\"([^\"]*)\"")
                                .matcher(tag);
                        if (!value.find() || (!KANA.matcher(value.group(1)).find()
                                && !KANJI.matcher(value.group(1)).find())
                                || value.group(1).equals(ALLOWED_PLACEHOLDER)) {
                            continue;
                        }
                        boolean keyed = tag.contains("th:" + attribute + "=")
                                || (tag.contains("th:attr=") && tag.substring(tag.indexOf("th:attr="))
                                        .contains(attribute + "="));
                        if (!keyed) {
                            violations.add(template + " " + attribute + "=\"" + value.group(1) + "\"");
                        }
                    }
                }
            }
        }
        assertThat(violations).as("th: 属性の無い固定日本語の表示属性").isEmpty();
    }

    @Test
    void templateの見出しラベル等に漢字だけの固定文言が無い() throws Exception {
        // 追記走査の再発防止: th/label/button/見出し/option/span/a の直接テキストに
        // 漢字（仮名の有無を問わない）があり th:text が無いものを検出する。
        // 表データ td/dd と選択肢のデータ値は対象外。
        Pattern element = Pattern.compile(
                "<(th|label|button|h[1-6]|option|span|a)([^>]*)>([^<]+)</\\1>");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(RESOURCES.resolve("templates"))) {
            for (Path template : stream.filter(p -> p.toString().endsWith(".html")).toList()) {
                String html = HTML_COMMENT.matcher(Files.readString(template, StandardCharsets.UTF_8))
                        .replaceAll("");
                Matcher elements = element.matcher(html);
                while (elements.find()) {
                    String text = elements.group(3).strip();
                    if (!KANJI.matcher(text).find() || ALLOWED_FIXED_TEXT.contains(text)
                            || elements.group(2).contains("th:text")
                            || elements.group(2).contains("th:utext")) {
                        continue;
                    }
                    violations.add(template + " <" + elements.group(1) + "> " + text);
                }
            }
        }
        assertThat(violations).as("th:text の無い漢字固定文言").isEmpty();
    }

    private static String read(String relative) throws Exception {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    private static Properties load(String suffix) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(
                RESOURCES.resolve("messages" + suffix + ".properties"), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
