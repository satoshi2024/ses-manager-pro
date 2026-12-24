package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1236・#1237（結合テスト R5 IT31）の表示契約。
 * 実ブラウザ確認の代わりにはならないが、直した箇所が戻らないことを静的に守る。
 */
class Issue1236_1237UiContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path));
    }

    @Test
    void contractEditKeepsCurrentEngineerEvenWhenResigned() throws Exception {
        String js = read("src/main/resources/static/js/modules/contract.js");
        // 現在の要員が選択肢に無いときだけ印つきで足し、退社済みはその旨を表示する。
        assertTrue(js.contains("option[data-current-only]"));
        assertTrue(js.contains("contract.engineer.resignedOption"));
        assertTrue(js.contains("c.engineerResigned"));
        // 新規登録へ持ち越さない（退社済みを新規契約で選べるようにしない）。
        int openNew = js.indexOf("function openNewContract()");
        int openEdit = js.indexOf("function openEditContract(");
        assertTrue(openNew >= 0 && openEdit > openNew);
        assertTrue(js.substring(openNew, openEdit).contains("data-current-only"));
    }

    @Test
    void workplaceModalTitleSwitchesBetweenAddAndEdit() throws Exception {
        String html = read("src/main/resources/templates/customer/detail.html");
        assertTrue(html.contains("id=\"workplaceModalTitle\""));
        assertTrue(html.contains("id=\"workplaceUnitModalTitle\""));
        String js = read("src/main/resources/static/js/modules/customer-detail.js");
        assertTrue(js.contains("$('#workplaceModalTitle').text(SES.i18n.t(w ? 'workplace.edit' : 'workplace.add'))"));
        assertTrue(js.contains("$('#workplaceUnitModalTitle').text(SES.i18n.t(u ? 'workplace.unit.edit' : 'workplace.unit.add'))"));
    }

    @Test
    void engineerDetailLifecycleDetailButtonDoesNotWrap() throws Exception {
        String js = read("src/main/resources/static/js/modules/engineer-detail.js");
        assertTrue(js.contains("btn btn-sm btn-outline-light py-0 px-2 text-nowrap flex-shrink-0 ms-2"));
    }

    @Test
    void acceptanceActionButtonsHaveGapAndDoNotWrap() throws Exception {
        String js = read("src/main/resources/static/js/modules/acceptance.js");
        assertTrue(js.contains("<div class=\"d-flex flex-wrap gap-1\">${actionButtons(r)}</div>"));
        assertTrue(js.contains("btn btn-sm text-nowrap btn-outline-primary btn-doc-upload"));
        assertTrue(js.contains("btn btn-sm text-nowrap btn-outline-danger btn-cancel-approval"));
    }

    @Test
    void dispatchReportAndMarginButtonsDoNotWrap() throws Exception {
        String html = read("src/main/resources/templates/dispatch-management/list.html");
        assertTrue(html.contains("class=\"col-md-3 d-flex flex-wrap gap-2\""));
        assertTrue(html.contains("class=\"col-md-5 d-flex flex-wrap gap-2\""));
        assertTrue(html.contains("btn btn-outline-primary text-nowrap\" onclick=\"DispatchMargin.calculate()\""));
        assertTrue(html.contains("btn btn-outline-primary text-nowrap\" onclick=\"DispatchReport.load()\""));
        assertTrue(html.contains("btn btn-outline-secondary text-nowrap\" onclick=\"DispatchReport.saveDraft()\""));
        assertTrue(html.contains("shadow-sm text-nowrap\" id=\"dm-confirm-btn\""));
        assertTrue(html.contains("shadow-sm text-nowrap\" id=\"dr-confirm-btn\""));
    }

    @Test
    void engineerListInitialsShrinkInsteadOfWrapping() throws Exception {
        String js = read("src/main/resources/static/js/modules/engineer.js");
        assertTrue(js.contains("white-space: nowrap;"));
        assertTrue(js.contains("initialFontSize"));
        assertTrue(js.contains("style=\"${initialStyle}\""));
    }
}
