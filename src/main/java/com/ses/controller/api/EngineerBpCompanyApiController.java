package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.common.OptionDto;
import com.ses.dto.engineer.EngineerBpAffiliationDto;
import com.ses.entity.Engineer;
import com.ses.service.EngineerBpAffiliationService;
import com.ses.service.EngineerBpRegistrationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.TenantOwnershipResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 要員画面から使う所属BP API（#984）。
 * /api/bp-affiliations は bp-company 権限のため HR が使えない。要員を編集できる役割が
 * 所属も扱えるよう、要員メニューの権限（/api/engineers）の下に置く。
 */
@RestController
@RequestMapping("/api/engineers")
@RequiredArgsConstructor
public class EngineerBpCompanyApiController {

    private final EngineerBpAffiliationService affiliationService;
    private final DataScopeService dataScopeService;
    private final TenantOwnershipResolver tenantOwnershipResolver;

    /** 所属BPの選択候補（稼働中のBP会社のIDと名称だけ）。 */
    @GetMapping("/bp-company-options")
    public ApiResult<List<OptionDto>> companyOptions() {
        return ApiResult.success(affiliationService.listCompanyOptions());
    }

    /** 所属BPの履歴（新しい順）。 */
    @GetMapping("/{id}/bp-affiliations")
    public ApiResult<List<EngineerBpAffiliationDto>> history(@PathVariable Long id) {
        requireEngineer(id);
        return ApiResult.success(affiliationService.listHistoryWithCompanyName(id));
    }

    /** 所属BPの設定・変更。前の所属は開始日の前日で終わる。 */
    @PostMapping("/{id}/bp-affiliations")
    @PreAuthorize("hasAnyRole('管理者', '営業', 'HR')")
    public ApiResult<List<EngineerBpAffiliationDto>> assign(@PathVariable Long id,
                                                            @Valid @RequestBody AssignRequest request) {
        Engineer engineer = requireEngineer(id);
        if (!EngineerBpRegistrationService.EMPLOYMENT_TYPE_BP.equals(engineer.getEmploymentType())) {
            throw BusinessException.of(400, "error.bpAffiliation.notBpEngineer");
        }
        affiliationService.assignBpAffiliation(id, request.bpCompanyId(), request.validFrom(), null);
        return ApiResult.success(affiliationService.listHistoryWithCompanyName(id));
    }

    private Engineer requireEngineer(Long id) {
        dataScopeService.assertAllowedEngineer(id);
        Engineer engineer = tenantOwnershipResolver.selectEngineer(
                AccountingTenantContextHolder.requireTenantContext(), id);
        if (engineer == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return engineer;
    }

    /** 所属BPの変更リクエスト。 */
    public record AssignRequest(
            @NotNull(message = "error.engineer.validation.bpCompanyRequired") Long bpCompanyId,
            @NotNull(message = "error.bpAffiliation.validation.validFromRequired") LocalDate validFrom) {
    }
}
