package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.organization.LegalEntityAssignmentPreview;
import com.ses.dto.organization.LegalEntityAssignmentRequest;
import com.ses.service.OrganizationLegalEntityService;
import com.ses.service.security.OrganizationLegalEntityGuard;
import jakarta.validation.Valid;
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
 * 全ての組織へ同じ法人を割り当てる API（管理者だけ。{@code SecurityConfig} の静的制限と二重にする。組織の menu は営業・HR・
 * マネージャーにも付与できるため、menu と action（{@code organization.*}）だけでは境界にならない）。
 */
@RestController
@RequestMapping("/api/organizations/legal-entity")
@RequiredArgsConstructor
@PreAuthorize("hasRole('管理者')")
public class OrganizationLegalEntityApiController {

    private final OrganizationLegalEntityService organizationLegalEntityService;
    private final OrganizationLegalEntityGuard organizationLegalEntityGuard;

    /** 既に使われている番号（入力欄の候補）。 */
    @GetMapping("/candidates")
    public ApiResult<List<Long>> candidates() {
        return ApiResult.success(organizationLegalEntityService.usedLegalEntityIds());
    }

    /** 実行の前の件数（書き込まない）。 */
    @GetMapping("/preview")
    public ApiResult<LegalEntityAssignmentPreview> preview(@RequestParam Long legalEntityId) {
        return ApiResult.success(organizationLegalEntityService.preview(legalEntityId));
    }

    @PostMapping("/assign")
    public ApiResult<LegalEntityAssignmentPreview> assign(@Valid @RequestBody LegalEntityAssignmentRequest request) {
        organizationLegalEntityGuard.requireEditor();
        return ApiResult.success(organizationLegalEntityService.assign(request));
    }
}
