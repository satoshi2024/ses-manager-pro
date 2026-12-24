package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.dto.bpavailability.ReviewedBpAvailabilityDto;
import com.ses.entity.BpAvailabilityIngestion;
import com.ses.service.BpAvailabilityIngestionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 外部要員在庫メール取込 API コントローラー。
 */
@RestController
@RequestMapping("/api/bp-availability-ingestions")
@RequiredArgsConstructor
public class BpAvailabilityIngestionApiController {

    private final BpAvailabilityIngestionService bpAvailabilityIngestionService;
    private final org.springframework.context.MessageSource messageSource;

    /**
     * ジョブ一覧を取得する。
     */
    @GetMapping
    public ApiResult<Page<BpAvailabilityIngestion>> list(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) String status) {
        Page<BpAvailabilityIngestion> page = PageUtils.safePage(current, size);
        Page<BpAvailabilityIngestion> result = bpAvailabilityIngestionService.pageForCurrentTenant(page, status);
        result.getRecords().forEach(this::resolveErrorMessage);
        return ApiResult.success(result);
    }

    /**
     * emlファイルをアップロードし、取込ジョブを作成する。
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResult<BpAvailabilityIngestion> upload(@RequestParam("file") MultipartFile file) {
        return ApiResult.success(resolveErrorMessage(bpAvailabilityIngestionService.createJob(file)));
    }

    /**
     * テキストをペーストし、取込ジョブを作成する。
     */
    @PostMapping("/paste")
    public ApiResult<BpAvailabilityIngestion> paste(@RequestBody Map<String, String> body) {
        String text = body == null ? null : body.get("text");
        if (text == null || text.isBlank()) {
            // 空本文で取込行を作らない（#1191）。
            throw com.ses.common.exception.BusinessException.of(400, "error.bpAvailabilityIngestion.textRequired");
        }
        return ApiResult.success(resolveErrorMessage(bpAvailabilityIngestionService.createJobFromPaste(text)));
    }

    /**
     * ジョブ詳細を取得する。
     */
    @GetMapping("/{id}")
    public ApiResult<BpAvailabilityIngestion> getById(@PathVariable Long id) {
        return ApiResult.success(resolveErrorMessage(bpAvailabilityIngestionService.getForCurrentTenant(id)));
    }

    /**
     * レビュー内容を保存する。
     */
    @PutMapping("/{id}/review")
    public ApiResult<Boolean> saveReview(
            @PathVariable Long id,
            @RequestBody ReviewedBpAvailabilityDto dto) {
        bpAvailabilityIngestionService.saveReview(id, dto);
        return ApiResult.success(true);
    }

    /**
     * 外部要員在庫を確定生成する。
     */
    @PostMapping("/{id}/confirm")
    public ApiResult<Long> confirm(
            @PathVariable Long id,
            @RequestBody ReviewedBpAvailabilityDto dto) {
        Long availabilityId = bpAvailabilityIngestionService.confirm(id, dto);
        return ApiResult.success(availabilityId);
    }

    /**
     * 却下する。
     */
    @PostMapping("/{id}/reject")
    public ApiResult<Boolean> reject(
            @PathVariable Long id,
            @RequestBody Map<String, String> body) {
        String reason = body.getOrDefault("reason", "");
        bpAvailabilityIngestionService.reject(id, reason);
        return ApiResult.success(true);
    }

    /**
     * 再解析する。
     */
    @PostMapping("/{id}/reparse")
    public ApiResult<Boolean> reparse(@PathVariable Long id) {
        bpAvailabilityIngestionService.reparse(id);
        return ApiResult.success(true);
    }

    /** 失敗理由は保存形式（key）から利用者の言語で解決して返す（#1235。DBの値は書き換えない）。 */
    private BpAvailabilityIngestion resolveErrorMessage(BpAvailabilityIngestion job) {
        if (job != null) {
            job.setErrorMessage(com.ses.common.exception.SafeErrorPolicy.resolvePersistedMessage(
                    job.getErrorMessage(), messageSource,
                    org.springframework.context.i18n.LocaleContextHolder.getLocale()));
        }
        return job;
    }
}
