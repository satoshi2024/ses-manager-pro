package com.ses.service.integration;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.entity.IntegrationConnection;

import java.util.List;
import java.util.function.Function;

public interface IntegrationConnectionService extends IService<IntegrationConnection> {

    /**
     * テナント/法人/プロバイダ/プロダクトから接続情報を取得する。
     */
    IntegrationConnection getConnection(String tenantId, Long legalEntityId, String provider, String product);

    /**
     * 存在しない場合は新規作成（DISCONNECTED）して取得する。
     */
    IntegrationConnection getOrCreateConnection(String tenantId, Long legalEntityId, String provider, String product);

    /**
     * トークン情報を暗号化して保存する。
     */
    void saveTokens(Long connectionId, IntegrationTokensDto tokens, Long companyId, String companyName, Long connectedBy);

    /**
     * トークン情報を復号して取得する。
     */
    IntegrationTokensDto getDecryptedTokens(Long connectionId);

    /**
     * トークン更新（Refresh）。同一接続への同時 401 発生時、1回のみ実行して新トークンを返す (token race guard)。
     */
    IntegrationTokensDto rotateTokens(Long connectionId, Function<IntegrationTokensDto, IntegrationTokensDto> refreshFn);

    /**
     * トークン強制更新 (401 障害復旧用)。有効期限に関わらず必ず最新トークンを取得・保存する。
     */
    IntegrationTokensDto forceRefreshToken(Long connectionId, Function<IntegrationTokensDto, IntegrationTokensDto> refreshFn);

    /**
     * トークン強制更新 (401 障害復旧・世代番号照合付き)。observedTokenVersion より DB 現在版が新しければ OAuth をスキップして最新トークンを返す。
     */
    IntegrationTokensDto forceRefreshToken(Long connectionId, Integer observedTokenVersion, Function<IntegrationTokensDto, IntegrationTokensDto> refreshFn);

    /**
     * 接続状態を更新する。
     */
    void updateStatus(Long connectionId, String status);

    /**
     * 接続解除のローカル後始末: 暗号化token・期限・接続者/日時を消しDISCONNECTEDにする。
     * 事業所ID・事業所名は再接続時の事業所binding確認のため残す（#1183）。
     */
    void clearTokens(Long connectionId);

    /**
     * トークン情報とバージョン番号を原子的に取得する。
     */
    com.ses.dto.accounting.TokenSnapshot getTokenSnapshot(Long connectionId);

    /**
     * テナント配下の接続一覧を取得する（秘密情報はマスク）。
     */
    List<IntegrationConnection> listConnections(String tenantId);

    /**
     * 許可法人集合に限定した接続一覧を取得する (R1-P1-06 / design §5.2)。
     * legal_entity_id IS NULL (全社共通) は常に含む。秘密情報はマスク。
     */
    List<IntegrationConnection> listConnectionsByLegalEntities(String tenantId, java.util.Set<Long> allowedLegalEntityIds);

    /**
     * tenant と許可法人集合に限定して接続を1件取得する (R1-P1-06)。権限外・不存在は null。
     * allowedLegalEntityIds が null の場合は tenant のみで判定 (管理者)。空集合は 0 件。
     */
    IntegrationConnection getByIdScoped(Long connectionId, String tenantId, java.util.Set<Long> allowedLegalEntityIds);

    /**
     * freeeが403を返したことを記録し、利用制限の可能性か権限誤りの確定かを返す（#1711）。
     * 初めての403は利用制限の可能性として接続の送信を約10分止め
     * {@link #FORBIDDEN_SUSPECTED} を返す。待った後の試行で再び403なら権限・プラン誤りと
     * 確定して {@link #FORBIDDEN_CONFIRMED} を返す。
     * 印は読み取りの403（FORBIDDEN_SUSPECT / FORBIDDEN_CONFIRMED）と書き込みの403
     * （FORBIDDEN_SUSPECT_WRITE / FORBIDDEN_CONFIRMED_WRITE）を分ける。書き込みの印は
     * 読み取りの成功では消えないため、送信前にGETが成功する処理でも待機後の送信403で
     * 権限誤りと確定できる。既に確定した印は反対側の403で上書きしない
     * （書き込み確定を読み取り確定へ落とすとGET成功で消えてしまうため）。
     *
     * @param write 403を受けたのが書き込み（送信・取消・消込）なら true、読み取りなら false
     */
    String registerForbidden(Long connectionId, boolean write);

    /**
     * 応答の理由から権限誤りとはっきり分かる403を、待たずに確定として記録する（#1711）。
     * 確定の印も読み取り（FORBIDDEN_CONFIRMED）と書き込み（FORBIDDEN_CONFIRMED_WRITE）を
     * 分ける。書き込みの印が既にあれば読み取りの確定で上書きしない。
     *
     * @param write 403を受けたのが書き込みなら true、読み取りなら false
     */
    void registerForbiddenConfirmed(Long connectionId, boolean write);

    /**
     * 成功した呼び出しで解けたと言える403の印だけを解除する（#1711）。
     * 読み取りの成功では読み取りの印（FORBIDDEN_SUSPECT / FORBIDDEN_CONFIRMED）だけを
     * 消し、書き込みの印は消さない（読み取りの権限があっても書き込みの権限が無いことが
     * あるため）。書き込みの成功では利用制限の疑い（両方）と書き込みの確定
     * （FORBIDDEN_CONFIRMED_WRITE）を消し、読み取りの確定は消さない。
     * 429の抑制はどちらでも解除しない（抑制中の成功でRetry-Afterより早く再開しない）。
     *
     * @param write 成功したのが書き込みなら true、読み取りなら false
     */
    void clearForbiddenSuspect(Long connectionId, boolean write);

    /** 送信抑制中なら解除予定時刻、そうでなければ null（#1711）。 */
    java.time.LocalDateTime sendSuspendedUntil(Long connectionId);

    /**
     * 429（レート制限）を受けたことを記録し、Retry-After の間この接続の送信を止める（#1716）。
     * 既により長い抑制がかかっていればそちらを優先する。権限確定・書き込みの印は
     * RATE_LIMITEDで上書きせず、期限だけ延ばす（上書きすると読み取りの成功等で印が消え、
     * 送信403が再び「初めての403」になって権限確定が遅れるため）。
     */
    void registerRateLimited(Long connectionId, int retryAfterSeconds);

    /**
     * 会計APIの呼び出しを1回数える（#1716）。当日の回数が設定した日次上限の
     * 設定割合を超えたら、管理者へ1日1回だけ通知する。
     */
    void recordApiCall(Long connectionId);

    String FORBIDDEN_SUSPECTED = "SUSPECTED";
    String FORBIDDEN_CONFIRMED = "CONFIRMED";
    /** 利用制限の403を受けたときに送信を止める秒数（公式仕様: 約10分で再び使える）。 */
    int FORBIDDEN_SUSPEND_SECONDS = 600;
    /** 403の印を付けてからこの秒数を超えたら、次の403は初回として扱い直す（#1711）。 */
    int FORBIDDEN_SUSPECT_STALE_SECONDS = 3600;
}
