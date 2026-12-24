package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.constant.AssetStatusPolicy;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Asset;
import com.ses.entity.AssetInventoryItem;
import com.ses.entity.AssetInventoryRun;
import com.ses.mapper.AssetInventoryItemMapper;
import com.ses.mapper.AssetInventoryRunMapper;
import com.ses.mapper.AssetMapper;
import com.ses.service.AssetEventService;
import com.ses.service.AssetInventoryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class AssetInventoryServiceImpl extends ServiceImpl<AssetInventoryRunMapper, AssetInventoryRun> implements AssetInventoryService {

    private final AssetInventoryRunMapper assetInventoryRunMapper;
    private final AssetInventoryItemMapper assetInventoryItemMapper;
    private final AssetMapper assetMapper;
    private final AssetEventService assetEventService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AssetInventoryRun startInventoryRun(String inventoryCode,
                                               String title,
                                               LocalDate targetDate,
                                               Long actorUserId) {
        if (!StringUtils.hasText(inventoryCode)) {
            throw new BusinessException("棚卸しコードは必須です。");
        }
        if (!StringUtils.hasText(title)) {
            throw new BusinessException("棚卸し名称は必須です。");
        }
        // DB列長（inventory_code VARCHAR(64) / title VARCHAR(128)）超過は400（#1251）。
        if (inventoryCode.trim().length() > 64) {
            throw BusinessException.of(400, "error.asset.inventory.validation.codeTooLong");
        }
        if (title.trim().length() > 128) {
            throw BusinessException.of(400, "error.asset.inventory.validation.titleTooLong");
        }
        if (targetDate == null) {
            targetDate = LocalDate.now();
        }

        AssetInventoryRun existing = getOne(new LambdaQueryWrapper<AssetInventoryRun>()
                .eq(AssetInventoryRun::getInventoryCode, inventoryCode.trim()), false);
        if (existing != null) {
            throw new BusinessException("棚卸しコード「" + inventoryCode + "」は既に使用されています。");
        }

        // 1. 保管中・貸与中・修理中の全有効資産を取得
        List<Asset> activeAssets = assetMapper.selectList(new LambdaQueryWrapper<Asset>()
                .ne(Asset::getStatus, "DISPOSED")
                .eq(Asset::getDeletedFlag, 0));

        AssetInventoryRun run = AssetInventoryRun.builder()
                .inventoryCode(inventoryCode.trim())
                .title(title)
                .targetDate(targetDate)
                .status("IN_PROGRESS")
                .totalAssets(activeAssets.size())
                .matchedCount(0)
                .discrepancyCount(0)
                .missingCount(0)
                .conductedBy(actorUserId)
                .build();
        save(run);

        // 2. 明細レコード生成
        for (Asset a : activeAssets) {
            AssetInventoryItem item = AssetInventoryItem.builder()
                    .inventoryRunId(run.getId())
                    .assetId(a.getId())
                    .expectedStatus(a.getStatus())
                    .expectedLocation(a.getLocation())
                    .discrepancyType("UNCHECKED")
                    .build();
            assetInventoryItemMapper.insert(item);
        }

        log.info("Inventory run started: code={}, totalAssets={}", inventoryCode, activeAssets.size());
        return run;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AssetInventoryItem recordItemCheck(Long itemId,
                                              String observedStatus,
                                              String observedLocation,
                                              String discrepancyType,
                                              String discrepancyReason,
                                              String resolutionAction,
                                              Long actorUserId) {
        // runを先にロックする。完了確定と明細更新のlock orderを一致させ、確定後の更新を防止する。
        AssetInventoryItem hint = assetInventoryItemMapper.selectById(itemId);
        if (hint == null) {
            throw BusinessException.of(404, "error.asset.inventory.itemNotFound");
        }
        AssetInventoryRun run = assetInventoryRunMapper.selectByIdForUpdate(hint.getInventoryRunId());
        AssetInventoryItem item = assetInventoryItemMapper.selectByIdForUpdate(itemId);
        if (item == null) {
            throw BusinessException.of(404, "error.asset.inventory.itemNotFound");
        }
        if (run == null) {
            throw BusinessException.of(404, "error.asset.inventory.runNotFound");
        }
        if ("COMPLETED".equals(run.getStatus())) {
            throw BusinessException.of(409, "error.asset.inventory.completedRunItem");
        }

        String normalizedObservedStatus = AssetStatusPolicy.normalize(observedStatus);
        if (!AssetStatusPolicy.ALLOWED_VALUES.contains(normalizedObservedStatus)) {
            throw new BusinessException(400,
                    "実地確認ステータスが不正です。許可値: " + AssetStatusPolicy.ALLOWED_VALUES);
        }

        if (!StringUtils.hasText(discrepancyType)) {
            discrepancyType = "MATCH";
        }
        // 差異区分は許容値のみ（長すぎる文字・未知値はDBエラー500にせず400。#1251）。
        if (!java.util.Set.of("UNCHECKED", "MATCH", "DISCREPANCY", "MISSING", "UNREGISTERED")
                .contains(discrepancyType)) {
            throw BusinessException.of(400, "error.asset.inventory.validation.discrepancyTypeInvalid");
        }
        // DB列長超過は400（observed_location VARCHAR(128) / 理由・是正措置 VARCHAR(500)。#1251）。
        if (observedLocation != null && observedLocation.length() > 128) {
            throw BusinessException.of(400, "error.asset.inventory.validation.observedLocationTooLong");
        }
        if (discrepancyReason != null && discrepancyReason.length() > 500) {
            throw BusinessException.of(400, "error.asset.inventory.validation.discrepancyReasonTooLong");
        }
        if (resolutionAction != null && resolutionAction.length() > 500) {
            throw BusinessException.of(400, "error.asset.inventory.validation.resolutionActionTooLong");
        }

        item.setObservedStatus(normalizedObservedStatus);
        item.setObservedLocation(observedLocation);
        item.setDiscrepancyType(discrepancyType);
        item.setDiscrepancyReason(discrepancyReason);
        item.setResolutionAction(resolutionAction);
        item.setCheckedBy(actorUserId);
        item.setCheckedAt(LocalDateTime.now());
        assetInventoryItemMapper.updateById(item);

        return item;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AssetInventoryRun completeInventoryRun(Long runId, Long actorUserId) {
        // 明細更新と同じrun行を先にロックする。二重確定と確定中の明細変更を直列化する。
        AssetInventoryRun run = assetInventoryRunMapper.selectByIdForUpdate(runId);
        if (run == null) {
            throw BusinessException.of(404, "error.asset.inventory.runNotFound");
        }
        if ("COMPLETED".equals(run.getStatus())) {
            throw BusinessException.of(409, "error.asset.inventory.alreadyCompleted");
        }

        // 明細の集計。未確認が残る棚卸しは確定できない（#1159。未確認を
        // 所在不明として数えて確定してしまうと、後から直せない）。
        List<AssetInventoryItem> items = assetInventoryItemMapper.selectByRunId(runId);
        long unchecked = items.stream()
                .filter(item -> item.getDiscrepancyType() == null
                        || "UNCHECKED".equals(item.getDiscrepancyType()))
                .count();
        if (unchecked > 0) {
            throw BusinessException.of(409, "error.asset.inventory.uncheckedRemain", unchecked);
        }
        int matched = 0;
        int discrepancy = 0;
        int missing = 0;

        for (AssetInventoryItem item : items) {
            String type = item.getDiscrepancyType();
            if ("MATCH".equals(type)) {
                matched++;
            } else if ("DISCREPANCY".equals(type) || "UNREGISTERED".equals(type)) {
                discrepancy++;
            } else if ("MISSING".equals(type)) {
                missing++;
            }
            // 所在不明と確定した資産は台帳でも貸出不可（紛失）にする（#1159補足）。
            // 貸与中（ASSIGNED）は返却・免除の手続が残るため状態を変えない。
            if (("MISSING".equals(type) || "LOST".equals(item.getObservedStatus()))
                    && item.getAssetId() != null) {
                assetMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Asset>()
                        .eq(Asset::getId, item.getAssetId())
                        .in(Asset::getStatus, "IN_STOCK", "RESERVED", "UNDER_MAINTENANCE")
                        .set(Asset::getStatus, "LOST"));
            }
        }

        run.setStatus("COMPLETED");
        run.setMatchedCount(matched);
        run.setDiscrepancyCount(discrepancy);
        run.setMissingCount(missing);
        run.setCompletedAt(LocalDateTime.now());
        updateById(run);

        log.info("Inventory run completed: id={}, matched={}, discrepancy={}, missing={}",
                runId, matched, discrepancy, missing);
        return run;
    }

    @Override
    public List<AssetInventoryItem> getItemsByRunId(Long runId) {
        List<AssetInventoryItem> items = assetInventoryItemMapper.selectByRunId(runId);
        // 資産タグ・名称を詰める（#297。内部IDだけでは台帳と対応がつかない）。
        java.util.Set<Long> assetIds = new java.util.HashSet<>();
        for (AssetInventoryItem item : items) {
            if (item.getAssetId() != null) {
                assetIds.add(item.getAssetId());
            }
        }
        if (!assetIds.isEmpty()) {
            java.util.Map<Long, com.ses.entity.Asset> assetsById = new java.util.HashMap<>();
            for (com.ses.entity.Asset asset : assetMapper.selectBatchIds(assetIds)) {
                assetsById.put(asset.getId(), asset);
            }
            for (AssetInventoryItem item : items) {
                com.ses.entity.Asset asset = assetsById.get(item.getAssetId());
                if (asset != null) {
                    item.setAssetTag(asset.getAssetTag());
                    item.setAssetName(asset.getAssetName());
                }
            }
        }
        return items;
    }

    @Override
    public IPage<AssetInventoryRun> searchRuns(int page, int size, String status) {
        Page<AssetInventoryRun> pageable = new Page<>(page, size);
        LambdaQueryWrapper<AssetInventoryRun> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(status)) {
            wrapper.eq(AssetInventoryRun::getStatus, status);
        }
        wrapper.orderByDesc(AssetInventoryRun::getId);
        return page(pageable, wrapper);
    }
}
