package com.ses.service.integration;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.entity.IntegrationJob;
import com.ses.entity.IntegrationJobEvent;

import java.util.List;

public interface IntegrationJobService extends IService<IntegrationJob> {

    /**
     * 結果不明の試行（タイムアウト・5xx等で外部へ反映されたか確定できない試行）を
     * ジョブイベントに残すときの種別。最後のエラーコードが待機超過等で上書きされても、
     * 結果不明の試行があったことを区別できるようにする。
     */
    String RESULT_UNKNOWN_EVENT = "RESULT_UNKNOWN";

    /**
     * 新規ジョブを登録する（Outboxパターン）。
     * 同一 idempotency_key で同一 payload_hash の再送は既存ジョブを返却。
     * 同一 idempotency_key で異なる payload_hash は拒否 (BusinessException)。
     */
    IntegrationJob createJob(Long connectionId, String jobType, String targetType, Long targetId,
                             String idempotencyKey, String payloadHash);

    /**
     * 新規ジョブをテナント・法人・組織スコープ付きで登録する。
     */
    IntegrationJob createJob(Long connectionId, String jobType, String targetType, Long targetId,
                             String idempotencyKey, String payloadHash,
                             String payloadSnapshot, String tenantId, Long legalEntityId, Long organizationId);


    /**
     * ジョブを RUNNING 状態に claim する (CAS更新)。
     * 成功した worker のみ job を取得、二重処理を防止。
     *
     * @return claim 成功時は更新後 Job、競合等で失敗時は null
     */
    IntegrationJob claimJob(Long jobId);

    /**
     * 実行成功を記録する。
     */
    void markSucceeded(Long jobId, String externalId, String providerRequestId, String safeDetail);

    /** プロバイダ応答の識別子を保持したまま成功へ遷移する。 */
    void markSucceededWithProviderMetadata(Long jobId, String externalId, String providerRequestId,
                                           String providerOperationId, String safeDetail);

    /** ローカル状態更新前にプロバイダ応答の識別子を記録する。 */
    void recordProviderMetadata(Long jobId, String externalId, String providerRequestId,
                                String providerOperationId);

    /**
     * 一時障害（429/5xx/timeout）による再試行待ちを記録する。
     */
    void markRetryable(Long jobId, String errorCode, String errorMessageSafe, int backoffSeconds);

    /**
     * 恒久障害（400/422 validation, 403 plan制限, 最大試行超過）を記録する。
     */
    void markFailed(Long jobId, String errorCode, String errorMessageSafe);

    /**
     * ジョブを取り消す。
     */
    void cancelJob(Long jobId, String reason);

    /**
     * システムの判断で未完了のジョブ（PENDING / RETRYABLE / RUNNING / FAILED）を取消す。
     * 呼出側が読んだジョブの状態・バージョンで照合し、その間に状態が変わっていれば取消さない（false）。
     * 利用者の取消（{@link #cancelJob}）と異なり、種別による拒否も例外もない（取消できたかを戻り値で返す）。
     *
     * @return 取消したとき true
     */
    boolean cancelBySystem(IntegrationJob job, String errorCode, String safeMessage);

    /**
     * 成功済みのジョブに要対応の印を付ける（状態は SUCCEEDED のまま。理由をエラーコード・安全メッセージと
     * 状態遷移イベント ACTION_REQUIRED に残す）。成功済みでなければ何もしない。
     *
     * @return 印を付けたとき true
     */
    boolean markActionRequired(Long jobId, String errorCode, String safeMessage);

    /**
     * 取消済みのジョブに要対応の印を付ける（状態は CANCELLED のまま。理由をエラーコード・安全メッセージと
     * 状態遷移イベント ACTION_REQUIRED に残す）。取消済みでなければ何もしない。
     * 送信中に取消されたが外部取引が残り、補償取消も登録できなかった場合に使う。
     *
     * @return 印を付けたとき true
     */
    boolean markCancelledActionRequired(Long jobId, String errorCode, String safeMessage);

    /**
     * 失敗/再試行可能ジョブを手動で再実行待ち（PENDING）に戻す。
     */
    void resetForManualRetry(Long jobId);

    /**
     * ジョブの状態遷移イベント一覧を取得する。
     */
    List<IntegrationJobEvent> listEvents(Long jobId);

    /**
     * 状態遷移イベントを記録する。
     */
    void recordJobEvent(Long jobId, String eventType, String detail, String reasonCode);

    /**
     * 対象エンティティに紐づく最新ジョブを取得する。
     */
    IntegrationJob getLatestJob(String targetType, Long targetId, String jobType);

    /**
     * idempotencyKey でジョブを取得する。
     */
    IntegrationJob getByIdempotencyKey(String idempotencyKey);

    /**
     * due な PENDING/RETRYABLE job を最大 limit 件取得する (ワーカー用)。
     * next_retry_at が null または <= now のものを対象とする。
     */
    List<IntegrationJob> listDueJobs(int limit);

    /**
     * lease timeout を超えた RUNNING ジョブを RETRYABLE に戻す。
     *
     * @param leaseMinutes この分数以上 RUNNING のままのジョブを対象とする
     * @return 回収件数
     */
    int recoverStaleRunningJobs(int leaseMinutes);

    /**
     * lease timeout を超えた RUNNING ジョブ一覧（回収前の照合用）。
     */
    List<IntegrationJob> listStaleRunningJobs(int leaseMinutes);
}
