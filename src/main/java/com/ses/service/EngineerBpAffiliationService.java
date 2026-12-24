package com.ses.service;

import com.ses.entity.EngineerBpAffiliation;

import java.time.LocalDate;
import java.util.List;

public interface EngineerBpAffiliationService {

    /**
     * 要員のBP所属を登録・更新する（期間代数ルール適用）。
     */
    EngineerBpAffiliation assignBpAffiliation(Long engineerId, Long bpCompanyId, LocalDate validFrom, LocalDate validTo);

    /**
     * BPでなくなった要員の所属を終わらせる（#1071）。{@code endDate} より前に始まった所属は
     * 前日で閉じ、{@code endDate} 以後に始まる所属（当日から始まる行・未来の乗換予約）は
     * 期間を反転させないよう論理削除する。過去に終わった履歴は変えない。
     */
    void closeAffiliationsFrom(Long engineerId, LocalDate endDate);

    /**
     * 指定日付時点での要員のBP所属を取得する。
     */
    EngineerBpAffiliation getActiveAffiliationAsOf(Long engineerId, LocalDate targetDate);

    /**
     * 要員の所属履歴一覧を取得する。
     */
    List<EngineerBpAffiliation> getAffiliationHistory(Long engineerId);

    /** 所属履歴に会社名と「今日時点で有効か」を付けて返す（新しい順）。 */
    List<com.ses.dto.engineer.EngineerBpAffiliationDto> listHistoryWithCompanyName(Long engineerId);

    /** 所属先に選べるBP会社（同一tenant・ACTIVE・営業データ範囲内）。 */
    List<com.ses.dto.common.OptionDto> listCompanyOptions();
}
