package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 案件メール取込・BP要員空き（取込）画面のブラウザQA（#554〜#560）の画面契約テスト。
 * 入力上限・選択肢・エラー表示・多言語化の配線が画面に残っていることを固定する。
 */
class MailIngestionReviewQaTest {

    @Test
    void 案件取込レビューはリモート可否を選択肢にし列長の上限とエラー表示を持つ_554() throws Exception {
        String html = read("templates/project-ingestion/review.html");
        assertThat(html)
                .contains("<select id=\"rv-remoteAllowed\"", "value=\"フル出社\"", "value=\"フルリモート\"",
                        "value=\"ハイブリッド\"", "id=\"rv-remoteHint\"")
                .doesNotContain("<input type=\"text\" id=\"rv-remoteAllowed\"")
                .contains("id=\"rv-name\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"200\"",
                        "id=\"rv-commercialFlow\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"50\"",
                        "id=\"rv-location\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"200\"");
        String js = read("static/js/modules/project-ingestion.js");
        assertThat(js)
                .contains("normalizeRemoteType", "projectIngestion.remoteHint.unmatched",
                        "error.projectIngestion.validation.nameTooLong", "validateReviewData(data)",
                        "xhrMessage(xhr")
                // アップロード・貼付の失敗はサーバーの理由（例: ファイルが空です）を捨てない
                .doesNotContain("error: function () { Toast.error('アップロードに失敗しました。'); }",
                        "error: function () { Toast.error('取込に失敗しました。'); }");
    }

    @Test
    void 案件取込レビューは単価人数期間を送信前に検査し0を未入力扱いにしない_555() throws Exception {
        String js = read("static/js/modules/project-ingestion.js");
        assertThat(js)
                .contains("numberOrNull('#rv-headCount')", "numberOrNull('#rv-minUnitPrice')",
                        "error.project.validation.unitPriceMinNegative", "error.project.validation.unitPriceRange",
                        "error.project.validation.requiredCountPositive", "error.project.validation.dateRange")
                .doesNotContain("parseInt($('#rv-headCount').val()) || null",
                        "parseFloat($('#rv-minUnitPrice').val()) || null");
    }

    @Test
    void 案件取込レビューは原本種別を表示名にし再解析文言を現行の解析に合わせる_556() throws Exception {
        String js = read("static/js/modules/project-ingestion.js");
        assertThat(js)
                .contains("sourceTypeLabel(job.sourceType)", "projectIngestion.source.paste",
                        "projectIngestion.source.eml", "projectIngestion.reparseConfirm")
                .doesNotContain("$('#rv-sourceType').text(job.sourceType)", "AIで再解析します");
        assertThat(read("templates/project-ingestion/review.html"))
                .doesNotContain("id=\"rv-sourceType\">PASTE<");
    }

    @Test
    void 案件取込の一覧とレビューは表示文言をメッセージキーで出す_557() throws Exception {
        assertThat(read("templates/project-ingestion/list.html"))
                .contains("#{mailIngestion.paste}", "#{mailIngestion.uploadEml}", "#{mailIngestion.col.sourceOrFile}",
                        "#{resumeIngestion.status.review}", "#{mailIngestion.pasteLabel}", "#{mailIngestion.startImport}")
                // ステータス絞込みの送信値（DB値）は変えない
                .contains("value=\"要確認\"", "value=\"確定済\"");
        assertThat(read("templates/project-ingestion/review.html"))
                .contains("#{projectIngestion.reviewTitle}", "#{projectIngestion.section.project}",
                        "#{projectIngestion.field.name}", "#{projectIngestion.field.selectCustomer}",
                        "#{mailIngestion.rawText}", "#{projectIngestion.saveReview}", "#{projectIngestion.confirm}");
        String js = read("static/js/modules/project-ingestion.js");
        assertThat(js)
                .contains("statusLabel(row.status)", "common.page.totalCount", "projectIngestion.action.projectDetail",
                        "mailIngestion.msg.draftSaved", "projectIngestion.msg.confirmText", "mailIngestion.skillName")
                .doesNotContain("${SES.escapeHtml(row.status)}", "全${total}件", "title: '確定'", "title: '却下'");
    }

    @Test
    void BP要員空きの編集と取込確定は列長の上限とエラー表示を持つ_558() throws Exception {
        assertThat(read("templates/bp-availability/list.html"))
                .contains("id=\"frm-initialName\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"50\"",
                        "id=\"frm-remarks\" class=\"form-control bg-dark border-secondary text-light\" rows=\"3\" maxlength=\"500\"");
        assertThat(read("templates/bp-availability-ingestion/review.html"))
                .contains("id=\"rv-initialName\" class=\"form-control bg-dark border-secondary text-light\" maxlength=\"50\"",
                        "id=\"rv-remarks\" class=\"form-control bg-dark border-secondary text-light\" rows=\"4\" maxlength=\"500\"");
        assertThat(read("static/js/modules/bp-availability.js"))
                .contains("error.bpAvailability.validation.initialNameTooLong", "bpaFieldError(data)", "xhrMessage(xhr");
        assertThat(read("static/js/modules/bp-availability-ingestion.js"))
                .contains("error.bpAvailability.validation.initialNameTooLong", "validateReviewData(data)", "xhrMessage(xhr");
    }

    @Test
    void BP要員空きの単価と経験年数は負数を送信前に止め0を未入力扱いにしない_559() throws Exception {
        assertThat(read("templates/bp-availability/list.html"))
                .contains("id=\"frm-unitPrice\" class=\"form-control bg-dark border-secondary text-light\" min=\"0\"",
                        "id=\"frm-experienceYears\" class=\"form-control bg-dark border-secondary text-light\" min=\"0\"");
        for (String path : new String[]{"static/js/modules/bp-availability.js",
                "static/js/modules/bp-availability-ingestion.js"}) {
            assertThat(read(path))
                    .contains("error.bpAvailability.validation.unitPriceNegative",
                            "error.bpAvailability.validation.experienceYearsNegative", "numberOrNull(")
                    .doesNotContain("parseInt($('#frm-unitPrice').val()) || null",
                            "parseFloat($('#rv-unitPrice').val()) || null");
        }
    }

    @Test
    void BP要員空きの一覧と取込画面は表示文言をメッセージキーで出し再解析文言を更新する_560() throws Exception {
        assertThat(read("templates/bp-availability/list.html"))
                .contains("#{menu.bpAvailability}", "#{bpAvailability.field.initialName}", "#{bpAvailability.modal.title}",
                        "#{bpAvailability.status.proposable}", "#{common.save}")
                // ステータス絞込みの送信値（DB値）は変えない
                .contains("value=\"未確認\"", "value=\"提案可能\"");
        assertThat(read("templates/bp-availability-ingestion/list.html"))
                .contains("#{bpAvailabilityIngestion.title}", "#{mailIngestion.paste}", "#{resumeIngestion.status.review}",
                        "#{mailIngestion.startImport}");
        assertThat(read("templates/bp-availability-ingestion/review.html"))
                .contains("#{bpAvailabilityIngestion.reviewTitle}", "#{bpAvailabilityIngestion.section.engineer}",
                        "#{bpAvailability.field.initialName}", "#{projectIngestion.confirm}");
        assertThat(read("static/js/modules/bp-availability.js"))
                .contains("statusLabel(row.status)", "common.page.totalCount", "bpAvailability.action.promote",
                        "bpAvailability.msg.deleteConfirm")
                .doesNotContain("${SES.escapeHtml(row.status)}", "全${total}件");
        assertThat(read("static/js/modules/bp-availability-ingestion.js"))
                .contains("statusLabel(row.status)", "projectIngestion.reparseConfirm",
                        "bpAvailabilityIngestion.msg.confirmText", "bpAvailabilityIngestion.hint.bpCompanyUnmatched")
                .doesNotContain("AIで再解析します", "全${total}件", "${SES.escapeHtml(row.status)}");
    }

    static String read(String relative) throws Exception {
        return Files.readString(Paths.get("src/main/resources", relative), StandardCharsets.UTF_8);
    }
}
