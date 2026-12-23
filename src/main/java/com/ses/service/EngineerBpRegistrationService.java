package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerBpAffiliation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Objects;

/**
 * BP要員の登録・編集を所属BPと同じトランザクションで保存する（#984）。
 * 所属の無いBP要員は、BP注文書・BP支払の宛先を決められず、発注コンプライアンスの検査もできない。
 */
@Service
@RequiredArgsConstructor
public class EngineerBpRegistrationService {

    public static final String EMPLOYMENT_TYPE_BP = "BP";

    private final EngineerService engineerService;
    private final EngineerBpAffiliationService affiliationService;

    @Transactional(rollbackFor = Exception.class)
    public void save(Engineer engineer, Long bpCompanyId) {
        requireCompany(bpCompanyId);
        engineerService.save(engineer);
        affiliationService.assignBpAffiliation(engineer.getId(), bpCompanyId, LocalDate.now(), null);
    }

    /**
     * BP要員の更新。雇用形態をBPへ変える編集では会社を必須にする。もともと所属の無いBP要員は、
     * 写真の差し替えなど所属と無関係な更新まで止めないよう必須にしない（詳細画面で警告する）。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean update(Engineer engineer, String previousEmploymentType, Long bpCompanyId) {
        LocalDate today = LocalDate.now();
        EngineerBpAffiliation active = affiliationService.getActiveAffiliationAsOf(engineer.getId(), today);
        if (active == null && !EMPLOYMENT_TYPE_BP.equals(previousEmploymentType)) {
            requireCompany(bpCompanyId);
        }
        boolean updated = engineerService.updateWithStatusGuard(engineer);
        if (bpCompanyId != null && (active == null || !Objects.equals(active.getBpCompanyId(), bpCompanyId))) {
            affiliationService.assignBpAffiliation(engineer.getId(), bpCompanyId, today, null);
        }
        return updated;
    }

    /**
     * BPから他の雇用形態へ変える更新（#1071）。要員の更新と同じトランザクションで
     * BP会社への所属を今日の前日までで終わらせ、自社雇用の期間がBP所属として残らないようにする。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean updateLeavingBp(Engineer engineer) {
        boolean updated = engineerService.updateWithStatusGuard(engineer);
        if (updated) {
            affiliationService.closeAffiliationsFrom(engineer.getId(), LocalDate.now());
        }
        return updated;
    }

    private static void requireCompany(Long bpCompanyId) {
        if (bpCompanyId == null) {
            throw BusinessException.of(400, "error.engineer.validation.bpCompanyRequired");
        }
    }
}
