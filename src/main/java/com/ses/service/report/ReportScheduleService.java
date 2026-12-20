package com.ses.service.report;

import com.ses.dto.report.ReportScheduleCreateRequest;
import com.ses.entity.ReportSchedule;

import java.util.List;

/** 管理レポートschedule管理。enabled変更はcontrollerの管理者境界で保護する。 */
public interface ReportScheduleService {
    List<ReportSchedule> list();
    ReportSchedule create(ReportScheduleCreateRequest request);
    /**
     * scheduleを有効化/無効化する。retry上限で自動停止した行（{@code enabled = 0}、{@code lastErrorCode =
     * SCHEDULE_RETRY_EXHAUSTED}）の有効化は手動再開として扱い、連続失敗回数を0へ戻して保持中のretryから再開させる。
     * それ以外の手動有効化で {@code nextRunAt} が過ぎていれば、有効化時点より後の次回へ
     * 計算し直す（停止中に過ぎた回を直後に補って実行・配布しない。#771）。
     * 未到来の {@code nextRunAt} は変えず、保持中の論理runがある行は保持した位置から再開する。
     * 手動停止では保持中の論理runが無い行の {@code nextRunAt} を未設定（null）にする。
     */
    ReportSchedule setEnabled(Long scheduleId, boolean enabled);
}
