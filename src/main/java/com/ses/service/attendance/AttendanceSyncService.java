package com.ses.service.attendance;

import com.ses.dto.attendance.sync.AttendanceSyncPersonDto;
import com.ses.dto.attendance.sync.AttendanceSyncResultDto;
import com.ses.dto.attendance.sync.AttendanceSyncRunDto;

import java.util.List;

import java.io.OutputStream;

/** 雇用勤怠の外部provider同期（S11 B1）。 */
public interface AttendanceSyncService {

    /**
     * 承認/締め済みの月次勤怠を外部へ冪等送信する。
     *
     * @param month 対象月（yyyy-MM）
     */
    AttendanceSyncResultDto syncPush(String month);

    /**
     * 外部updated_at cursorで差分を取得し、read-only照合用レコードとして登録する。
     * 締め済み・承認済み月への外部更新は拒否してfinding（t_overtime_followup＋通知）にする。
     *
     * @param month 対象月（yyyy-MM）
     */
    AttendanceSyncResultDto syncPull(String month);

    /** push＋pullの両方を実行する。 */
    AttendanceSyncResultDto syncAll(String month);

    /**
     * 人ごとの同期結果（#1714）。画面を開き直しても見え、送信後に勤怠が変わった人は
     * {@code resendRequired} で分かる。directionはpush / pull。
     */
    List<AttendanceSyncPersonDto> persons(String month, String direction);

    /**
     * 失敗・確認できていない・未完了（と送り直しが必要な）人だけを送り直す（#1714）。
     * directionはpush / pull / all。成功した人には送らない。
     */
    AttendanceSyncResultDto retryFailed(String month, String direction);

    /**
     * 同期を受け付けて裏のジョブとして登録する（#1715）。画面のリクエストの中で
     * 全員分を送らず、受付だけをしてすぐ返る。進み具合は {@link #latestRuns} と
     * {@link #persons} で見える。retryFailed=trueなら失敗・未完了の人だけを登録する。
     * 対象者がいなければ空を返す。
     */
    List<AttendanceSyncRunDto> enqueue(String month, String direction, boolean retryFailed);

    /** 期限が来た裏ジョブを実行する（Worker用。#1715）。処理した実行数を返す。 */
    int processDueRuns(int limit);

    /** 対象月の直近の実行（法人×方向ごと）と進み具合（#1714）。 */
    List<AttendanceSyncRunDto> latestRuns(String month);

    /** 最後の実行結果（error UI / status API用）。未実行なら空の結果を返す。 */
    AttendanceSyncResultDto lastResult();

    /** providerが利用可能か（freee未接続時はCSV経路を案内する）。 */
    boolean providerAvailable();

    /** 現在のprovider識別子（"mock" / "freee"）。 */
    String providerSource();

    /**
     * 本番（prod profile）で連携先が模擬連携（mock）のままのため、送信・照合取得を
     * 実行できない状態か（#1180）。mockはどこにも届かないため、本番で「送信成功」に
     * 見える事故を防ぐ。CSV出力は対象外。
     */
    default boolean mockBlockedInProduction() {
        return false;
    }

    /**
     * 承認/締め済みの月次勤怠をCSV出力する（G6 fallback。freee API利用不可時）。
     * 画面/APIと同じscope母集団を適用する。
     */
    void exportCsv(String month, OutputStream out);
}
