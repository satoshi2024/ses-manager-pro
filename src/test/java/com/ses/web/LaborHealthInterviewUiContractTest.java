package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PR #1283 レビュー中8: 労働条件のJSON直書き・英字コードのprompt・
 * 参加者と健康管理の番号手入力を、フォームと選択式に置き換えたことの確認。
 * 集団分析はファイル登録と閲覧者指定を画面からできること。
 */
class LaborHealthInterviewUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative),
                StandardCharsets.UTF_8);
    }

    @Test
    void 労働条件はJSON直書きではなく全項目フォームと手当行で入力する() throws Exception {
        String js = read("static/js/modules/labor-condition.js");
        String html = read("templates/labor-condition/card.html");
        assertThat(js).doesNotContain("detailJson", "JSON.parse", "window.prompt");
        assertThat(html).doesNotContain("detailJson");
        // 前はJSONでしか入れられなかった項目がフォームにある。
        for (String field : List.of("probationFlag", "overtimeFlag", "deductionFlag",
                "salaryRaiseFlag", "bonusFlag", "retirementAllowanceFlag",
                "holidayPremiumRate", "dismissalGroundsDetail", "remarks")) {
            assertThat(js).as(field).contains("name: '" + field + "'");
        }
        assertThat(js).contains("lc-allowance-row", "addAllowance",
                "/api/autocomplete/legal-entities");
        assertThat(html).contains("lc-fields", "lc-allowances",
                "labor-condition-copy-modal", "lc-copy-reason");
    }

    @Test
    void 期限の判断と無期転換はpromptではなく選択モーダルで入力する() throws Exception {
        String js = read("static/js/modules/labor-contract-deadlines.js");
        String html = read("templates/labor-contract-deadlines/list.html");
        assertThat(js).doesNotContain("window.prompt", "toISOString");
        assertThat(html).contains("labor-deadline-modal", "ld-decision",
                "laborDeadline.decision.RENEW", "ld-applied-date");
    }

    @Test
    void 面談参加者は番号ではなく種別と氏名で選ぶ() throws Exception {
        String js = read("static/js/modules/interview.js");
        String html = read("templates/interview/list.html");
        assertThat(html).doesNotContain("USER:1", "CUSTOMER_CONTACT:3");
        assertThat(js).contains("/api/autocomplete/assignable-users",
                "/api/autocomplete/engineer-options",
                "/api/autocomplete/candidate-options",
                "/api/autocomplete/customer-contact-options",
                "iv-participant-type", "iv-participant-person");
    }

    @Test
    void 健康管理の対象者と事業場は選択式で集団分析は画面から登録できる() throws Exception {
        String js = read("static/js/modules/health.js");
        assertThat(js).doesNotContain("field('wkEngineerId'", "field('wkUserId'",
                "field('wkWorkplaceId'", "field('planWorkplaceId'",
                "field('rdWorkplaceId'");
        assertThat(js).contains("selectField('wkEngineerId'",
                "/api/autocomplete/engineer-options",
                "/api/autocomplete/assignable-users",
                "data-group-doc", "data-group-viewer", "gaFile",
                "/document", "/viewers", "improvementNote");
    }

    /** レイアウトの断片の外に置いた要素は描画されないため、入力窓は本文の中に置く。 */
    @org.junit.jupiter.api.Test
    void 入力窓はレイアウトの断片の中にある() throws Exception {
        java.util.regex.Pattern tag = java.util.regex.Pattern.compile(
                "<!--.*?-->|<(/?)(div|th:block)\\b((?:[^>\"']|\"[^\"]*\"|'[^']*')*?)(/?)>",
                java.util.regex.Pattern.DOTALL);
        for (String page : new String[]{"labor-contract-deadlines/list.html", "interview/list.html"}) {
            String html = java.nio.file.Files.readString(
                    java.nio.file.Path.of("src/main/resources/templates", page));
            java.util.Deque<Boolean> stack = new java.util.ArrayDeque<>();
            java.util.regex.Matcher m = tag.matcher(html);
            while (m.find()) {
                if (m.group(2) == null) {
                    continue;
                }
                if (!m.group(1).isEmpty()) {
                    stack.pop();
                } else if (m.group(4).isEmpty()) {
                    String attributes = m.group(3);
                    if (attributes.contains("class=\"modal ")) {
                        org.assertj.core.api.Assertions.assertThat(stack).as(page + attributes).contains(true);
                    }
                    stack.push(attributes.contains("layout:fragment"));
                }
            }
        }
    }

    /** 結合テストR6の健康画面20件（#1327ほか）の画面側の回帰。 */
    @Test
    void 健康画面の判定と日時と件数と項目切替() throws Exception {
        String health = read("static/js/modules/health.js");
        String profile = read("static/js/modules/health-profile.js");
        String groups = read("static/js/modules/user-permission-groups.js");
        // #1327: SweetAlert2の前にBootstrapの窓を閉じ、focus trapに理由入力を奪わせない。
        assertThat(groups).contains("modal().hide();", "stressOperatorReason");
        // #1334: ストレス・特定業務も理由と実施が望ましいを出す。
        assertThat(health).contains("v.stressReason", "v.stressRecommended", "v.specificReason");
        // #1337: 閲覧日時・面接予定日時を画面の形にする。
        assertThat(profile).contains("dateTime(log.createdAt)", "dateTime(i.scheduledAt)");
        // #1344・#1374: 作成件数・取込件数と、CSVの見本・確認画面。
        assertThat(health).contains("health.plan.created", "health.csv.imported",
                "health.csv.headerSample", "/api/health-checks/import-csv/preview",
                "preview.alreadyPlannedWorkerIds");
        // #1355: 雇入れ時は入社日と理由を出す。
        assertThat(health).contains("HIRE_RECENT", "HIRE_NOT_RECENT", "v.worker.hireDate");
        // #1356・#1357・#1358・#1359: 項目名の翻訳、受診日での切替、雇入れ時の省略不可、意見期限。
        assertThat(health).contains("health.item.", "/api/health-checks/item-defs",
                "$('#ckTaken').on('change'", "c.checkupType === 'HIRE'",
                "health.field.opinionDueDate", "c.opinionDueDate");
        // #1362: 未入力に戻した項目も含めて全部送る（filterで落とさない）。
        assertThat(health).contains("var items = enteredItems();")
                .doesNotContain("filter(function (item) { return item.resultStatus; })");
        // #1379: PDFでない・大きすぎるファイルを理由つきで止める。
        assertThat(health).contains("pdfProblem", "health.document.tooLarge");
        assertThat(profile).contains("health.document.tooLarge");
    }

    /**
     * PR #1424 第3回レビュー低1・低2: 終わった日の欄は終了した回だけに出し
     * （終了前に入れた日付が黙って捨てられない）、長さ上限のある欄には
     * サーバーと同じ maxlength を付ける。
     */
    @Test
    void 終わった日は終了後だけ直せて長さ上限のある欄にはmaxlengthがある() throws Exception {
        String health = read("static/js/modules/health.js");
        // 低1: 終了した回だけに欄を出し、欄が無いときは finishedDate を送らない値にする。
        assertThat(health).contains("r.status === 'FINISHED'",
                "field('edFinishedDate'",
                "document.getElementById('edFinishedDate') ? val('edFinishedDate') : null");
        // 低2: 委託先などサーバー上限のある欄（新規・編集とも）。
        assertThat(health).contains(
                "field('rdVendor', t('health.field.vendor'), 'text', '', 300)",
                "field('edVendor', t('health.field.vendor'), 'text', r.vendorName, 300)",
                "field('rdQualification', t('health.field.qualification'), 'text', '', 100)",
                "field('edQualification', t('health.field.qualification'), 'text', r.implementerQualification, 100)",
                "field('wpName', t('health.field.name'), 'text', '', 200)",
                "field('gaName', t('health.field.groupName'), 'text', '', 300)",
                "id=\"ckOpinion\" maxlength=\"10000\"",
                "id=\"ivMeasure\" maxlength=\"10000\"");
        // 低2: 労働条件ひな型の全欄。
        String templates = read("templates/labor-contract-deadlines/list.html");
        assertThat(templates).contains(
                "id=\"lt-name\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"200\"",
                "id=\"lt-wageClosingDay\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"50\"",
                "id=\"lt-wagePaymentDay\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"50\"",
                "id=\"lt-wagePaymentMethod\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"500\"",
                "id=\"lt-holidaysDetail\" rows=\"2\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"10000\"",
                "id=\"lt-employmentInsuranceDetail\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"10000\"");
    }

    /** 結合テストR6の面接指導画面（#1404・#1405・#1413・#1414）の回帰。 */
    @Test
    void 面接指導の対象月と超過分と期限と申出入口が出る() throws Exception {
        String health = read("static/js/modules/health.js");
        String profile = read("static/js/modules/health-profile.js");
        // #1404: 本人・担当者の一覧と詳細に対象月と80時間を超える分を出す。
        assertThat(profile).contains("i.targetMonth", "duration(i.excessMinutes)",
                "health.field.month", "health.field.excessMinutes");
        assertThat(health).contains("i.targetMonth", "duration(i.excessMinutes)");
        // #1405: 候補と登録済み記録の100時間超が分かる。
        assertThat(health).contains("c.mandatory", "i.mandatoryFlag", "health.interview.mandatory");
        // #1414: 実施期限と意見を聴く期限を一覧と詳細に出す。
        assertThat(health).contains("v.implementDueDate", "v.opinionDueDate",
                "health.field.implementDueDate", "health.field.opinionDueDate");
        // #1413: 知らされていない人も長時間労働で申し出られる入口がある。
        assertThat(profile).contains("requestLongHoursInterview",
                "health.profile.requestLongHoursInterview", "triggerType: 'LONG_HOURS'");
    }
}
