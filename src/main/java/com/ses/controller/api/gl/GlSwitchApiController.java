package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlSwitchDtos.CheckSaveRequest;
import com.ses.dto.gl.GlSwitchDtos.ExecuteRequest;
import com.ses.dto.gl.GlSwitchDtos.RevertRequest;
import com.ses.dto.gl.GlSwitchDtos.View;
import com.ses.service.gl.GlLedgerSwitchService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 正式帳簿の切り替え確認表・切り替え・戻し（AC-10 #1574 切り替え部分）API。
 * 既存の {@code /api/general-ledger} 配下（権限は V283 の general-ledger.*。
 * 機能スイッチ OFF の遮断は GeneralLedgerSwitchFilter が担う）。
 */
@RestController
@RequestMapping("/api/general-ledger/switch")
@RequiredArgsConstructor
public class GlSwitchApiController {

    private final GlLedgerSwitchService switchService;

    @GetMapping
    public ApiResult<View> view(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam Long periodId) {
        return ApiResult.success(switchService.getView(legalEntityId, periodId));
    }

    @PostMapping("/checks")
    public ApiResult<View> saveCheck(@Valid @RequestBody CheckSaveRequest request) {
        return ApiResult.success(switchService.saveCheck(
                request.getLegalEntityId(), request.getPeriodId(),
                request.getItemKey(), request.isDone(), request.getNote(), request.getVersion()));
    }

    @PostMapping("/execute")
    public ApiResult<View> execute(@Valid @RequestBody ExecuteRequest request) {
        return ApiResult.success(switchService.executeSwitch(
                request.getLegalEntityId(), request.getPeriodId(), request.getVersion()));
    }

    @PostMapping("/revert")
    public ApiResult<View> revert(@Valid @RequestBody RevertRequest request) {
        return ApiResult.success(switchService.revertSwitch(
                request.getLegalEntityId(), request.getPeriodId(), request.getReason(),
                request.getVersion()));
    }
}
