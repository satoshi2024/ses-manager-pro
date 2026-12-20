package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.result.ApiResult;
import com.ses.dto.form.IssuerProfileDto;
import com.ses.entity.IssuerProfile;
import com.ses.entity.OrganizationUnit;
import com.ses.mapper.LegalEntityUsageMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.service.IssuerProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 発行法人プロフィールAPI（#823、管理者のみ）。
 * システム設定と同じ境界に置く: SecurityConfig の /api/system-configs/** 管理者制限と
 * action resource「system-config」を流用し、変更は ApiAuditFilter が監査ログへ残す。
 */
@RestController
@RequestMapping("/api/system-configs/issuer-profiles")
@RequiredArgsConstructor
@PreAuthorize("hasRole('管理者')")
public class IssuerProfileApiController {

    private final IssuerProfileService issuerProfileService;
    private final LegalEntityUsageMapper legalEntityUsageMapper;
    private final OrganizationUnitMapper organizationUnitMapper;

    /**
     * 全法人のプロフィール一覧。プロフィール未登録の法人（組織に法人IDがあるもの）は
     * id がNULLの雛形で返す（管理画面から初回保存で作成できるように）。
     */
    @GetMapping
    public ApiResult<List<IssuerProfileDto>> list() {
        Map<Long, IssuerProfileDto> byLegalEntityId = new LinkedHashMap<>();
        for (IssuerProfile profile : issuerProfileService.list()) {
            byLegalEntityId.put(profile.getLegalEntityId(),
                    IssuerProfileDto.from(profile, issuerProfileService.listBankAccounts(profile.getLegalEntityId())));
        }
        for (Long legalEntityId : legalEntityUsageMapper.selectOrganizationLegalEntityIds()) {
            byLegalEntityId.computeIfAbsent(legalEntityId,
                    id -> IssuerProfileDto.placeholder(id, rootOrganizationName(id)));
        }
        List<IssuerProfileDto> result = new ArrayList<>(byLegalEntityId.values());
        result.sort(Comparator.comparing(IssuerProfileDto::getLegalEntityId,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return ApiResult.success(result);
    }

    /** プロフィールと振込先口座を保存する（検証はサービス側）。 */
    @PutMapping
    public ApiResult<IssuerProfileDto> save(@RequestBody IssuerProfileDto dto) {
        IssuerProfile saved = issuerProfileService.save(dto.toProfile(), dto.toBankAccounts());
        return ApiResult.success(IssuerProfileDto.from(saved,
                issuerProfileService.listBankAccounts(saved.getLegalEntityId())));
    }

    private String rootOrganizationName(Long legalEntityId) {
        List<OrganizationUnit> units = organizationUnitMapper.selectList(
                new LambdaQueryWrapper<OrganizationUnit>()
                        .eq(OrganizationUnit::getLegalEntityId, legalEntityId));
        return units.stream()
                .sorted(Comparator
                        .comparing((OrganizationUnit unit) -> unit.getParentId() != null)
                        .thenComparing(OrganizationUnit::getId))
                .map(OrganizationUnit::getName)
                .filter(StringUtils::hasText)
                .findFirst()
                .orElse(null);
    }
}
