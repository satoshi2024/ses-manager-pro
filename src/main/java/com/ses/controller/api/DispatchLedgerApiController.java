package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.compliance.DispatchLedgerListDto;
import com.ses.service.ComplianceDocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 派遣管理「台帳」タブの一覧API（#1023）。
 * 既存の dispatch-management メニュー・action権限（管理者・HRだけ）の配下に置き、
 * serviceでも管理者・HRだけに絞る。台帳PDF自体は契約配下の
 * 「今の内容を表示・印刷」（preview）と「確定して保管」（generate）で1人ずつ出す。
 */
@RestController
@RequestMapping("/api/dispatch-management/ledgers")
@RequiredArgsConstructor
public class DispatchLedgerApiController {

    private final ComplianceDocumentService complianceDocumentService;

    @GetMapping
    public ApiResult<List<DispatchLedgerListDto>> list(
            @RequestParam(required = false) Long dispatchOfficeId,
            @RequestParam(required = false) String employmentTermType,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResult.success(complianceDocumentService.listLedgers(
                dispatchOfficeId, employmentTermType, customerId, from, to));
    }
}
