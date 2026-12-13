package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.constant.AssetStatusPolicy;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Asset;
import com.ses.entity.AssetAssignment;
import com.ses.mapper.AssetAssignmentMapper;
import com.ses.mapper.AssetMapper;
import com.ses.service.AssetEventService;
import com.ses.service.AssetLostIncidentService;
import com.ses.service.AssetService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class AssetServiceImpl implements AssetService {

    private final AssetMapper assetMapper;
    private final AssetAssignmentMapper assetAssignmentMapper;
    private final AssetEventService assetEventService;
    private final AssetLostIncidentService assetLostIncidentService;

    /** 資産区分の許可値（m_asset.category VARCHAR(32) の定義・画面の選択肢と一致）。 */
    private static final Set<String> ALLOWED_CATEGORIES = Set.of(
            "PC", "MONITOR", "SMARTPHONE", "SECURITY_KEY", "TABLET", "OTHER");

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.AttendanceScopeMapper attendanceScopeMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Asset createAsset(Asset asset, Long actorUserId) {
        if (!StringUtils.hasText(asset.getAssetTag())) {
            throw new BusinessException("資産管理タグは必須です。");
        }
        if (!StringUtils.hasText(asset.getAssetName())) {
            throw new BusinessException("資産名称は必須です。");
        }
        if (!StringUtils.hasText(asset.getCategory())) {
            throw new BusinessException("資産区分は必須です。");
        }

        validateAssetFields(asset, true, true);

        // タグの一意性確認
        Asset existing = getByAssetTag(asset.getAssetTag().trim());
        if (existing != null) {
            throw new BusinessException("資産管理タグ「" + asset.getAssetTag() + "」は既に使用されています。");
        }

        asset.setAssetTag(asset.getAssetTag().trim());
        String requestedStatus = StringUtils.hasText(asset.getStatus())
                ? AssetStatusPolicy.normalize(asset.getStatus()) : AssetStatusPolicy.IN_STOCK;
        if (!AssetStatusPolicy.IN_STOCK.equals(requestedStatus)) {
            throw new BusinessException(400, "新規資産はIN_STOCK状態でのみ登録できます。貸与・紛失・廃棄は専用処理を使用してください。");
        }
        asset.setStatus(AssetStatusPolicy.IN_STOCK);
        assetMapper.insert(asset);

        assetEventService.recordEvent(
                asset.getId(),
                "CREATED",
                actorUserId,
                null,
                null,
                null,
                asset.getStatus(),
                null,
                "資産を新規登録しました（タグ: " + asset.getAssetTag() + ", 名称: " + asset.getAssetName() + "）",
                null
        );

        return asset;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Asset updateAsset(Asset asset, Long actorUserId) {
        if (asset.getId() == null) {
            throw new BusinessException("資産IDが指定されていません。");
        }
        Asset current = assetMapper.selectById(asset.getId());
        if (current == null) {
            throw new BusinessException("指定された資産が見つかりません。");
        }

        // タグ変更時の重複確認
        if (StringUtils.hasText(asset.getAssetTag()) && !asset.getAssetTag().trim().equals(current.getAssetTag())) {
            Asset tagHolder = getByAssetTag(asset.getAssetTag().trim());
            if (tagHolder != null && !tagHolder.getId().equals(asset.getId())) {
                throw new BusinessException("資産管理タグ「" + asset.getAssetTag() + "」は既に使用されています。");
            }
            current.setAssetTag(asset.getAssetTag().trim());
        }

        // 旧データの現在値（許可外区分・実在しない所有法人）は未変更なら保持し、
        // 他項目の編集を止めない。新規・変更された値だけを厳密に検証する。
        boolean categoryChanged = StringUtils.hasText(asset.getCategory())
                && !asset.getCategory().trim().equals(current.getCategory());
        if (StringUtils.hasText(asset.getAssetName())) {
            current.setAssetName(asset.getAssetName());
        }
        if (StringUtils.hasText(asset.getCategory())) {
            current.setCategory(asset.getCategory());
        }
        // 任意項目は「出現した項目だけ」を適用する（#295）。明示的に空（null/空文字）で
        // 送られた項目はNULL保存し、送られていない項目は既存値を保持する。
        java.util.Set<String> present = asset.getPresentAlwaysFields();
        boolean ownerCompanyChanged = present.contains("ownerCompanyId")
                && !java.util.Objects.equals(asset.getOwnerCompanyId(), current.getOwnerCompanyId());
        if (present.contains("serialNo")) {
            current.setSerialNo(blankToNull(asset.getSerialNo()));
        }
        if (present.contains("ownerCompanyId")) {
            current.setOwnerCompanyId(asset.getOwnerCompanyId());
        }
        if (present.contains("location")) {
            current.setLocation(blankToNull(asset.getLocation()));
        }
        if (present.contains("purchaseDate")) {
            current.setPurchaseDate(asset.getPurchaseDate());
        }
        if (present.contains("purchasePrice")) {
            current.setPurchasePrice(asset.getPurchasePrice());
        }
        if (present.contains("warrantyExpiry")) {
            current.setWarrantyExpiry(asset.getWarrantyExpiry());
        }
        if (present.contains("leaseExpiry")) {
            current.setLeaseExpiry(asset.getLeaseExpiry());
        }
        if (present.contains("note")) {
            current.setNote(blankToNull(asset.getNote()));
        }

        validateAssetFields(current, categoryChanged, ownerCompanyChanged);
        assetMapper.updateById(current);

        assetEventService.recordEvent(
                current.getId(),
                "UPDATED",
                actorUserId,
                null,
                null,
                current.getStatus(),
                current.getStatus(),
                null,
                "資産基本情報を更新しました",
                null
        );

        return current;
    }

    /**
     * 取得価格・日付の前後関係・文字数の項目別検証（#294）。
     * 桁あふれや負の価格がそのまま保存・500になるのを防ぎ、
     * どの項目が不正か分かる400（message key）で拒否する。
     * 文字数上限は m_asset のカラム定義に合わせる。
     */
    private void validateAssetFields(Asset asset, boolean categoryMustBeAllowed,
                                     boolean ownerCompanyMustExist) {
        // 資産区分: VARCHAR(32) 超過は500になるため長さを弾き、新規・変更時は
        // 許可値だけを受け付ける（未変更の旧区分は保持する）。
        if (asset.getCategory() != null) {
            String category = asset.getCategory().trim();
            if (category.length() > 32) {
                throw BusinessException.of(400, "error.asset.validation.categoryTooLong");
            }
            if (categoryMustBeAllowed && !ALLOWED_CATEGORIES.contains(category)) {
                throw BusinessException.of(400, "error.asset.validation.categoryInvalid");
            }
            asset.setCategory(category);
        }
        // 所有法人: 新規・変更時は実在する法人（組織マスタの legal_entity_id）だけを
        // 受け付け、管理者/HR以外のロールは現在法人の範囲内に限る。
        if (ownerCompanyMustExist && asset.getOwnerCompanyId() != null
                && attendanceScopeMapper != null) {
            java.util.List<Long> legalEntityIds = attendanceScopeMapper.selectAllLegalEntityIds();
            if (legalEntityIds == null || !legalEntityIds.contains(asset.getOwnerCompanyId())) {
                throw BusinessException.of(400, "error.asset.validation.ownerCompanyNotFound");
            }
            String role = com.ses.common.util.SecurityUtils.currentRole();
            if (StringUtils.hasText(role) && !"管理者".equals(role) && !"HR".equals(role)
                    && legalEntityContextService != null
                    && !asset.getOwnerCompanyId().equals(
                            legalEntityContextService.requireCurrentLegalEntityId())) {
                throw BusinessException.of(403, "error.asset.validation.ownerCompanyScopeMismatch");
            }
        }
        if (asset.getAssetTag() != null && asset.getAssetTag().trim().length() > 64) {
            throw BusinessException.of(400, "error.asset.validation.assetTagTooLong");
        }
        if (asset.getAssetName() != null && asset.getAssetName().length() > 128) {
            throw BusinessException.of(400, "error.asset.validation.assetNameTooLong");
        }
        if (asset.getSerialNo() != null && asset.getSerialNo().length() > 128) {
            throw BusinessException.of(400, "error.asset.validation.serialNoTooLong");
        }
        if (asset.getLocation() != null && asset.getLocation().length() > 128) {
            throw BusinessException.of(400, "error.asset.validation.locationTooLong");
        }
        if (asset.getNote() != null && asset.getNote().length() > 1000) {
            throw BusinessException.of(400, "error.asset.validation.noteTooLong");
        }
        if (asset.getPurchasePrice() != null && asset.getPurchasePrice().signum() < 0) {
            throw BusinessException.of(400, "error.asset.validation.purchasePriceNegative");
        }
        // purchase_price は DECIMAL(12,2)。桁あふれ・小数部超過が DB 例外（500）や
        // 黙った丸めにならないよう、@Digits(integer=10, fraction=2) 相当をここで弾く。
        // 資産は DTO/@Valid ではなくこのサービス検証が既存パターンのため、登録・編集の
        // 両経路（validateAssetFields 呼出元）をまとめて守る。末尾ゼロは桁に数えない
        // （1.230 は 1.23 としてそのまま保存できる）。
        if (asset.getPurchasePrice() != null) {
            java.math.BigDecimal stripped = asset.getPurchasePrice().stripTrailingZeros();
            int integerDigits = Math.max(stripped.precision() - stripped.scale(), 0);
            int fractionDigits = Math.max(stripped.scale(), 0);
            if (integerDigits > 10 || fractionDigits > 2) {
                throw BusinessException.of(400, "error.asset.validation.purchasePriceDigits");
            }
        }
        if (asset.getPurchaseDate() != null && asset.getLeaseExpiry() != null
                && asset.getLeaseExpiry().isBefore(asset.getPurchaseDate())) {
            throw BusinessException.of(400, "error.asset.validation.leaseExpiryBeforePurchaseDate");
        }
        if (asset.getPurchaseDate() != null && asset.getWarrantyExpiry() != null
                && asset.getWarrantyExpiry().isBefore(asset.getPurchaseDate())) {
            throw BusinessException.of(400, "error.asset.validation.warrantyExpiryBeforePurchaseDate");
        }
    }

    private String blankToNull(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Asset changeStatus(Long assetId, String toStatus, String reason, Long actorUserId, Long evidenceDocId) {
        String normalizedToStatus = AssetStatusPolicy.normalize(toStatus);
        assertAllowedStatus(normalizedToStatus);
        if (AssetStatusPolicy.DEDICATED_TRANSITION_TARGETS.contains(normalizedToStatus)) {
            String operation = AssetStatusPolicy.ASSIGNED.equals(normalizedToStatus)
                    || AssetStatusPolicy.IN_STOCK.equals(normalizedToStatus)
                    ? "貸与・返却は専用の貸与サービス"
                    : "紛失・廃棄は専用処理";
            throw new BusinessException(400,
                    normalizedToStatus + "への遷移は専用処理を使用してください（" + operation + "）。" +
                            "副作用を迂回できません。");
        }

        Asset asset = assetMapper.selectByIdForUpdate(assetId);
        if (asset == null) {
            throw new BusinessException("指定された資産が見つかりません。");
        }

        String fromStatus = asset.getStatus();
        if (fromStatus.equals(normalizedToStatus)) {
            return asset;
        }

        assertAllowedTransition(fromStatus, normalizedToStatus);

        int updated = assetMapper.updateStatusWithCas(assetId, fromStatus, normalizedToStatus, asset.getVersion());
        if (updated == 0) {
            throw new BusinessException(409, "資産情報が他で更新されました。再読み込みしてください。");
        }

        assetEventService.recordEvent(
                assetId,
                "STATUS_CHANGED",
                actorUserId,
                null,
                null,
                fromStatus,
                normalizedToStatus,
                evidenceDocId,
                "ステータスを変更しました: " + fromStatus + " -> " + normalizedToStatus + (StringUtils.hasText(reason) ? " (" + reason + ")" : ""),
                null
        );

        return assetMapper.selectById(assetId);
    }

    private void assertAllowedStatus(String status) {
        if (!AssetStatusPolicy.ALLOWED_VALUES.contains(status)) {
            throw new BusinessException(400, "資産ステータスが不正です。許可値: " + AssetStatusPolicy.ALLOWED_VALUES);
        }
    }

    private void assertAllowedTransition(String fromStatus, String toStatus) {
        if (!AssetStatusPolicy.isAllowedGenericTransition(fromStatus, toStatus)) {
            throw new BusinessException(400,
                    "資産ステータス遷移が許可されていません: " + fromStatus + " -> " + toStatus
                            + "。貸与・返却は専用の貸与サービスを使用してください。");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Asset disposeAsset(Long assetId, String reason, Long actorUserId, Long evidenceDocId) {
        Asset asset = assetMapper.selectByIdForUpdate(assetId);
        if (asset == null) {
            throw new BusinessException("指定された資産が見つかりません。");
        }
        if ("ASSIGNED".equals(asset.getStatus())) {
            throw new BusinessException("貸与中の資産は廃棄できません。先に返却処理を行ってください。");
        }

        String fromStatus = asset.getStatus();
        if (AssetStatusPolicy.DISPOSED.equals(fromStatus)) {
            return asset;
        }
        if (!Set.of(AssetStatusPolicy.IN_STOCK, AssetStatusPolicy.LOST, AssetStatusPolicy.RESERVED)
                .contains(fromStatus)) {
            throw new BusinessException(400,
                    "資産ステータス遷移が許可されていません: " + fromStatus + " -> DISPOSED");
        }
        int updated = assetMapper.updateStatusWithCas(assetId, fromStatus, "DISPOSED", asset.getVersion());
        if (updated == 0) {
            throw new BusinessException(409, "資産情報が他で更新されました。再読み込みしてください。");
        }

        assetEventService.recordEvent(
                assetId,
                "DISPOSED",
                actorUserId,
                null,
                null,
                fromStatus,
                "DISPOSED",
                evidenceDocId,
                "資産を廃棄処分としました: " + (StringUtils.hasText(reason) ? reason : "通常廃棄"),
                null
        );

        return assetMapper.selectById(assetId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Asset reportLost(Long assetId, String incidentDetails, Long actorUserId, Long evidenceDocId) {
        Asset asset = assetMapper.selectByIdForUpdate(assetId);
        if (asset == null) {
            throw new BusinessException("指定された資産が見つかりません。");
        }

        String fromStatus = asset.getStatus();
        if (AssetStatusPolicy.LOST.equals(fromStatus)) {
            assetLostIncidentService.createInitial(assetId, incidentDetails, actorUserId, evidenceDocId);
            return assetMapper.selectById(assetId);
        }
        assertAllowedStatus(fromStatus);
        int updated = assetMapper.updateStatusWithCas(assetId, fromStatus, AssetStatusPolicy.LOST, asset.getVersion());
        if (updated == 0) {
            throw new BusinessException(409, "資産情報が他で更新されました。再読み込みしてください。");
        }

        assetEventService.recordEvent(
                assetId,
                "REPORTED_LOST",
                actorUserId,
                null,
                null,
                fromStatus,
                "LOST",
                evidenceDocId,
                "資産の紛失が報告されました: " + (StringUtils.hasText(incidentDetails) ? incidentDetails : "詳細未入力"),
                incidentDetails
        );

        // LOST遷移、インシデント台帳、緊急通知outboxを同一transactionで確定する。
        assetLostIncidentService.createInitial(assetId, incidentDetails, actorUserId, evidenceDocId);

        return assetMapper.selectById(assetId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Asset restoreToStock(Long assetId, String reason, Long actorUserId, Long evidenceDocId) {
        Asset asset = assetMapper.selectByIdForUpdate(assetId);
        if (asset == null) {
            throw new BusinessException("指定された資産が見つかりません。");
        }
        String fromStatus = asset.getStatus();
        if (!Set.of(AssetStatusPolicy.UNDER_MAINTENANCE, AssetStatusPolicy.RESERVED).contains(fromStatus)) {
            throw new BusinessException(400,
                    "保守完了・予約取消で保管中へ戻せるのはUNDER_MAINTENANCEまたはRESERVEDだけです。");
        }
        int updated = assetMapper.updateStatusWithCas(
                assetId, fromStatus, AssetStatusPolicy.IN_STOCK, asset.getVersion());
        if (updated == 0) {
            throw new BusinessException(409, "資産情報が他で更新されました。再読み込みしてください。");
        }
        String eventType = AssetStatusPolicy.UNDER_MAINTENANCE.equals(fromStatus)
                ? "REPAIRED" : "RESERVATION_CANCELLED";
        assetEventService.recordEvent(
                assetId,
                eventType,
                actorUserId,
                null,
                null,
                fromStatus,
                AssetStatusPolicy.IN_STOCK,
                evidenceDocId,
                "資産を保管中へ戻しました: " + (StringUtils.hasText(reason) ? reason : "専用処理"),
                null);
        return assetMapper.selectById(assetId);
    }

    @Override
    public IPage<Asset> searchAssets(int page, int size, String keyword, String category, String status, Long ownerCompanyId) {
        return searchAssetsScoped(page, size, keyword, category, status, ownerCompanyId, null);
    }

    @Override
    public IPage<Asset> searchAssetsScoped(int page, int size, String keyword, String category, String status,
                                           Long ownerCompanyId, List<Long> accessibleAssetIds) {
        Page<Asset> pageable = new Page<>(page, size);
        LambdaQueryWrapper<Asset> wrapper = new LambdaQueryWrapper<>();

        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(Asset::getAssetTag, kw)
                    .or().like(Asset::getAssetName, kw)
                    .or().like(Asset::getSerialNo, kw)
                    .or().like(Asset::getLocation, kw));
        }
        if (StringUtils.hasText(category)) {
            wrapper.eq(Asset::getCategory, category);
        }
        if (StringUtils.hasText(status)) {
            wrapper.eq(Asset::getStatus, status);
        }
        if (ownerCompanyId != null) {
            wrapper.eq(Asset::getOwnerCompanyId, ownerCompanyId);
        }
        if (accessibleAssetIds != null) {
            if (accessibleAssetIds.isEmpty()) {
                wrapper.eq(Asset::getId, -1L);
            } else {
                wrapper.in(Asset::getId, accessibleAssetIds);
            }
        }

        wrapper.orderByDesc(Asset::getId);
        return assetMapper.selectPage(pageable, wrapper);
    }

    @Override
    public Asset getById(Long assetId) {
        return assetMapper.selectById(assetId);
    }

    @Override
    public Asset getByAssetTag(String assetTag) {
        if (!StringUtils.hasText(assetTag)) {
            return null;
        }
        return assetMapper.selectOne(new LambdaQueryWrapper<Asset>()
                .eq(Asset::getAssetTag, assetTag.trim()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void softDeleteAsset(Long assetId) {
        Asset current = assetMapper.selectByIdForUpdate(assetId);
        if (current == null) {
            return;
        }
        Long activeCount = assetAssignmentMapper.selectCount(new LambdaQueryWrapper<AssetAssignment>()
                .eq(AssetAssignment::getAssetId, assetId)
                .in(AssetAssignment::getStatus, "ACTIVE", "OVERDUE")
                .isNull(AssetAssignment::getActualReturnDate));
        if (activeCount != null && activeCount > 0) {
            throw new BusinessException(
                    "未返却貸与が存在する資産を論理削除することはできません（AS-R1.5(a)）。先に貸与を返却またはWAIVED処理してください。");
        }
        if (!"DISPOSED".equals(current.getStatus())) {
            throw new BusinessException("資産の論理削除はDISPOSED状態でのみ実行できます。廃棄は削除ではなく状態遷移として記録してください。");
        }
        assetMapper.deleteById(assetId);
        log.info("Asset soft-deleted: assetId={}", assetId);
    }
}
