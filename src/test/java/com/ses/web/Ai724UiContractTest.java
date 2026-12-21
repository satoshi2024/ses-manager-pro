package com.ses.web;

import com.ses.config.AiConfig;
import com.ses.controller.page.AiPageController;
import com.ses.controller.page.BpAvailabilityIngestionPageController;
import com.ses.controller.page.ProjectIngestionPageController;
import com.ses.controller.page.ProposalPageController;
import com.ses.service.BpAvailabilityIngestionService;
import com.ses.service.ProjectIngestionService;
import org.junit.jupiter.api.Test;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.ui.Model;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * #724 A組の画面契約: AI-02（下書きボタン）・AI-09（チャット入口と注意）・
 * AI-11（取込の自動解析なし明示）と、新規 messages キーの4言語 parity。
 */
class Ai724UiContractTest {

    private static AiConfig localConfig() {
        AiConfig config = new AiConfig();
        config.setEnabled(true);
        config.setProvider("rule");
        return config;
    }

    private static AiConfig externalConfig() {
        AiConfig config = localConfig();
        config.setProvider("gemini");
        config.getOrdinaryExternalSend().setEnabled(true);
        config.getOrdinaryExternalSend().setChat(true);
        config.getOrdinaryExternalSend().setProposalDraft(true);
        config.getOrdinaryExternalSend().setIngestProject(true);
        config.getOrdinaryExternalSend().setIngestBpAvailability(true);
        return config;
    }

    @Test
    void localProviderではチャット入口と下書きボタンを出さず取込は手入力と明示する() {
        Model matching = new ExtendedModelMap();
        new AiPageController(localConfig()).matching(matching);
        assertThat(matching.getAttribute("aiChatAvailable")).isEqualTo(false);
        assertThat(matching.getAttribute("aiMockMode")).isEqualTo(true);

        Model kanban = new ExtendedModelMap();
        new ProposalPageController(localConfig()).kanban(kanban);
        assertThat(kanban.getAttribute("aiProposalDraftAvailable")).isEqualTo(false);

        Model projectIngestion = new ExtendedModelMap();
        new ProjectIngestionPageController(mock(ProjectIngestionService.class), localConfig())
                .list(projectIngestion);
        assertThat(projectIngestion.getAttribute("aiIngestManualOnly")).isEqualTo(true);

        Model bpIngestion = new ExtendedModelMap();
        new BpAvailabilityIngestionPageController(mock(BpAvailabilityIngestionService.class), localConfig())
                .list(bpIngestion);
        assertThat(bpIngestion.getAttribute("aiIngestManualOnly")).isEqualTo(true);
    }

    @Test
    void 外部providerで用途許可があればチャットと下書きを出し取込の手入力明示は消える() {
        Model matching = new ExtendedModelMap();
        new AiPageController(externalConfig()).matching(matching);
        assertThat(matching.getAttribute("aiChatAvailable")).isEqualTo(true);

        Model kanban = new ExtendedModelMap();
        new ProposalPageController(externalConfig()).kanban(kanban);
        assertThat(kanban.getAttribute("aiProposalDraftAvailable")).isEqualTo(true);

        Model projectIngestion = new ExtendedModelMap();
        new ProjectIngestionPageController(mock(ProjectIngestionService.class), externalConfig())
                .list(projectIngestion);
        assertThat(projectIngestion.getAttribute("aiIngestManualOnly")).isEqualTo(false);

        Model bpIngestion = new ExtendedModelMap();
        new BpAvailabilityIngestionPageController(mock(BpAvailabilityIngestionService.class), externalConfig())
                .list(bpIngestion);
        assertThat(bpIngestion.getAttribute("aiIngestManualOnly")).isEqualTo(false);
    }

    @Test
    void テンプレートが表示条件と注意文を持つ() throws Exception {
        String kanban = read("templates/proposal/kanban.html");
        assertThat(kanban).contains("th:if=\"${aiProposalDraftAvailable}\"", "id=\"btn-ai-draft\"");

        String matching = read("templates/ai/matching.html");
        assertThat(matching).contains("id=\"matchingPanel\"", "id=\"runMatchingBtn\"",
                "th:if=\"${aiChatAvailable}\"", "#{ai.chat.piiNotice}");

        for (String template : List.of("templates/project-ingestion/list.html",
                "templates/project-ingestion/review.html",
                "templates/bp-availability-ingestion/list.html",
                "templates/bp-availability-ingestion/review.html")) {
            assertThat(read(template)).as(template)
                    .contains("th:if=\"${aiIngestManualOnly}\"", "#{ai.ingest.manualOnlyNotice}");
        }
    }

    @Test
    void 新規messagesキーは4言語に揃う() throws Exception {
        for (String file : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = read(file);
            for (String key : List.of("ai.chat.piiNotice", "ai.ingest.manualOnlyNotice",
                    "ai.matching.selectTarget", "proposal.aiMatchScore")) {
                assertThat(messages).as("%s の %s", file, key).contains("\n" + key + "=");
            }
        }
        // 氏名・会社名を書かない注意と、自動解析なし（手入力）の明示（日本語正本）。
        assertThat(read("messages.properties"))
                .contains("氏名・会社名・住所・連絡先を書かないでください")
                .contains("自動解析なし（手入力）")
                .contains("proposal.aiMatchScore=規則マッチスコア");
    }

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources", relative));
    }
}
