package com.ses.controller.api;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.asset.AssetLostIncidentUpdateRequest;
import com.ses.entity.Asset;
import com.ses.entity.AssetAssignment;
import com.ses.entity.AssetEvent;
import com.ses.entity.AssetLostIncident;
import com.ses.service.AssetAssignmentService;
import com.ses.service.AssetEventService;
import com.ses.service.AssetLostIncidentService;
import com.ses.service.AssetService;
import com.ses.service.AssetScopeService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/assets")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('管理者', 'HR', 'マネージャー', '営業')")
public class AssetApiController {

    private final AssetService assetService;
    private final AssetEventService assetEventService;
    private final AssetAssignmentService assetAssignmentService;
    private final AssetLostIncidentService assetLostIncidentService;
    private final AssetScopeService assetScopeService;

    /** CSV見出し・状態表示名を日本語画面と同じ表示名で出す（#1010）。未配線sliceでは既定の日本語表示名。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    @GetMapping
    public ApiResult<IPage<Asset>> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long ownerCompanyId) {
        IPage<Asset> result = assetService.searchAssetsScoped(page, size, keyword, category, status, ownerCompanyId,
                assetScopeService.getAccessibleAssetIds(SecurityUtils.currentRole(), SecurityUtils.currentUserId()));
        // 「保管場所 / 貸与先」列用に現在の貸与先を詰める（scope外の氏名は出ない。#840）。
        assetService.fillCurrentAssignees(result.getRecords());
        return ApiResult.success(result);
    }

    @GetMapping("/{id}")
    public ApiResult<Asset> getById(@PathVariable Long id) {
        Asset asset = assetService.getById(id);
        if (asset == null) {
            return ApiResult.error(404, "資産が見つかりません。");
        }
        assertAccessible(id);
        assetService.fillCurrentAssignees(List.of(asset));
        return ApiResult.success(asset);
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<Asset> create(@RequestBody Asset asset) {
        Long currentUserId = SecurityUtils.currentUserId();
        Asset created = assetService.createAsset(asset, currentUserId);
        return ApiResult.success(created);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<Asset> update(@PathVariable Long id, @RequestBody Asset asset) {
        asset.setId(id);
        Long currentUserId = SecurityUtils.currentUserId();
        Asset updated = assetService.updateAsset(asset, currentUserId);
        return ApiResult.success(updated);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<Asset> changeStatus(@PathVariable Long id, @RequestBody StatusChangeRequest req) {
        if (req == null || req.getToStatus() == null || req.getToStatus().isBlank()) {
            throw BusinessException.of(400, "error.asset.statusInvalid");
        }
        Long currentUserId = SecurityUtils.currentUserId();
        Asset updated = assetService.changeStatus(id, req.getToStatus(), req.getReason(), currentUserId, req.getEvidenceDocId());
        return ApiResult.success(updated);
    }

    @PostMapping("/{id}/dispose")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<Asset> dispose(@PathVariable Long id, @RequestBody(required = false) StatusChangeRequest req) {
        Long currentUserId = SecurityUtils.currentUserId();
        String reason = req != null ? req.getReason() : null;
        Long evidenceDocId = req != null ? req.getEvidenceDocId() : null;
        Asset disposed = assetService.disposeAsset(id, reason, currentUserId, evidenceDocId);
        return ApiResult.success(disposed);
    }

    @PostMapping("/{id}/restore-stock")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<Asset> restoreToStock(@PathVariable Long id,
                                           @RequestBody(required = false) StatusChangeRequest req) {
        Long currentUserId = SecurityUtils.currentUserId();
        String reason = req != null ? req.getReason() : null;
        Long evidenceDocId = req != null ? req.getEvidenceDocId() : null;
        Asset restored = assetService.restoreToStock(id, reason, currentUserId, evidenceDocId);
        return ApiResult.success(restored);
    }

    @PostMapping("/{id}/report-lost")
    @PreAuthorize("hasAnyRole('管理者', 'HR', 'マネージャー', '営業')")
    public ApiResult<Asset> reportLost(@PathVariable Long id, @RequestBody(required = false) StatusChangeRequest req) {
        Long currentUserId = SecurityUtils.currentUserId();
        // 本人の紛失報告（#505）と同じく、状況詳細の必須・上限をサーバーでも検証する（#1004）。
        String details = req != null && req.getReason() != null ? req.getReason().trim() : "";
        if (details.isEmpty()) {
            throw BusinessException.of(400, "error.asset.lostDetailsRequired");
        }
        if (details.length() > 2000) {
            throw BusinessException.of(400, "error.asset.lostDetailsTooLong");
        }
        Long evidenceDocId = req != null ? req.getEvidenceDocId() : null;
        assertAccessible(id);
        Asset lost = assetService.reportLost(id, details, currentUserId, evidenceDocId);
        return ApiResult.success(lost);
    }

    @GetMapping("/{id}/lost-incident")
    @PreAuthorize("hasAnyRole('管理者', 'HR', 'マネージャー')")
    public ApiResult<AssetLostIncident> getLostIncident(@PathVariable Long id) {
        assertAccessible(id);
        AssetLostIncident incident = assetLostIncidentService.getByAssetId(id);
        if (incident == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.asset.lostIncident.notFound");
        }
        return ApiResult.success(incident);
    }

    @PutMapping("/{id}/lost-incident")
    @PreAuthorize("hasAnyRole('管理者', 'HR', 'マネージャー')")
    public ApiResult<AssetLostIncident> updateLostIncident(@PathVariable Long id,
                                                            @RequestBody AssetLostIncidentUpdateRequest req) {
        assertAccessible(id);
        Long currentUserId = SecurityUtils.currentUserId();
        if (Boolean.TRUE.equals(req.getReplaceAll())) {
            return ApiResult.success(assetLostIncidentService.replace(id, req, currentUserId));
        }
        AssetLostIncident updated = assetLostIncidentService.update(
                id,
                req.getIncidentDetails(),
                req.getRemoteWipeStatus(),
                req.getRemoteWipeRequestedAt(),
                req.getRemoteWipeExecutedAt(),
                req.getRemoteWipeConfirmedAt(),
                req.getPoliceReportNumber(),
                req.getInsuranceClaimStatus(),
                req.getInsuranceClaimedAt(),
                req.getDocumentIds(),
                currentUserId, req.getVersion());
        return ApiResult.success(updated);
    }

    @GetMapping("/{id}/events")
    public ApiResult<List<AssetEvent>> getEvents(@PathVariable Long id) {
        assertAccessible(id);
        List<AssetEvent> events = assetEventService.getEventsByAssetId(id);
        return ApiResult.success(events);
    }

    @GetMapping("/{id}/assignments")
    public ApiResult<List<AssetAssignment>> getAssignments(@PathVariable Long id) {
        assertAccessible(id);
        List<AssetAssignment> assignments = assetAssignmentService.getAssignmentHistoryByAssetId(id);
        return ApiResult.success(assignments);
    }

    @GetMapping("/export")
    public void exportCsv(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long ownerCompanyId,
            HttpServletResponse response) throws IOException {
        IPage<Asset> page = assetService.searchAssetsScoped(1, 10000, keyword, category, status, ownerCompanyId,
                assetScopeService.getAccessibleAssetIds(SecurityUtils.currentRole(), SecurityUtils.currentUserId()));
        List<Asset> records = page.getRecords();

        response.setContentType("text/csv; charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"assets_export.csv\"");

        try (PrintWriter writer = new PrintWriter(response.getOutputStream(), false, StandardCharsets.UTF_8)) {
            // UTF-8 BOM
            response.getOutputStream().write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});

            // 見出し・区分・状態は資産台帳画面と同じ表示名で出す（ASSIGNED等の内部コードを出さない。#1010）。
            com.ses.common.util.CsvUtils.appendLine(writer,
                    message("asset.col.tag", "資産タグ"), message("asset.col.name", "資産名称"),
                    message("asset.col.category", "区分"), message("asset.col.serialNo", "シリアルNo"),
                    message("asset.col.status", "ステータス"), message("asset.csv.location", "保管場所"),
                    message("asset.purchaseDate", "取得日"), message("asset.csv.purchasePrice", "取得価格"),
                    message("asset.csv.warrantyExpiry", "保証満了日"),
                    message("asset.csv.leaseExpiry", "リース満了日"), message("common.remarks", "備考"));
            for (Asset a : records) {
                writer.printf("\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\"%n",
                        escapeCsv(a.getAssetTag()),
                        escapeCsv(a.getAssetName()),
                        escapeCsv(categoryLabel(a.getCategory())),
                        escapeCsv(a.getSerialNo()),
                        escapeCsv(statusLabel(a.getStatus())),
                        escapeCsv(a.getLocation()),
                        a.getPurchaseDate() != null ? a.getPurchaseDate().toString() : "",
                        a.getPurchasePrice() != null ? a.getPurchasePrice().toString() : "",
                        a.getWarrantyExpiry() != null ? a.getWarrantyExpiry().toString() : "",
                        a.getLeaseExpiry() != null ? a.getLeaseExpiry().toString() : "",
                        escapeCsv(a.getNote())
                );
            }
            writer.flush();
        }
    }

    /** 出力の文言。画面の表示言語に依らず日本語に固定する（#1031）。 */
    private String message(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        java.util.Locale.JAPANESE);
    }

    /** 資産台帳画面（asset.js STATUS_LABELS）と同じ表示名。未知コードは画面同様「その他」。 */
    private String statusLabel(String status) {
        if (status == null || status.isBlank()) return "";
        return switch (status) {
            case "IN_STOCK" -> message("asset.status.IN_STOCK", "保管中 (貸出可)");
            case "ASSIGNED" -> message("asset.status.ASSIGNED", "貸与中");
            case "UNDER_MAINTENANCE" -> message("asset.status.UNDER_MAINTENANCE", "修理/保守中");
            case "LOST" -> message("asset.status.LOST", "紛失");
            case "DISPOSED" -> message("asset.status.DISPOSED", "廃棄済");
            case "RESERVED" -> message("asset.status.RESERVED", "予約済");
            default -> message("asset.other", "その他");
        };
    }

    private String categoryLabel(String category) {
        if (category == null || category.isBlank()) return "";
        return switch (category) {
            case "PC" -> message("asset.category.PC", "PC");
            case "MONITOR" -> message("asset.category.MONITOR", "ディスプレイ");
            case "SMARTPHONE" -> message("asset.category.SMARTPHONE", "スマートフォン");
            case "TABLET" -> message("asset.category.TABLET", "タブレット");
            case "SECURITY_KEY" -> message("asset.category.SECURITY_KEY", "セキュリティキー");
            case "OTHER" -> message("asset.category.OTHER", "その他");
            default -> category;
        };
    }

    private String escapeCsv(String value) {
        if (value == null) return "";
        // 数式インジェクション対策（先頭空白付きの数式も含む）は共通ユーティリティへ寄せる。
        return com.ses.common.util.CsvUtils.sanitizeForSpreadsheet(value).replace("\"", "\"\"");
    }

    private void assertAccessible(Long assetId) {
        if (!assetScopeService.isAccessible(assetId, SecurityUtils.currentRole(), SecurityUtils.currentUserId())) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    @Data
    public static class StatusChangeRequest {
        private String toStatus;
        private String reason;
        private Long evidenceDocId;
    }
}
