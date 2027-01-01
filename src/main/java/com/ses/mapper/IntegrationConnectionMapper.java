package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.IntegrationConnection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface IntegrationConnectionMapper extends BaseMapper<IntegrationConnection> {

    @Select("SELECT * FROM m_integration_connection WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    IntegrationConnection selectForUpdate(@Param("id") Long id);

    /** Step 3 完了用: token確定・リース解放 (Fencing CAS — token_version と refresh_lease_token を同時照合) */
    @Update("UPDATE m_integration_connection " +
            "SET encrypted_tokens = #{encryptedTokens}, expires_at = #{expiresAt}, " +
            "    status = #{status}, last_refreshed_at = #{lastRefreshedAt}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND deleted_flag = 0")
    int updateTokensCas(@Param("id") Long id,
                        @Param("version") int version,
                        @Param("encryptedTokens") String encryptedTokens,
                        @Param("expiresAt") LocalDateTime expiresAt,
                        @Param("status") String status,
                        @Param("lastRefreshedAt") LocalDateTime lastRefreshedAt);

    /**
     * Step 1: リース獲得 CAS。
     * <ul>
     *   <li>条件: token_version = observedTokenVersion かつリース失効済み or 未保有</li>
     *   <li>成功 (1件更新): リース獲得。呼び出し元は即コミット後に HTTP へ進む。</li>
     *   <li>失敗 (0件更新): 他ノードがリース保有中。再読込して待機。</li>
     * </ul>
     */
    @Update("UPDATE m_integration_connection " +
            "SET refresh_lease_token = #{leaseToken}, " +
            "    refresh_lease_expires_at = #{leaseExpiresAt}, " +
            "    version = version + 1, updated_at = #{now} " +
            "WHERE id = #{id} " +
            "  AND token_version = #{observedTokenVersion} " +
            "  AND (refresh_lease_expires_at IS NULL OR refresh_lease_expires_at <= #{now}) " +
            "  AND deleted_flag = 0")
    int claimRefreshLeaseCas(@Param("id") Long id,
                             @Param("observedTokenVersion") int observedTokenVersion,
                             @Param("leaseToken") String leaseToken,
                             @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt,
                             @Param("now") LocalDateTime now);

    /**
     * Step 3: 新トークン確定 Fencing CAS。
     * <ul>
     *   <li>条件: token_version = observedTokenVersion かつ refresh_lease_token = workerUuid</li>
     *   <li>成功: トークン確定、token_version インクリメント、リース解放。</li>
     *   <li>失敗: タイムアウト等でリースが他ノードに奪われた場合。新トークンを破棄して再読込。</li>
     * </ul>
     */
    @Update("UPDATE m_integration_connection " +
            "SET encrypted_tokens = #{encryptedTokens}, " +
            "    expires_at = #{expiresAt}, " +
            "    last_refreshed_at = #{now}, " +
            "    token_version = token_version + 1, " +
            "    status = 'CONNECTED', " +
            "    refresh_lease_token = NULL, " +
            "    refresh_lease_expires_at = NULL, " +
            "    version = version + 1, updated_at = #{now} " +
            "WHERE id = #{id} " +
            "  AND token_version = #{observedTokenVersion} " +
            "  AND refresh_lease_token = #{leaseToken} " +
            "  AND deleted_flag = 0")
    int commitRefreshTokenCas(@Param("id") Long id,
                              @Param("observedTokenVersion") int observedTokenVersion,
                              @Param("leaseToken") String leaseToken,
                              @Param("encryptedTokens") String encryptedTokens,
                              @Param("expiresAt") LocalDateTime expiresAt,
                              @Param("now") LocalDateTime now);

    /**
     * 再読込 (non-locking): Step 1 失敗後に最新 token_version とリース状態を確認する。
     */
    @Select("SELECT * FROM m_integration_connection WHERE id = #{id} AND deleted_flag = 0")
    IntegrationConnection selectCurrentState(@Param("id") Long id);

    /**
     * REAUTH_REQUIRED 設定（CAS）: invalid_grant 等でリフレッシュトークンが失効した場合。
     * 更新を始めた時点の token_version とリースがそのままのときだけ遷移する。
     * 途中で接続し直されていたら0件となり、新しい接続を再認証必要にしない（#1710）。
     */
    @Update("UPDATE m_integration_connection " +
            "SET status = 'REAUTH_REQUIRED', " +
            "    refresh_lease_token = NULL, " +
            "    refresh_lease_expires_at = NULL, " +
            "    version = version + 1, updated_at = #{now} " +
            "WHERE id = #{id} AND token_version = #{observedTokenVersion} " +
            "  AND refresh_lease_token = #{leaseToken} AND deleted_flag = 0")
    int markReauthRequiredCas(@Param("id") Long id,
                              @Param("observedTokenVersion") int observedTokenVersion,
                              @Param("leaseToken") String leaseToken,
                              @Param("now") LocalDateTime now);

    /** 自分のリースだけを解放する（一時的な更新失敗・結果なしの場合。#1710）。 */
    @Update("UPDATE m_integration_connection " +
            "SET refresh_lease_token = NULL, refresh_lease_expires_at = NULL, " +
            "    version = version + 1, updated_at = #{now} " +
            "WHERE id = #{id} AND refresh_lease_token = #{leaseToken} AND deleted_flag = 0")
    int releaseRefreshLeaseCas(@Param("id") Long id,
                               @Param("leaseToken") String leaseToken,
                               @Param("now") LocalDateTime now);

    /** 接続ごとの送信抑制を設定する（#1711）。versionは進めない（接続し直しの保存CASと競合させない）。 */
    @Update("UPDATE m_integration_connection SET send_suspended_until = #{until}, "
            + "send_suspension_kind = #{kind}, updated_at = #{now} "
            + "WHERE id = #{id} AND deleted_flag = 0")
    int suspendSending(@Param("id") Long id,
                       @Param("kind") String kind,
                       @Param("until") LocalDateTime until,
                       @Param("now") LocalDateTime now);

    /**
     * 読み取りの成功で解除してよい403の印だけを解除する（#1711）。
     * 読み取りの利用制限の疑い（FORBIDDEN_SUSPECT）と読み取りの権限確定
     * （FORBIDDEN_CONFIRMED）はGET成功で解けたと言えるため消す。書き込みの印
     * （FORBIDDEN_SUSPECT_WRITE / FORBIDDEN_CONFIRMED_WRITE）は読み取り権限だけでは
     * 解けたと言えないため残す。429の抑制（RATE_LIMITED）も、抑制中に成功した
     * 読み取りでRetry-Afterより早く送信を再開しないよう残す。
     */
    @Update("UPDATE m_integration_connection SET send_suspended_until = NULL, "
            + "send_suspension_kind = NULL, updated_at = #{now} "
            + "WHERE id = #{id} AND send_suspension_kind IN ('FORBIDDEN_SUSPECT', 'FORBIDDEN_CONFIRMED') "
            + "AND deleted_flag = 0")
    int clearReadForbiddenSending(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 書き込みの成功で解除してよい403の印を解除する（#1711）。
     * 利用制限の疑いは読み取り・書き込みとも、書き込みが通れば解けているため消す。
     * 権限確定は書き込みの確定（FORBIDDEN_CONFIRMED_WRITE）だけを消し、読み取りの
     * 確定（FORBIDDEN_CONFIRMED）はGET成功でだけ消す（書き込み権限があっても
     * 読み取り権限が無いことがあるため）。429の抑制も残す（読み取り側と同じ理由）。
     */
    @Update("UPDATE m_integration_connection SET send_suspended_until = NULL, "
            + "send_suspension_kind = NULL, updated_at = #{now} "
            + "WHERE id = #{id} AND send_suspension_kind IN "
            + "('FORBIDDEN_SUSPECT', 'FORBIDDEN_SUSPECT_WRITE', 'FORBIDDEN_CONFIRMED_WRITE') "
            + "AND deleted_flag = 0")
    int clearWriteForbiddenSending(@Param("id") Long id, @Param("now") LocalDateTime now);

    /** 当日のAPI呼び出し回数を1増やす。日が変わっていたら1から数え直す（#1716）。 */
    @Update("UPDATE m_integration_connection SET "
            + "api_call_count = CASE WHEN api_call_date = #{date} THEN api_call_count + 1 ELSE 1 END, "
            + "api_call_date = #{date}, updated_at = #{now} "
            + "WHERE id = #{id} AND deleted_flag = 0")
    int incrementApiCallCount(@Param("id") Long id,
                              @Param("date") java.time.LocalDate date,
                              @Param("now") LocalDateTime now);

    /** 日次上限の通知済み印を付ける。その日に既に通知済みなら0件（#1716）。 */
    @Update("UPDATE m_integration_connection SET api_daily_limit_alerted_date = #{date}, "
            + "updated_at = #{now} "
            + "WHERE id = #{id} AND (api_daily_limit_alerted_date IS NULL "
            + "OR api_daily_limit_alerted_date <> #{date}) AND deleted_flag = 0")
    int markDailyLimitAlerted(@Param("id") Long id,
                              @Param("date") java.time.LocalDate date,
                              @Param("now") LocalDateTime now);
}
