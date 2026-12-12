package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #280: 案件編集時はモーダル見出し・ボタン・トーストを編集用文言にする。 */
class Issue280ProjectEditModalUiContractTest {
    @Test
    void editProjectSwitchesModalLabelsAndToast() throws Exception {
        String js = new ClassPathResource("static/js/modules/project.js").getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("setProjectModalMode(true)")
                .contains("setProjectModalMode(false)")
                .contains("'project.edit'")
                .contains("'common.update'")
                .contains("id ? 'success.update' : 'js.project.success.save'");
        String html = new ClassPathResource("templates/project/list.html").getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"project-modal-title-text\"")
                .contains("id=\"project-save-button-text\"")
                .contains("onclick=\"openNewProject()\"")
                .contains("project.modal.title")
                .contains("common.register");
    }
}
