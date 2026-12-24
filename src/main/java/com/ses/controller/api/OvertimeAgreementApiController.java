package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.attendance.overtime.OvertimeAgreementDto;
import com.ses.dto.attendance.overtime.OvertimeAgreementSaveRequest;
import com.ses.dto.attendance.overtime.OvertimeApplicabilityDto;
import com.ses.dto.attendance.overtime.OvertimeApplicabilityUpdateRequest;
import com.ses.service.attendance.overtime.OvertimeAgreementAdminService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 36協定API（#1131）。雇用勤怠管理と同じ work-record メニュー・action 権限の
 * 配下に置き、管理者/HR の判定は service でも行う。
 */
@RestController
@RequestMapping("/api/work-records/overtime-agreements")
@RequiredArgsConstructor
public class OvertimeAgreementApiController {

    private final OvertimeAgreementAdminService overtimeAgreementAdminService;

    @GetMapping
    public ApiResult<List<OvertimeAgreementDto>> listAgreements() {
        return ApiResult.success(overtimeAgreementAdminService.listAgreements());
    }

    @PostMapping
    public ApiResult<OvertimeAgreementDto> createAgreement(
            @Valid @RequestBody OvertimeAgreementSaveRequest request) {
        return ApiResult.success(overtimeAgreementAdminService.createAgreement(request));
    }

    @PutMapping("/{id}")
    public ApiResult<OvertimeAgreementDto> updateAgreement(
            @PathVariable Long id, @Valid @RequestBody OvertimeAgreementSaveRequest request) {
        return ApiResult.success(overtimeAgreementAdminService.updateAgreement(id, request));
    }

    /** 要員ごとの適用区分（未確認・適用対象・適用除外）。 */
    @GetMapping("/applicability")
    public ApiResult<List<OvertimeApplicabilityDto>> listApplicability() {
        return ApiResult.success(overtimeAgreementAdminService.listApplicability());
    }

    @PutMapping("/applicability")
    public ApiResult<Integer> updateApplicability(
            @Valid @RequestBody OvertimeApplicabilityUpdateRequest request) {
        return ApiResult.success(overtimeAgreementAdminService.updateApplicability(request));
    }

    @DeleteMapping("/{id}")
    public ApiResult<Boolean> deleteAgreement(@PathVariable Long id) {
        overtimeAgreementAdminService.deleteAgreement(id);
        return ApiResult.success(true);
    }
}
