package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.ai.CopilotQueryResult;
import com.ses.dto.ai.ResolvedCitationDto;
import com.ses.service.ai.copilot.CopilotFeatureGate;
import com.ses.service.ai.copilot.CopilotQueryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI経営コパイロット API（F2/A1: typed result + citation再認可）。
 */
@RestController
@RequestMapping("/api/copilot")
@RequiredArgsConstructor
public class CopilotApiController {

    private static final int MAX_QUESTION_LENGTH = 2000;

    private final CopilotQueryService copilotQueryService;
    private final CopilotFeatureGate featureGate;

    @PostMapping("/query")
    public ApiResult<CopilotQueryResult> query(@Valid @RequestBody CopilotQueryRequest request) {
        return ApiResult.success(copilotQueryService.query(request.question()));
    }

    @GetMapping("/citations")
    public ApiResult<ResolvedCitationDto> citation(@RequestParam("key") String citationKey) {
        featureGate.assertCitationAllowed();
        // citationはquery responseに束縛されたtyped parameters/contextなしでは再認可できない。
        // 直接keyだけを受ける旧endpointは常にrouteを返さず、存在・期間・法人を推測させない。
        return ApiResult.success(ResolvedCitationDto.unavailable(citationKey));
    }

    public record CopilotQueryRequest(
            @NotBlank(message = "error.ai.validation.questionRequired")
            @Size(max = MAX_QUESTION_LENGTH, message = "error.ai.validation.promptLength")
            String question
    ) {
    }

}
