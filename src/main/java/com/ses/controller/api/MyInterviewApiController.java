package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.interview.InterviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 要員本人: 自分が参加者の予定の日時・場所・URLだけ（社内/結果メモは返さない）。 */
@RestController
@RequestMapping("/api/my/interviews")
@RequiredArgsConstructor
@PreAuthorize("hasRole('要員')")
public class MyInterviewApiController {

    private final InterviewService interviewService;
    private final EngineerAccountLinkService linkService;

    @GetMapping
    public ApiResult<List<InterviewService.MyInterviewDto>> list() {
        Long engineerId = linkService.findEngineerIdByUserId(SecurityUtils.currentUserId());
        if (engineerId == null) throw BusinessException.of(403, "error.accessDenied");
        return ApiResult.success(interviewService.myInterviews(engineerId));
    }
}
