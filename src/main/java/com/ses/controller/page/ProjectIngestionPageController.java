package com.ses.controller.page;

import com.ses.entity.ProjectIngestion;
import com.ses.service.ProjectIngestionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

/**
 * 案件メール取込 画面コントローラー。
 */
@Controller
@RequestMapping("/project-ingestion")
@RequiredArgsConstructor
public class ProjectIngestionPageController {

    private final ProjectIngestionService projectIngestionService;
    private final com.ses.config.AiConfig aiConfig;

    /** #724 AI-11: 外部AIの案件取込解析が許可されていない間は「自動解析なし（手入力）」を明示する。 */
    private void addManualOnlyNotice(Model model) {
        model.addAttribute("aiIngestManualOnly",
                !com.ses.service.ai.AiOrdinaryExternalSendPolicy.permits(
                        aiConfig, com.ses.service.ai.AiGatewayRequest.USE_INGEST_PROJECT));
    }

    @GetMapping
    public String list(Model model) {
        addManualOnlyNotice(model);
        return "project-ingestion/list";
    }

    @GetMapping("/review/{id}")
    public String review(@PathVariable Long id, Model model) {
        ProjectIngestion job = projectIngestionService.getForCurrentTenant(id);
        if (job == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "error.scope.notFound");
        }
        model.addAttribute("jobId", id);
        addManualOnlyNotice(model);
        return "project-ingestion/review";
    }
}
