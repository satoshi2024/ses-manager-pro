package com.ses.controller.api;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.common.result.ApiResult;
import com.ses.dto.file.QuarantineRescanRequest;
import com.ses.dto.file.QuarantineRescanResult;
import com.ses.dto.file.QuarantineSummaryDto;
import com.ses.dto.file.QuarantineTargetsDto;
import com.ses.dto.file.QuarantinedFileDto;
import com.ses.service.FileQuarantineService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 隔離中の file の一覧と再検査の API（管理者だけ）。共通の {@code /api/files}（全 role が使う）とは root を分け、{@code SecurityConfig} の
 * 静的制限・action（{@code file-quarantine.*} は管理者だけ）・menu の3層で守る。
 */
@RestController
@RequestMapping("/api/file-quarantine")
@RequiredArgsConstructor
@PreAuthorize("hasRole('管理者')")
public class FileQuarantineApiController {

    private final FileQuarantineService fileQuarantineService;

    @GetMapping
    public ApiResult<IPage<QuarantinedFileDto>> list(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String fileKind) {
        return ApiResult.success(fileQuarantineService.page(current, size, status, fileKind));
    }

    @GetMapping("/summary")
    public ApiResult<QuarantineSummaryDto> summary() {
        return ApiResult.success(fileQuarantineService.summary());
    }

    /** 「全件の再検査」の対象（上限まで）。 */
    @GetMapping("/targets")
    public ApiResult<QuarantineTargetsDto> targets() {
        return ApiResult.success(fileQuarantineService.targets());
    }

    @PostMapping("/rescan")
    public ApiResult<List<QuarantineRescanResult>> rescan(@RequestBody QuarantineRescanRequest request) {
        return ApiResult.success(fileQuarantineService.rescan(request == null ? null : request.ids()));
    }
}
