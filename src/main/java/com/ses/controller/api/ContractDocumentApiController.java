package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.contractdocument.CloudSignOperationDto;
import com.ses.dto.contractdocument.ContractDocumentDetailDto;
import com.ses.dto.contractdocument.ContractDocumentListDto;
import com.ses.entity.ContractDocument;
import com.ses.entity.ContractTemplate;
import com.ses.mapper.ContractTemplateMapper;
import com.ses.service.ContractDocumentService;
import com.ses.service.cloudsign.CloudSignArtifactService;
import com.ses.service.cloudsign.CloudSignSyncService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 契約書API（HFP-02-07）。
 * entityを返さずallow-list DTOのみ。list/detail/artifact downloadはno-store。
 * 送信/syncはqueue受付または状態同期であり、provider完了を偽装しない。
 */
@RestController
@RequestMapping("/api/contract-documents")
@RequiredArgsConstructor
public class ContractDocumentApiController {
    private final ContractDocumentService service;
    private final ContractTemplateMapper templates;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final CloudSignSyncService cloudSignSyncService;
    private final CloudSignArtifactService cloudSignArtifactService;
    private final com.ses.mapper.ContractMapper contractMapper;
    private final com.ses.mapper.CustomerMapper customerMapper;
    private final com.ses.service.security.AuthorizationService authorizationService;

    /** BP向けの契約書は委託料（原価）を載せるため、本文のPDFは原価を見られる人だけへ渡す（#1869）。 */
    private void assertCostVisible(ContractDocument doc) {
        com.ses.entity.ContractTemplate template = doc.getTemplateId() == null ? null
                : templates.selectById(doc.getTemplateId());
        if (template != null && com.ses.common.contract.ContractTemplateFields.AUDIENCE_BP.equals(
                com.ses.common.contract.ContractTemplateFields.normalizeAudience(template.getAudience()))
                && !com.ses.service.security.ContractCostVisibility.canViewCurrent(authorizationService)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    /** 書類IDから契約IDを解決し、親契約のスコープを検証する（R3R-31/32）。 */
    private void assertDocumentAllowed(Long documentId) {
        ContractDocument doc = service.getById(documentId);
        if (doc == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertContractVisible(doc.getContractId());
    }

    private void assertContractVisible(Long contractId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (contractId == null || contractMapper.selectByIdForTenant(contractId, tenantId) == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedContractIds() : null;
        java.util.Set<Long> allowed = organizationScopeService.hasFullAccess()
                ? (dataIds == null ? null : new java.util.HashSet<>(dataIds))
                : organizationScopeService.intersectWithDataScope(
                        organizationScopeService.allowedContractIds(java.time.LocalDate.now()), dataIds);
        if (allowed != null && !allowed.contains(contractId)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        dataScopeService.assertAllowedContract(contractId);
    }

    /**
     * テンプレート一覧。既定は有効（active_flag=1）のみを返し、無効なひな形
     * （法務未確認等）が契約書作成の選択肢に出ないようにする。
     * 無効分を含む一覧は管理者のテンプレート管理（有効化/無効化）用に限る。
     * テンプレートは tenant 列を持たない全社マスタのため scope 絞り込みは無い。
     */
    @GetMapping("/templates")
    @PreAuthorize("hasAnyRole('管理者','営業','HR','マネージャー')")
    public ApiResult<List<ContractTemplate>> templates(
            @RequestParam(required = false, defaultValue = "false") boolean includeInactive) {
        List<ContractTemplate> all = templates.selectList(null);
        boolean admin = com.ses.common.constant.StatusConstants.ROLE_ADMIN
                .equals(com.ses.common.util.SecurityUtils.currentRole());
        if (includeInactive && admin) {
            return ApiResult.success(all);
        }
        return ApiResult.success(all.stream()
                .filter(t -> Integer.valueOf(1).equals(t.getActiveFlag()))
                .toList());
    }

    /** テンプレート有効化（法務確認後のひな形等）。作成と同等の管理者のみ。監査は ApiAuditFilter が記録する。 */
    @PostMapping("/templates/{id}/activate")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<ContractTemplate> activateTemplate(@PathVariable Long id) {
        return ApiResult.success(setTemplateActive(id, 1));
    }

    /** テンプレート無効化。以後、選択肢に出ず生成も拒否される（既存書類は不変）。 */
    @PostMapping("/templates/{id}/deactivate")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<ContractTemplate> deactivateTemplate(@PathVariable Long id) {
        return ApiResult.success(setTemplateActive(id, 0));
    }

    private ContractTemplate setTemplateActive(Long id, int activeFlag) {
        ContractTemplate existing = templates.selectById(id);
        if (existing == null) {
            throw BusinessException.of(404, "error.contract.document.templateNotFound");
        }
        // active_flag 以外（本文・version 等）は変更しない。
        ContractTemplate update = new ContractTemplate();
        update.setId(id);
        update.setActiveFlag(activeFlag);
        templates.updateById(update);
        existing.setActiveFlag(activeFlag);
        return existing;
    }

    @PostMapping("/templates")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<ContractTemplate> createTemplate(@RequestBody ContractTemplate template) {
        // DB列上限（名前200・タイプ30）超過、空白のみ、禁止HTMLを保存時の500にせず
        // 項目別の入力エラー（400）として返す（#418）。
        String name = template == null || template.getName() == null ? null : template.getName().trim();
        if (name == null || name.isEmpty() || name.length() > 200) {
            throw BusinessException.of("error.contract.document.templateNameInvalid");
        }
        String contractType = template.getContractType() == null ? null : template.getContractType().trim();
        if (contractType == null || contractType.isEmpty() || contractType.length() > 30) {
            throw BusinessException.of("error.contract.document.templateTypeInvalid");
        }
        String html = template.getHtmlContent();
        if (html == null || html.isBlank()) {
            throw BusinessException.of("error.contract.document.templateHtmlInvalid");
        }
        if (html.matches("(?is).*<(script|iframe)\\b.*")
                || html.matches("(?is).*\\bon\\w+\\s*=.*")
                || html.matches("(?is).*javascript\\s*:.*")) {
            throw BusinessException.of("error.contract.document.templateHtmlNotAllowed");
        }
        // 種別（顧客向け/BP向け）で使える金額項目を分ける（#829）。
        // 顧客向けで支払単価、BP向けで売単価を使うと保存時にエラー。
        String audience = com.ses.common.contract.ContractTemplateFields
                .normalizeAudience(template.getAudience());
        if (audience == null) {
            throw BusinessException.of("error.contractTemplate.audienceInvalid");
        }
        String paperSize = com.ses.common.contract.ContractTemplateFields
                .normalizePaperSize(template.getPaperSize());
        if (paperSize == null) {
            throw BusinessException.of("error.contractTemplate.paperSizeInvalid");
        }
        List<String> unknown = com.ses.common.contract.ContractTemplateFields.unknownDoubleBraceKeys(html);
        if (!unknown.isEmpty()) {
            throw BusinessException.of("error.contractTemplate.unknownField", String.join(",", unknown));
        }
        List<String> forbidden = com.ses.common.contract.ContractTemplateFields.forbiddenKeys(audience, html);
        if (!forbidden.isEmpty()) {
            throw BusinessException.of("error.contractTemplate.fieldNotAllowedForAudience",
                    String.join(",", forbidden));
        }
        // id・version・activeFlag等の内部状態をリクエストから受け付けない（新規は常にversion=1・有効）。
        // allowedFieldsJson は本文からサーバが算出し、リクエスト値は受け付けない。
        ContractTemplate created = new ContractTemplate();
        created.setName(name);
        created.setContractType(contractType);
        created.setHtmlContent(html);
        created.setVersion(1);
        created.setActiveFlag(1);
        created.setAudience(audience);
        created.setPaperSize(paperSize);
        created.setAllowedFieldsJson(
                com.ses.common.contract.ContractTemplateFields.allowedFieldsJson(html));
        templates.insert(created);
        return ApiResult.success(created);
    }

    /** テンプレート編集画面の差し込み項目一覧（種別で使える項目だけ。#829）。 */
    @GetMapping("/templates/fields")
    @PreAuthorize("hasAnyRole('管理者','営業','HR','マネージャー')")
    public ApiResult<List<com.ses.dto.contractdocument.ContractTemplateFieldDto>> templateFields(
            @RequestParam(required = false) String audience) {
        String normalized = com.ses.common.contract.ContractTemplateFields.normalizeAudience(audience);
        if (normalized == null) {
            throw BusinessException.of("error.contractTemplate.audienceInvalid");
        }
        List<com.ses.dto.contractdocument.ContractTemplateFieldDto> fields =
                com.ses.common.contract.ContractTemplateFields.allowedFor(normalized).stream()
                        .map(field -> new com.ses.dto.contractdocument.ContractTemplateFieldDto(
                                field.key(),
                                com.ses.common.util.MessageUtils.getMessage(field.labelKey()),
                                field.category(),
                                com.ses.common.util.MessageUtils.getMessage(
                                        "contractTemplate.category." + field.category()),
                                "{{" + field.key() + "}}"))
                        .toList();
        return ApiResult.success(fields);
    }

    /** detail DTOへ親契約の契約番号と宛先会社（顧客名）を解決して付与する。 */
    private ContractDocumentDetailDto detailOf(ContractDocument doc) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        String contractNo = null;
        String company = null;
        String sendTitle = null;
        com.ses.entity.Contract contract = doc.getContractId() == null ? null
                : contractMapper.selectByIdForTenant(doc.getContractId(), tenantId);
        if (contract != null) {
            contractNo = contract.getContractNo();
            sendTitle = com.ses.service.cloudsign.CloudSignDocumentTitle.of(
                    contract.getContractType(), contract.getContractNo());
            if (contract.getCustomerId() != null) {
                com.ses.entity.Customer customer = customerMapper.selectByIdForTenant(contract.getCustomerId(), tenantId);
                if (customer != null) {
                    company = customer.getCompanyName();
                }
            }
        }
        return ContractDocumentDetailDto.of(doc, contractNo, company, sendTitle);
    }

    @GetMapping("/contract/{contractId}")
    @PreAuthorize("hasAnyRole('管理者','営業','HR','マネージャー')")
    public ResponseEntity<ApiResult<List<ContractDocumentListDto>>> list(@PathVariable Long contractId) {
        assertContractVisible(contractId);
        List<ContractDocumentListDto> rows = service.lambdaQuery()
                .eq(ContractDocument::getContractId, contractId)
                .list()
                .stream()
                .map(ContractDocumentListDto::of)
                .toList();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.success(rows));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('管理者','営業','HR','マネージャー')")
    public ResponseEntity<ApiResult<ContractDocumentDetailDto>> detail(@PathVariable Long id) {
        assertDocumentAllowed(id);
        ContractDocument doc = service.getById(id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.success(detailOf(doc)));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('管理者','営業','マネージャー')")
    public ApiResult<ContractDocumentDetailDto> create(@RequestBody com.ses.dto.contractdocument.CreateContractDocumentRequest request) {
        if (request == null || request.contractId() == null || request.templateId() == null) {
            throw BusinessException.of("error.contract.document.recipientInvalid");
        }
        assertContractVisible(request.contractId());
        ContractDocument created = service.create(request.contractId(), request.templateId(),
                request.recipientName(), request.recipientEmail());
        return ApiResult.success(detailOf(created));
    }

    @PostMapping("/{id}/send")
    @PreAuthorize("hasAnyRole('管理者','営業','マネージャー')")
    public ApiResult<CloudSignOperationDto> send(@PathVariable Long id,
                                                 @RequestBody com.ses.dto.cloudsign.ConfirmedSendRequest request) {
        assertDocumentAllowed(id);
        // durable queue受付であり、provider送信完了ではない（HFP-02-AC-10-02）
        ContractDocument queued = service.queueSend(id, request);
        return ApiResult.success("送信処理を受け付けました", new CloudSignOperationDto(
                queued.getId(), queued.getOperationId(), queued.getDispatchState()));
    }

    @PostMapping("/{id}/sync")
    @PreAuthorize("hasAnyRole('管理者','営業','マネージャー')")
    public ResponseEntity<ApiResult<ContractDocumentDetailDto>> sync(@PathVariable Long id) {
        assertDocumentAllowed(id);
        // HRは参照のみ（HFP-02-AC-08-01）。manual syncも更新系のためHRは拒否。
        cloudSignSyncService.syncDocument(id);
        ContractDocument doc = service.getById(id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.success(detailOf(doc)));
    }

    /**
     * 結果不明の手動引き継ぎ（#1181）: CloudSign側で確認した外部書類IDを紐付ける。
     * 同一書類の照合はservice側で行い、誤った書類は引き継げない。
     */
    @PostMapping("/{id}/reconcile/attach")
    @PreAuthorize("hasAnyRole('管理者','営業','マネージャー')")
    public ResponseEntity<ApiResult<ContractDocumentDetailDto>> reconcileAttach(
            @PathVariable Long id,
            @RequestBody(required = false) com.ses.dto.contractdocument.ReconcileAttachRequest request) {
        assertDocumentAllowed(id);
        cloudSignSyncService.reconcileAttach(id,
                request == null ? null : request.cloudsignDocumentId());
        ContractDocument doc = service.getById(id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.success(detailOf(doc)));
    }

    /**
     * 結果不明の「外部に無かった」確認による送り直し（#1181）。
     * 確認表明が無いリクエストはservice側で拒否する。
     */
    @PostMapping("/{id}/reconcile/abandon")
    @PreAuthorize("hasAnyRole('管理者','営業','マネージャー')")
    public ResponseEntity<ApiResult<ContractDocumentDetailDto>> reconcileAbandon(
            @PathVariable Long id,
            @RequestBody(required = false) com.ses.dto.contractdocument.ReconcileAbandonRequest request) {
        assertDocumentAllowed(id);
        cloudSignSyncService.reconcileAbandon(id,
                request != null && Boolean.TRUE.equals(request.confirmedAbsent()));
        ContractDocument doc = service.getById(id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.success(detailOf(doc)));
    }

    /** 三artifact別download（source/signed/certificate）。no-store・attachment・scope検証済み。 */
    @GetMapping("/{id}/artifacts/{kind}")
    @PreAuthorize("hasAnyRole('管理者','営業','HR','マネージャー')")
    public ResponseEntity<org.springframework.core.io.InputStreamResource> artifact(
            @PathVariable Long id, @PathVariable String kind) {
        assertDocumentAllowed(id);
        ContractDocument doc = service.getById(id);
        if (!"certificate".equals(kind)) {
            assertCostVisible(doc);
        }
        switch (kind) {
            case "source" -> {
                return attachment(new java.io.ByteArrayInputStream(service.download(id)),
                        "document-" + id + ".pdf");
            }
            case "signed" -> {
                CloudSignArtifactService.ArtifactDownload signed = cloudSignArtifactService.downloadSigned(doc);
                return attachment(signed.stream(), signed.fileName());
            }
            case "certificate" -> {
                CloudSignArtifactService.ArtifactDownload cert = cloudSignArtifactService.downloadCertificate(doc);
                return attachment(cert.stream(), cert.fileName());
            }
            default -> throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    private ResponseEntity<org.springframework.core.io.InputStreamResource> attachment(
            java.io.InputStream body, String fileName) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + fileName + "\"")
                .body(new org.springframework.core.io.InputStreamResource(body));
    }
}
