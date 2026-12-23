package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.entity.BpCompany;
import com.ses.entity.EngineerBpAffiliation;
import com.ses.mapper.EngineerBpAffiliationMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.EngineerBpAffiliationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

@Service
@RequiredArgsConstructor
public class EngineerBpAffiliationServiceImpl extends ServiceImpl<EngineerBpAffiliationMapper, EngineerBpAffiliation> implements EngineerBpAffiliationService {

    private final EngineerMapper engineerMapper;
    private final BpCompanyService bpCompanyService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EngineerBpAffiliation assignBpAffiliation(Long engineerId, Long bpCompanyId, LocalDate validFrom, LocalDate validTo) {
        if (engineerId == null || validFrom == null) {
            throw new BusinessException(400, "要員IDおよび開始日付は必須です");
        }
        if (bpCompanyId == null) {
            throw new BusinessException(400, "BP会社IDは必須です");
        }
        if (validTo != null && validFrom.isAfter(validTo)) {
            throw new BusinessException(400, "開始日は終了日以前を指定してください");
        }
        // 不存在の要員・BP会社への所属（孤児行）を作らせない。
        // 要員は論理削除済みも selectById で返らないため、存在＝有効。
        // 要員行をlockして同一要員の所属変更を直列化する（同時実行で区間が重ならないため。#1002）。
        if (engineerMapper.selectByIdForUpdate(engineerId) == null) {
            throw new BusinessException(404, "要員が見つかりません: " + engineerId);
        }
        // 会社は存在＋営業データ範囲（担当外は404）を確認し、
        // 取引停止・停止中の会社への新規所属は付け替え先として認めない
        // （BP紐付けの既存判定と同じく、非ACTIVEは404に倒す）。
        BpCompany company = bpCompanyService.requireAccessibleBpCompany(bpCompanyId);
        if (!"ACTIVE".equals(company.getStatus())) {
            throw new BusinessException(404, "BP会社が見つかりません: " + bpCompanyId);
        }

        // 同一日開始: 原地更新（過去へ分割しない）。
        // ただし前区間が開いたまま残っている旧データは前日で閉じ、無期限の指定は
        // 後続区間の開始前日で打ち切る（2社同時所属の履歴を作らない。#1002）。
        LambdaQueryWrapper<EngineerBpAffiliation> sameStartWrapper = new LambdaQueryWrapper<>();
        sameStartWrapper.eq(EngineerBpAffiliation::getEngineerId, engineerId)
                .eq(EngineerBpAffiliation::getValidFrom, validFrom);
        EngineerBpAffiliation sameStart = this.getOne(sameStartWrapper, false);
        if (sameStart != null) {
            closeOverlappingBefore(engineerId, validFrom);
            LocalDate cappedEnd = validTo;
            if (cappedEnd == null) {
                EngineerBpAffiliation later = laterAffiliation(engineerId, validFrom);
                if (later != null) {
                    cappedEnd = later.getValidFrom().minusDays(1);
                }
            }
            sameStart.setBpCompanyId(bpCompanyId);
            sameStart.setValidTo(cappedEnd);
            this.updateById(sameStart);
            return sameStart;
        }

        // 未来の乗換予約も遡及・即時登録も同じ区間代数で扱う: 既存区間を分割し、
        // 重複区間を作らない。未来開始でも前区間は開始前日で閉じる（#1002。
        // 以前は未来行を追加するだけで前区間が開いたまま残り、2行とも終了日なしになった）。
        // 無期限の新規区間は、後続の既存所属が始まる前日までで打ち切る。
        LocalDate effectiveEnd = validTo;
        if (effectiveEnd == null) {
            EngineerBpAffiliation later = laterAffiliation(engineerId, validFrom);
            if (later != null) {
                effectiveEnd = later.getValidFrom().minusDays(1);
            }
        }

        LambdaQueryWrapper<EngineerBpAffiliation> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(EngineerBpAffiliation::getEngineerId, engineerId)
                .and(w -> w.isNull(EngineerBpAffiliation::getValidTo)
                        .or().ge(EngineerBpAffiliation::getValidTo, validFrom));
        if (effectiveEnd != null) {
            wrapper.le(EngineerBpAffiliation::getValidFrom, effectiveEnd);
        }
        wrapper.orderByAsc(EngineerBpAffiliation::getValidFrom);
        List<EngineerBpAffiliation> overlapping = this.list(wrapper);

        for (EngineerBpAffiliation existing : overlapping) {
            if (existing.getValidFrom().isBefore(validFrom)) {
                // 左側の未被覆区間だけを残して旧区間を閉じる
                LocalDate originalEnd = existing.getValidTo();
                existing.setValidTo(validFrom.minusDays(1));
                this.updateById(existing);
                // 右側の未被覆区間（呼び出し側で有効期限 validTo が明示された場合に残る尻尾）を別行として維持する
                if (validTo != null
                        && (originalEnd == null || originalEnd.isAfter(validTo))) {
                    saveAffiliation(existing.getEngineerId(), existing.getBpCompanyId(),
                            validTo.plusDays(1), originalEnd);
                }
            } else {
                // 新区間の中に開始する既存行: 未被覆の尻尾だけを残す
                if (effectiveEnd != null && existing.getValidTo() != null
                        && existing.getValidTo().isAfter(effectiveEnd)) {
                    existing.setValidFrom(effectiveEnd.plusDays(1));
                    this.updateById(existing);
                }
                // 完全に被覆される既存行はそのまま残す（後続区間がasOf解決時に優先される）
            }
        }

        LocalDate finalEnd = validTo != null ? validTo : effectiveEnd;
        return saveAffiliation(engineerId, bpCompanyId, validFrom, finalEnd);
    }

    /** {@code validFrom} より後に始まる最も近い所属（無ければ null）。 */
    private EngineerBpAffiliation laterAffiliation(Long engineerId, LocalDate validFrom) {
        LambdaQueryWrapper<EngineerBpAffiliation> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(EngineerBpAffiliation::getEngineerId, engineerId)
                .gt(EngineerBpAffiliation::getValidFrom, validFrom)
                .orderByAsc(EngineerBpAffiliation::getValidFrom)
                .last("LIMIT 1");
        return this.getOne(wrapper, false);
    }

    /** {@code validFrom} より前に始まってその日以降まで開いている区間を前日で閉じる。 */
    private void closeOverlappingBefore(Long engineerId, LocalDate validFrom) {
        LambdaQueryWrapper<EngineerBpAffiliation> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(EngineerBpAffiliation::getEngineerId, engineerId)
                .lt(EngineerBpAffiliation::getValidFrom, validFrom)
                .and(w -> w.isNull(EngineerBpAffiliation::getValidTo)
                        .or().ge(EngineerBpAffiliation::getValidTo, validFrom));
        for (EngineerBpAffiliation existing : this.list(wrapper)) {
            existing.setValidTo(validFrom.minusDays(1));
            this.updateById(existing);
        }
    }

    private EngineerBpAffiliation saveAffiliation(Long engineerId, Long bpCompanyId, LocalDate validFrom, LocalDate validTo) {
        EngineerBpAffiliation newAffiliation = EngineerBpAffiliation.builder()
                .tenantId(1L)
                .engineerId(engineerId)
                .bpCompanyId(bpCompanyId)
                .validFrom(validFrom)
                .validTo(validTo)
                .build();

        this.save(newAffiliation);
        return newAffiliation;
    }

    @Override
    public EngineerBpAffiliation getActiveAffiliationAsOf(Long engineerId, LocalDate targetDate) {
        if (engineerId == null || targetDate == null) {
            return null;
        }

        LambdaQueryWrapper<EngineerBpAffiliation> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(EngineerBpAffiliation::getEngineerId, engineerId)
                .le(EngineerBpAffiliation::getValidFrom, targetDate)
                .and(w -> w.isNull(EngineerBpAffiliation::getValidTo).or().ge(EngineerBpAffiliation::getValidTo, targetDate))
                .orderByDesc(EngineerBpAffiliation::getValidFrom)
                .orderByDesc(EngineerBpAffiliation::getId);

        List<EngineerBpAffiliation> list = this.list(wrapper);
        return list.isEmpty() ? null : list.get(0);
    }

    @Override
    public List<EngineerBpAffiliation> getAffiliationHistory(Long engineerId) {
        LambdaQueryWrapper<EngineerBpAffiliation> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(EngineerBpAffiliation::getEngineerId, engineerId)
                .orderByDesc(EngineerBpAffiliation::getValidFrom);
        return this.list(wrapper);
    }

    @Override
    public List<com.ses.dto.engineer.EngineerBpAffiliationDto> listHistoryWithCompanyName(Long engineerId) {
        List<EngineerBpAffiliation> history = getAffiliationHistory(engineerId);
        if (history.isEmpty()) {
            return List.of();
        }
        java.util.Map<Long, String> names = new java.util.HashMap<>();
        bpCompanyService.listByIds(history.stream().map(EngineerBpAffiliation::getBpCompanyId).distinct().toList())
                .forEach(company -> names.put(company.getId(), company.getLegalName()));
        EngineerBpAffiliation active = getActiveAffiliationAsOf(engineerId, LocalDate.now());
        return history.stream()
                .map(a -> new com.ses.dto.engineer.EngineerBpAffiliationDto(a.getId(), a.getBpCompanyId(),
                        names.get(a.getBpCompanyId()), a.getValidFrom(), a.getValidTo(),
                        active != null && active.getId().equals(a.getId())))
                .toList();
    }

    @Override
    public List<com.ses.dto.common.OptionDto> listCompanyOptions() {
        Long tenantId = legacyBpTenantId(
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (tenantId == null) {
            return List.of();
        }
        return bpCompanyService.searchBpCompanies(null, null, "ACTIVE", 1, 500, tenantId).getRecords().stream()
                .map(c -> new com.ses.dto.common.OptionDto(c.getId(), c.getLegalName()))
                .toList();
    }

    /** BP会社のtenant_idは数値（legacy）。BpAvailabilityApiController と同じ対応付け。 */
    private static Long legacyBpTenantId(String tenantId) {
        if ("default".equals(tenantId)) {
            return 1L;
        }
        try {
            return Long.valueOf(tenantId);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
