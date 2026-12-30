package com.ses.dto.gl;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** eLTAX 償却資産の種類別明細書（AC-16 #1580）の受け渡し。 */
public final class GlEltaxAssetDtos {

    private GlEltaxAssetDtos() {
    }

    /** 直す所・要確認。code は gl.eltax.asset.issue.&lt;code&gt; の文言に対応する。 */
    public record Issue(String code, String message, Long assetId, String assetCode) {
    }

    /** 1月1日に持っている資産（申告に出すもの）と、出さない資産の判定結果。 */
    public record AssetView(Long assetId, String assetCode, String name, String assetKind, String assetCategory,
                            String depreciationTreatment, String status, boolean report, String reasonCode,
                            String reason, Integer depreciableType, String submissionGroupCode,
                            String submissionOfficeCode, String submissionName, Integer eltReportFlag,
                            String eltReportReason, Integer quantity, String ownerCode,
                            LocalDate acquisitionDate, LocalDate inServiceDate, LocalDate disposalDate,
                            BigDecimal acquisitionCost, Integer usefulLifeYears, Integer version) {
    }

    /** 増減の1行。changeType 1=増加・全資産 / 2=減少、changeReason は減少の事由（1=売却 2=減失 3=移動 4=その他）。 */
    public record Row(Long assetId, String assetCode, String name, int changeType, Integer changeReason,
                      String reasonCode, String reason, Integer depreciableType, Integer quantity,
                      LocalDate acquisitionDate, BigDecimal acquisitionCost, Integer usefulLifeYears,
                      List<Issue> issues) {
    }

    /**
     * 提出先ごとの増減プレビュー。
     *
     * @param exportable issues が無く、提出先コードがそろっていて file を出せるか
     * @param previousYear 比べた前回の申告年度（無ければ null = 初めての年で全資産が増加）
     */
    public record Group(String groupCode, String officeCode, String submissionName, String ownerCode,
                        boolean exportable, Integer previousYear, Long lastExportId, LocalDateTime lastExportedAt,
                        List<AssetView> assets, List<Row> rows, List<Issue> issues) {
    }

    /**
     * 1月1日の一覧と提出先別の増減プレビュー。
     *
     * @param excludedAssets 申告に出さない資産（理由付き）
     * @param issues 提出先に紐付かない直す所・要確認（車両の確認など）
     */
    public record AssetsView(Long legalEntityId, int year, LocalDate asOf, List<Group> groups,
                             List<AssetView> excludedAssets, List<Issue> issues) {
    }

    /**
     * 台帳の償却資産拡張項目の更新（null は消す。eltQuantity だけは必須）。
     * version は一覧（AssetView）で画面が持った値。固定資産台帳（GlFixedAssetDtos）と同じく、
     * 送られたときだけ照合して違えば409、送らない旧クライアントは互換のため通す。
     */
    @Data
    public static class AssetUpdateRequest {
        @Min(value = 1, message = "error.gl.eltax.assetTypeInvalid")
        @Max(value = 6, message = "error.gl.eltax.assetTypeInvalid")
        private Integer eltDepreciableType;
        @Size(max = 5, message = "error.gl.eltax.assetSubmissionInvalid")
        private String eltSubmissionGroupCode;
        @Size(max = 3, message = "error.gl.eltax.assetSubmissionInvalid")
        private String eltSubmissionOfficeCode;
        @Size(max = 100, message = "error.gl.eltax.assetSubmissionInvalid")
        private String eltSubmissionName;
        @Min(value = 0, message = "error.gl.eltax.assetReportFlagInvalid")
        @Max(value = 1, message = "error.gl.eltax.assetReportFlagInvalid")
        private Integer eltReportFlag;
        @Size(max = 200, message = "error.gl.eltax.assetReportFlagInvalid")
        private String eltReportReason;
        @NotNull(message = "error.gl.eltax.assetQuantityInvalid")
        @Min(value = 1, message = "error.gl.eltax.assetQuantityInvalid")
        @Max(value = 999, message = "error.gl.eltax.assetQuantityInvalid")
        private Integer eltQuantity;
        @Size(max = 20, message = "error.gl.eltax.assetOwnerInvalid")
        private String eltOwnerCode;
        private Integer version;
    }

    /** 提出先1つ分のCSVを出す依頼。 */
    @Data
    public static class ExportRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.eltax.assetYearInvalid")
        @Min(value = 2000, message = "error.gl.eltax.assetYearInvalid")
        @Max(value = 2100, message = "error.gl.eltax.assetYearInvalid")
        private Integer year;
        @Size(max = 5, message = "error.gl.eltax.assetSubmissionInvalid")
        private String groupCode;
        @Size(max = 3, message = "error.gl.eltax.assetSubmissionInvalid")
        private String officeCode;
    }
}
