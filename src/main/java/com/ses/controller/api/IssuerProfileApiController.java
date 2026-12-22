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
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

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

    /**
     * ロゴ・角印のアップロード・差し替え（#858項目3、管理者のみ・監査対象）。
     * kind は logo / seal。形式・容量の検証はサービス側。
     */
    @PostMapping("/{legalEntityId}/images/{kind}")
    public ApiResult<IssuerProfileDto> uploadImage(@PathVariable Long legalEntityId,
                                                   @PathVariable String kind,
                                                   @RequestParam("file") MultipartFile file)
            throws java.io.IOException {
        IssuerProfile saved = issuerProfileService.uploadImage(legalEntityId, imageKind(kind),
                file == null ? null : file.getOriginalFilename(),
                file == null ? null : file.getContentType(),
                file == null ? null : file.getBytes());
        return ApiResult.success(IssuerProfileDto.from(saved,
                issuerProfileService.listBankAccounts(saved.getLegalEntityId())));
    }

    /** ロゴ・角印を外す（台帳の実体は残す）。 */
    @DeleteMapping("/{legalEntityId}/images/{kind}")
    public ApiResult<IssuerProfileDto> deleteImage(@PathVariable Long legalEntityId,
                                                   @PathVariable String kind) {
        IssuerProfile saved = issuerProfileService.deleteImage(legalEntityId, imageKind(kind));
        return ApiResult.success(IssuerProfileDto.from(saved,
                issuerProfileService.listBankAccounts(saved.getLegalEntityId())));
    }

    /** ロゴ・角印のプレビュー（管理画面用。未登録は404）。 */
    @GetMapping("/{legalEntityId}/images/{kind}")
    public ResponseEntity<byte[]> image(@PathVariable Long legalEntityId,
                                        @PathVariable String kind) {
        IssuerProfileService.ImageContent content =
                issuerProfileService.imageContent(legalEntityId, imageKind(kind));
        if (content == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.contentType()))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .body(content.bytes());
    }

    private IssuerProfileService.ImageKind imageKind(String kind) {
        if ("logo".equals(kind)) {
            return IssuerProfileService.ImageKind.LOGO;
        }
        if ("seal".equals(kind)) {
            return IssuerProfileService.ImageKind.SEAL;
        }
        throw com.ses.common.exception.BusinessException.of(400,
                "error.issuerProfile.imageKindInvalid");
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
