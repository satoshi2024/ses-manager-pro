package com.ses.mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.FreeeConnection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface FreeeConnectionMapper extends BaseMapper<FreeeConnection> {
    
    /** refresh直列化用。active（soft deleteされていない）接続だけを対象にする。 */
    @Select("SELECT * FROM t_freee_connection WHERE deleted_flag = 0 ORDER BY id DESC LIMIT 1 FOR UPDATE")
    FreeeConnection selectLatestForUpdate();

    /**
     * connection_statusだけを更新するtargeted UPDATE（REV-008）。
     * エンティティ全体のupdateByIdは、afterCompletion経路などでstale値がtoken等を
     * 上書きする余地があるため使わない。updated_atはH2/MySQL双方で明示更新する。
     */
    @Update("UPDATE t_freee_connection SET connection_status = #{status}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id}")
    int updateConnectionStatus(@Param("id") Long id, @Param("status") String status);

    /**
     * Step 1: トークン更新リース獲得CAS（#1717、会計接続と同型）。
     * token_version が観測版と一致し、リースが無い／失効しているときだけ獲得できる。
     * 2台が同時に同じリフレッシュトークンを使うことを防ぐ。
     */
    @Update("UPDATE t_freee_connection SET refresh_lease_token = #{leaseToken}, "
            + "refresh_lease_expires_at = #{leaseExpiresAt}, updated_at = #{now} "
            + "WHERE id = #{id} AND token_version = #{observedTokenVersion} "
            + "AND (refresh_lease_expires_at IS NULL OR refresh_lease_expires_at <= #{now}) "
            + "AND deleted_flag = 0")
    int claimRefreshLeaseCas(@Param("id") Long id,
                             @Param("observedTokenVersion") int observedTokenVersion,
                             @Param("leaseToken") String leaseToken,
                             @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt,
                             @Param("now") LocalDateTime now);

    /**
     * Step 3: 新トークン確定Fencing CAS（#1717）。
     * token_version とリースが更新開始時のままのときだけ保存し、版を進めてリースを解放する。
     * 途中で接続し直されていたら0件となり、古い結果は捨てられる。
     */
    @Update("UPDATE t_freee_connection SET access_token_encrypted = #{accessTokenEncrypted}, "
            + "refresh_token_encrypted = #{refreshTokenEncrypted}, token_expires_at = #{tokenExpiresAt}, "
            + "connection_status = 'CONNECTED', token_version = token_version + 1, "
            + "refresh_lease_token = NULL, refresh_lease_expires_at = NULL, updated_at = #{now} "
            + "WHERE id = #{id} AND token_version = #{observedTokenVersion} "
            + "AND refresh_lease_token = #{leaseToken} AND deleted_flag = 0")
    int commitRefreshTokenCas(@Param("id") Long id,
                              @Param("observedTokenVersion") int observedTokenVersion,
                              @Param("leaseToken") String leaseToken,
                              @Param("accessTokenEncrypted") String accessTokenEncrypted,
                              @Param("refreshTokenEncrypted") String refreshTokenEncrypted,
                              @Param("tokenExpiresAt") LocalDateTime tokenExpiresAt,
                              @Param("now") LocalDateTime now);

    /**
     * REAUTH_REQUIRED設定CAS（#1717）。更新開始時の版とリースがそのままのときだけ遷移する。
     * 遅れた台が invalid_grant を受けても、DBのトークンが既に新しければ0件で遷移しない。
     */
    @Update("UPDATE t_freee_connection SET connection_status = 'REAUTH_REQUIRED', "
            + "refresh_lease_token = NULL, refresh_lease_expires_at = NULL, updated_at = #{now} "
            + "WHERE id = #{id} AND token_version = #{observedTokenVersion} "
            + "AND refresh_lease_token = #{leaseToken} AND deleted_flag = 0")
    int markReauthRequiredCas(@Param("id") Long id,
                              @Param("observedTokenVersion") int observedTokenVersion,
                              @Param("leaseToken") String leaseToken,
                              @Param("now") LocalDateTime now);

    /** 自分のリースだけを解放する（一時的な更新失敗の場合。#1717）。 */
    @Update("UPDATE t_freee_connection SET refresh_lease_token = NULL, "
            + "refresh_lease_expires_at = NULL, updated_at = #{now} "
            + "WHERE id = #{id} AND refresh_lease_token = #{leaseToken} AND deleted_flag = 0")
    int releaseRefreshLeaseCas(@Param("id") Long id,
                               @Param("leaseToken") String leaseToken,
                               @Param("now") LocalDateTime now);

    /**
     * 接続し直しの保存CAS（#1717）。読んだ token_version と一致するときだけ、
     * 事業所とトークンを同じUPDATEで切り替え、版を進めて更新中リースを消す。
     * 途中だった更新の確定CASはこれで必ず失敗する。0件は呼出側で409にする。
     */
    @Update("UPDATE t_freee_connection SET company_id = #{companyId}, company_name = #{companyName}, "
            + "access_token_encrypted = #{accessTokenEncrypted}, "
            + "refresh_token_encrypted = #{refreshTokenEncrypted}, token_expires_at = #{tokenExpiresAt}, "
            + "connected_by = #{connectedBy}, connection_status = 'CONNECTED', "
            + "send_suspended_until = NULL, send_suspension_kind = NULL, "
            + "token_version = token_version + 1, refresh_lease_token = NULL, "
            + "refresh_lease_expires_at = NULL, updated_at = #{now} "
            + "WHERE id = #{id} AND token_version = #{observedTokenVersion} AND deleted_flag = 0")
    int saveReconnectCas(@Param("id") Long id,
                         @Param("observedTokenVersion") int observedTokenVersion,
                         @Param("companyId") Long companyId,
                         @Param("companyName") String companyName,
                         @Param("accessTokenEncrypted") String accessTokenEncrypted,
                         @Param("refreshTokenEncrypted") String refreshTokenEncrypted,
                         @Param("tokenExpiresAt") LocalDateTime tokenExpiresAt,
                         @Param("connectedBy") Long connectedBy,
                         @Param("now") LocalDateTime now);

    /**
     * 観測した token_version のままのときだけ connection_status を更新する（#1717）。
     * 401を受けた古いトークンの版で、接続し直し後の新しい接続を再認証必要にしない。
     */
    @Update("UPDATE t_freee_connection SET connection_status = #{status}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND token_version = #{observedTokenVersion}")
    int updateConnectionStatusCas(@Param("id") Long id,
                                  @Param("observedTokenVersion") int observedTokenVersion,
                                  @Param("status") String status);

    /** 接続ごとの送信抑制を設定する（#1711）。 */
    @Update("UPDATE t_freee_connection SET send_suspended_until = #{until}, "
            + "send_suspension_kind = #{kind}, updated_at = #{now} "
            + "WHERE id = #{id} AND deleted_flag = 0")
    int suspendSending(@Param("id") Long id,
                       @Param("kind") String kind,
                       @Param("until") LocalDateTime until,
                       @Param("now") LocalDateTime now);

    /** 送信抑制を解除する（書き込みの成功時。#1711）。 */
    @Update("UPDATE t_freee_connection SET send_suspended_until = NULL, "
            + "send_suspension_kind = NULL, updated_at = #{now} "
            + "WHERE id = #{id} AND send_suspension_kind IS NOT NULL AND deleted_flag = 0")
    int clearSendSuspension(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 読み取りの成功で解除してよい送信抑制だけを解除する（#1711）。
     * 読み取りの権限確定（FORBIDDEN_CONFIRMED）はGET成功で権限が直ったと言えるため消す。
     * 書き込みの403の印（FORBIDDEN_SUSPECT_WRITE / FORBIDDEN_CONFIRMED_WRITE）は
     * 読み取り権限だけでは解けたと言えないため残す。
     */
    @Update("UPDATE t_freee_connection SET send_suspended_until = NULL, "
            + "send_suspension_kind = NULL, updated_at = #{now} "
            + "WHERE id = #{id} AND send_suspension_kind IN ('FORBIDDEN_SUSPECT', 'FORBIDDEN_CONFIRMED', 'RATE_LIMITED') "
            + "AND deleted_flag = 0")
    int clearReadSendSuspension(@Param("id") Long id, @Param("now") LocalDateTime now);
}
