package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1560: 案件詳細に出る期間・勤務地・優先度・案件概要・備考を、
 * 登録・編集モーダルで入力し、編集時に読み戻して保存できること。
 */
class Issue1560ProjectDetailFieldsUiContractTest {

    @Test
    void modalHasInputsAndJsRoundTripsThem() throws Exception {
        String html = new ClassPathResource("templates/project/list.html")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(html)
                .contains("id=\"proj-startDate\"").contains("id=\"proj-endDate\"")
                .contains("id=\"proj-workLocation\"").contains("id=\"proj-priority\"")
                .contains("id=\"proj-description\"").contains("id=\"proj-remarks\"")
                // 優先度は DTO／DB の ENUM と同じ値だけを選ばせる
                .contains("value=\"通常\"").contains("value=\"急募\"").contains("value=\"高利益\"");

        String js = new ClassPathResource("static/js/modules/project.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(js)
                // 編集時に既存値を読み戻す
                .contains("$('#proj-startDate').val(proj.startDate || '')")
                .contains("$('#proj-endDate').val(proj.endDate || '')")
                .contains("$('#proj-workLocation').val(proj.workLocation || '')")
                .contains("$('#proj-priority').val(proj.priority || '')")
                .contains("$('#proj-description').val(proj.description || '')")
                .contains("$('#proj-remarks').val(proj.remarks || '')")
                // 保存時は空欄を明示 null で送り、消した項目を NULL に戻す
                .contains("startDate: startDateVal || null")
                .contains("endDate: endDateVal || null")
                .contains("workLocation: $('#proj-workLocation').val().trim() || null")
                .contains("priority: $('#proj-priority').val() || null")
                .contains("description: $('#proj-description').val().trim() || null")
                .contains("remarks: $('#proj-remarks').val().trim() || null");
    }
}
