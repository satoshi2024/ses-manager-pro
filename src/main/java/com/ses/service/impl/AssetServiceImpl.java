package com.ses.service.impl;

import com.ses.common.util.LikeEscape;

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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class AssetServiceImpl implements AssetService {

    private final AssetMapper assetMapper;
    private final AssetAssignmentMapper assetAssignmentMapper;
    private final AssetEventService assetEventService;
    private final AssetLostIncidentService assetLostIncidentService;
    private final AssetAssigneeNameResolver assigneeNameResolver;
    private final com.ses.service.AssetScopeService assetScopeService;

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
            throw BusinessException.of(400, "error.asset.assetTagRequired");
        }
        if (!StringUtils.hasText(asset.getAssetName())) {
            throw BusinessException.of(400, "error.asset.assetNameRequired");
        }
        if (!StringUtils.hasText(asset.getCategory())) {
            throw BusinessException.of(400, "error.asset.categoryRequired");
        }

        validateAssetFields(asset, true, true);

        // タグの一意性確認
        Asset existing = getByAssetTag(asset.getAssetTag().trim());
        if (existing != null) {
            throw BusinessException.of(400, "error.asset.assetTagDuplicate");
        }

        asset.setAssetTag(asset.getAssetTag().trim());
        String requestedStatus = StringUtils.hasText(asset.getStatus())
                ? AssetStatusPolicy.normalize(asset.getStatus()) : AssetStatusPolicy.IN_STOCK;
        if (!AssetStatusPolicy.IN_STOCK.equals(requestedStatus)) {
            throw BusinessException.of(400, "error.asset.createStatusInvalid");
        }
        asset.setStatus(AssetStatusPolicy.IN_STOCK);
        try {
            assetMapper.insert(asset);
        } catch (DuplicateKeyException duplicate) {
            // 二度押し・同時登録で事前確認をすり抜けた一意制約違反は500にせず重複として返す（#1162）
            throw BusinessException.of(400, "error.asset.assetTagDuplicate");
        }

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
            throw BusinessException.of(400, "error.asset.assetIdRequired");
        }
        Asset current = assetMapper.selectById(asset.getId());
        if (current == null) {
            throw BusinessException.of(404, "error.asset.notFound");
        }
        // #1693: 編集開始時の版を必須とし、現在の版と照合する。貸与・返却等で版が
        // 進んでいたら、古い画面の全項目で上書きせず409にする。
        if (!asset.getPresentAlwaysFields().contains("version") || asset.getVersion() == null) {
            throw BusinessException.of(400, "error.common.optimisticLock");
        }
        if (!java.util.Objects.equals(asset.getVersion(), current.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

        // タグ変更時の重複確認
        if (StringUtils.hasText(asset.getAssetTag()) && !asset.getAssetTag().trim().equals(current.getAssetTag())) {
            Asset tagHolder = getByAssetTag(asset.getAssetTag().trim());
            if (tagHolder != null && !tagHolder.getId().equals(asset.getId())) {
                throw BusinessException.of(400, "error.asset.assetTagDuplicate");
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
        try {
            if (assetMapper.updateById(current) != 1) {
                // 保存できていないのに成功表示・更新履歴を残さない（#1693）。
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } catch (DuplicateKeyException duplicate) {
            // タグ変更の競合も新規登録と同様に重複として返す（#1162）
            throw BusinessException.of(400, "error.asset.assetTagDuplicate");
        }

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
            throw BusinessException.of(400, "error.asset.dedicatedTransitionRequired");
        }

        Asset asset = assetMapper.selectByIdForUpdate(assetId);
        if (asset == null) {
            throw BusinessException.of(404, "error.asset.notFound");
        }

        String fromStatus = asset.getStatus();
        if (fromStatus.equals(normalizedToStatus)) {
            return asset;
        }

        assertAllowedTransition(fromStatus, normalizedToStatus);

        int updated = assetMapper.updateStatusWithCas(assetId, fromStatus, normalizedToStatus, asset.getVersion());
        if (updated == 0) {
            throw BusinessException.of(409, "error.asset.concurrentUpdate");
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
        // ALLOWED_VALUES は Set.of のため contains(null) が NPE になる。未指定は400で断る（#1191）。
        if (status == null || !AssetStatusPolicy.ALLOWED_VALUES.contains(status)) {
            throw BusinessException.of(400, "error.asset.statusInvalid");
        }
    }

    private void assertAllowedTransition(String fromStatus, String toStatus) {
        if (!AssetStatusPolicy.isAllowedGenericTransition(fromStatus, toStatus)) {
            throw BusinessException.of(400, "error.asset.statusTransitionInvalid");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Asset disposeAsset(Long assetId, String reason, Long actorUserId, Long evidenceDocId) {
        // 廃棄の理由は必須（#1277）。履歴の要約（255文字）に収まる長さに限る。
        if (!StringUtils.hasText(reason)) {
            throw BusinessException.of(400, "error.asset.disposeReasonRequired");
        }
        if (reason.strip().length() > 200) {
            throw BusinessException.of(400, "error.asset.disposeReasonTooLong");
        }
        Asset asset = assetMapper.selectByIdForUpdate(assetId);
        if (asset == null) {
            throw BusinessException.of(404, "error.asset.notFound");
        }
        if ("ASSIGNED".equals(asset.getStatus())) {
            throw BusinessException.of(400, "error.asset.disposeWhileAssigned");
        }

        String fromStatus = asset.getStatus();
        // 未返却貸与が残る資産は廃棄で貸与を自動免除（WAIVED）しない（#789 レビュー対応）。
        // 免除は承認済み例外申請（waiveAssignment）が必須であり、廃棄（管理者・HR）の
        // 2操作で退社ゲートの未返却端末を消せる形にしない。紛失・廃棄済み資産でも
        // waiveAssignment で閉じられるため、永久ブロックにはならない。既に廃棄済みで
        // 未返却貸与が残る旧データも同じ案内で止める（貸与を閉じた後の再実行は素通り）。
        if (hasActiveAssignment(assetId)) {
            throw BusinessException.of(400, "error.asset.disposeWithUnreturnedAssignment");
        }
        if (AssetStatusPolicy.DISPOSED.equals(fromStatus)) {
            return assetMapper.selectById(assetId);
        }
        if (!Set.of(AssetStatusPolicy.IN_STOCK, AssetStatusPolicy.LOST, AssetStatusPolicy.RESERVED)
                .contains(fromStatus)) {
            throw BusinessException.of(400, "error.asset.statusTransitionInvalid");
        }
        int updated = assetMapper.updateStatusWithCas(assetId, fromStatus, "DISPOSED", asset.getVersion());
        if (updated == 0) {
            throw BusinessException.of(409, "error.asset.concurrentUpdate");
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
                "資産を廃棄処分としました: " + reason.strip(),
                null
        );

        return assetMapper.selectById(assetId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Asset reportLost(Long assetId, String incidentDetails, Long actorUserId, Long evidenceDocId) {
        Asset asset = assetMapper.selectByIdForUpdate(assetId);
        if (asset == null) {
            throw BusinessException.of(404, "error.asset.notFound");
        }

        String fromStatus = asset.getStatus();
        if (AssetStatusPolicy.LOST.equals(fromStatus)) {
            assetLostIncidentService.createInitial(assetId, incidentDetails, actorUserId, evidenceDocId);
            return assetMapper.selectById(assetId);
        }
        // 廃棄済みは終端。紛失報告で LOST へ戻さない（#1004）。
        if (AssetStatusPolicy.DISPOSED.equals(fromStatus)) {
            throw BusinessException.of(400, "error.asset.disposedCannotReportLost");
        }
        assertAllowedStatus(fromStatus);
        int updated = assetMapper.updateStatusWithCas(assetId, fromStatus, AssetStatusPolicy.LOST, asset.getVersion());
        if (updated == 0) {
            throw BusinessException.of(409, "error.asset.concurrentUpdate");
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
            throw BusinessException.of(404, "error.asset.notFound");
        }
        String fromStatus = asset.getStatus();
        if (!Set.of(AssetStatusPolicy.UNDER_MAINTENANCE, AssetStatusPolicy.RESERVED,
                AssetStatusPolicy.LOST).contains(fromStatus)) {
            throw BusinessException.of(400, "error.asset.restoreStatusInvalid");
        }
        // 紛失後に発見された資産（#789）: 未返却貸与が残っていれば貸与中へ戻し、
        // 返却・免除の通常経路に乗せる。貸与が無ければ保管中へ戻す。
        String toStatus = AssetStatusPolicy.IN_STOCK;
        if (AssetStatusPolicy.LOST.equals(fromStatus) && hasActiveAssignment(assetId)) {
            toStatus = AssetStatusPolicy.ASSIGNED;
        }
        int updated = assetMapper.updateStatusWithCas(assetId, fromStatus, toStatus, asset.getVersion());
        if (updated == 0) {
            throw BusinessException.of(409, "error.asset.concurrentUpdate");
        }
        String eventType = AssetStatusPolicy.UNDER_MAINTENANCE.equals(fromStatus) ? "REPAIRED"
                : AssetStatusPolicy.LOST.equals(fromStatus) ? "FOUND" : "RESERVATION_CANCELLED";
        assetEventService.recordEvent(
                assetId,
                eventType,
                actorUserId,
                null,
                null,
                fromStatus,
                toStatus,
                evidenceDocId,
                "資産を保管中へ戻しました: " + (StringUtils.hasText(reason) ? reason : "専用処理"),
                null);
        return assetMapper.selectById(assetId);
    }

    private boolean hasActiveAssignment(Long assetId) {
        Long count = assetAssignmentMapper.selectCount(new LambdaQueryWrapper<AssetAssignment>()
                .eq(AssetAssignment::getAssetId, assetId)
                .in(AssetAssignment::getStatus, "ACTIVE", "OVERDUE")
                .isNull(AssetAssignment::getActualReturnDate));
        return count != null && count > 0;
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
            wrapper.and(w -> w.like(Asset::getAssetTag, LikeEscape.escape(kw))
                    .or().like(Asset::getAssetName, LikeEscape.escape(kw))
                    .or().like(Asset::getSerialNo, LikeEscape.escape(kw))
                    .or().like(Asset::getLocation, LikeEscape.escape(kw)));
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
    public void fillCurrentAssignees(List<Asset> assets) {
        if (assets == null || assets.isEmpty()) {
            return;
        }
        List<Long> assetIds = assets.stream().map(Asset::getId).filter(id -> id != null).distinct().toList();
        if (assetIds.isEmpty()) {
            return;
        }
        // 現在の貸与を一括取得する（ID集合は分割してIN句の肥大を防ぐ）。
        Map<Long, AssetAssignment> activeByAssetId = new HashMap<>();
        for (int from = 0; from < assetIds.size(); from += 500) {
            List<Long> chunk = assetIds.subList(from, Math.min(from + 500, assetIds.size()));
            for (AssetAssignment assignment : assetAssignmentMapper.selectActiveByAssetIds(chunk)) {
                // ORDER BY id DESC のため、同一資産に複数あれば最新を採用する。
                activeByAssetId.putIfAbsent(assignment.getAssetId(), assignment);
            }
        }
        if (activeByAssetId.isEmpty()) {
            return;
        }
        String role = com.ses.common.util.SecurityUtils.currentRole();
        Long actorUserId = com.ses.common.util.SecurityUtils.currentUserId();
        // 要員scopeは1回だけ解決する（null=全件）。scope外の要員名は解決自体を行わない。
        List<Long> accessibleEngineerIds = assetScopeService == null
                ? List.of() : assetScopeService.getAccessibleEngineerIds(role, actorUserId);
        Set<Long> accessibleEngineerIdSet = accessibleEngineerIds == null
                ? null : new HashSet<>(accessibleEngineerIds);
        // USER側も1回だけ解決する。行ごとに isAccessibleAssignee を呼ぶと
        // マネージャー配下（組織子孫展開含む）が USER 貸与先の行数分走る（#840）。
        Set<Long> accessibleUserIdSet = assetScopeService == null
                ? Set.of() : assetScopeService.getAccessibleUserIds(role, actorUserId);
        Set<AssetAssigneeNameResolver.AssigneeKey> visibleKeys = new HashSet<>();
        Map<Long, AssetAssignment> visibleByAssetId = new HashMap<>();
        for (Map.Entry<Long, AssetAssignment> entry : activeByAssetId.entrySet()) {
            AssetAssignment assignment = entry.getValue();
            boolean visible;
            if ("ENGINEER".equals(assignment.getAssigneeType())) {
                visible = accessibleEngineerIdSet == null
                        || accessibleEngineerIdSet.contains(assignment.getAssigneeId());
            } else if ("USER".equals(assignment.getAssigneeType())) {
                visible = assignment.getAssigneeId() != null
                        && (accessibleUserIdSet == null
                        || accessibleUserIdSet.contains(assignment.getAssigneeId()));
            } else {
                visible = false;
            }
            if (visible) {
                visibleByAssetId.put(entry.getKey(), assignment);
                visibleKeys.add(new AssetAssigneeNameResolver.AssigneeKey(
                        assignment.getAssigneeType(), assignment.getAssigneeId()));
            }
        }
        Map<AssetAssigneeNameResolver.AssigneeKey, String> names = assigneeNameResolver == null
                ? Map.of() : assigneeNameResolver.resolveAll(new ArrayList<>(visibleKeys));
        for (Asset asset : assets) {
            AssetAssignment assignment = visibleByAssetId.get(asset.getId());
            if (assignment == null) {
                continue;
            }
            asset.setCurrentAssigneeType(assignment.getAssigneeType());
            asset.setCurrentAssigneeName(names.get(new AssetAssigneeNameResolver.AssigneeKey(
                    assignment.getAssigneeType(), assignment.getAssigneeId())));
        }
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
            throw BusinessException.of(400, "error.asset.deleteWithActiveAssignment");
        }
        if (!"DISPOSED".equals(current.getStatus())) {
            throw BusinessException.of(400, "error.asset.deleteOnlyDisposed");
        }
        assetMapper.deleteById(assetId);
        log.info("Asset soft-deleted: assetId={}", assetId);
    }
}
