package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.dispatch.LaborAgreementDto;
import com.ses.dto.dispatch.LaborAgreementSaveRequest;
import com.ses.service.LaborAgreementService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 労使協定台帳API（#1026「派遣管理」のタブ）。
 * 既存の dispatch-management メニュー・action権限（管理者・HRだけ）の配下に置き、
 * serviceでもroleを確かめる。
 */
@RestController
@RequestMapping("/api/dispatch-management/labor-agreements")
@RequiredArgsConstructor
public class LaborAgreementApiController {

    private final LaborAgreementService laborAgreementService;

    @GetMapping
    public ApiResult<List<LaborAgreementDto>> listAgreements() {
        return ApiResult.success(laborAgreementService.listAgreements());
    }

    @PostMapping
    public ApiResult<LaborAgreementDto> createAgreement(@Valid @RequestBody LaborAgreementSaveRequest request) {
        return ApiResult.success(laborAgreementService.createAgreement(request));
    }

    @PutMapping("/{id}")
    public ApiResult<LaborAgreementDto> updateAgreement(@PathVariable Long id,
                                                        @Valid @RequestBody LaborAgreementSaveRequest request) {
        return ApiResult.success(laborAgreementService.updateAgreement(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResult<Boolean> deleteAgreement(@PathVariable Long id) {
        laborAgreementService.deleteAgreement(id);
        return ApiResult.success(true);
    }

    @PostMapping("/{id}/file")
    public ApiResult<LaborAgreementDto> uploadAgreementFile(@PathVariable Long id,
                                                            @RequestParam("file") MultipartFile file) {
        return ApiResult.success(laborAgreementService.uploadAgreementFile(id, file));
    }

    /** 一般賃金の年度ごとの確認の記録（#1519）。確認書PDFは任意（付くまで確認済みにならない）。 */
    @PostMapping("/{id}/wage-checks")
    public ApiResult<LaborAgreementDto> recordWageCheck(
            @PathVariable Long id,
            @RequestParam("fiscalYear") Integer fiscalYear,
            @RequestParam("confirmedDate")
            @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate confirmedDate,
            @RequestParam("result") String result,
            @RequestParam(value = "file", required = false) MultipartFile file) {
        return ApiResult.success(
                laborAgreementService.recordWageCheck(id, fiscalYear, confirmedDate, result, file));
    }
}
