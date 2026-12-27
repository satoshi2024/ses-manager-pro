package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.UserMfa;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface UserMfaMapper extends BaseMapper<UserMfa> {

    @Select("SELECT COUNT(*) FROM t_user_mfa WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND encrypted_totp_secret IS NOT NULL AND enabled_at IS NOT NULL AND deleted_flag = 0")
    int countEnrolled(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    /** 設定の tenant の有効な利用者で、指定の role・認証アプリを登録済みの人の username（LOCAL の方式の管理者の数え方）。 */
    @Select("SELECT u.username FROM sys_user u JOIN t_user_mfa m ON m.user_id = u.id AND m.tenant_id = u.tenant_id "
            + "WHERE u.tenant_id = #{tenantId} AND u.role = #{role} AND u.status = 1 AND u.deleted_flag = 0 "
            + "AND m.encrypted_totp_secret IS NOT NULL AND m.enabled_at IS NOT NULL AND m.deleted_flag = 0 ORDER BY u.id")
    java.util.List<String> selectEnrolledActiveUsernamesByRole(@Param("tenantId") String tenantId, @Param("role") String role);

    /** 端末の cookie の版（登録済みの人だけ。無ければ null）。 */
    @Select("SELECT device_generation FROM t_user_mfa WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND encrypted_totp_secret IS NOT NULL AND enabled_at IS NOT NULL AND deleted_flag = 0")
    Integer selectDeviceGeneration(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    /**
     * 端末の cookie の版を、行を lock して読む（登録済みの人だけ。無ければ null）。並んだ取り消し（版を進める）は、呼出元の transaction が
     * 終わるまで待つので、取り消しの後の session の失効が、ここで登録した session を必ず見る（#1527）。
     */
    @Select("SELECT device_generation FROM t_user_mfa WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND encrypted_totp_secret IS NOT NULL AND enabled_at IS NOT NULL AND deleted_flag = 0 FOR UPDATE")
    Integer selectDeviceGenerationForUpdate(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    /** 端末の cookie を全て効かなくする。 */
    @Update("UPDATE t_user_mfa SET device_generation = device_generation + 1, updated_at = CURRENT_TIMESTAMP "
            + "WHERE tenant_id = #{tenantId} AND user_id = #{userId} AND deleted_flag = 0")
    int advanceDeviceGeneration(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    /** 有効な利用者の登録済みの行の鍵の版（起動時の鍵と登録の照合）。無効・削除済みの利用者の登録は、画面から解除できないため見ない。 */
    @Select("SELECT DISTINCT m.secret_key_version FROM t_user_mfa m JOIN sys_user u ON u.id = m.user_id "
            + "WHERE m.encrypted_totp_secret IS NOT NULL AND m.enabled_at IS NOT NULL AND m.secret_key_version IS NOT NULL "
            + "AND m.deleted_flag = 0 AND u.deleted_flag = 0 AND u.status = 1")
    java.util.List<String> selectSecretKeyVersions();

    /** 鍵の版の登録済みの行（今の形式だけ。新しい順に {@code limit} 件まで）。 */
    @Select("SELECT m.* FROM t_user_mfa m JOIN sys_user u ON u.id = m.user_id WHERE m.secret_key_version = #{keyVersion} "
            + "AND m.encrypted_totp_secret LIKE 'a1:%' AND m.enabled_at IS NOT NULL AND m.deleted_flag = 0 "
            + "AND u.deleted_flag = 0 AND u.status = 1 ORDER BY m.id DESC LIMIT #{limit}")
    java.util.List<UserMfa> selectSamplesByKeyVersion(@Param("keyVersion") String keyVersion, @Param("limit") int limit);

    /** 使える回復コードの hash の鍵の版。 */
    @Select("SELECT DISTINCT c.hash_key_version FROM t_mfa_recovery_code c JOIN sys_user u ON u.id = c.user_id "
            + "WHERE c.used_at IS NULL AND c.revoked_at IS NULL AND c.hash_key_version IS NOT NULL AND c.deleted_flag = 0 "
            + "AND u.deleted_flag = 0 AND u.status = 1")
    java.util.List<String> selectRecoveryCodeKeyVersions();

    /** この時間の区切りを使用済みにする。読んだ secret で登録されたままの時だけ（並行する登録し直し・解除の後は 0 行）。 */
    @Update("UPDATE t_user_mfa SET last_used_step = #{step}, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND deleted_flag = 0 "
            + "AND encrypted_totp_secret = #{encryptedSecret} AND enabled_at IS NOT NULL "
            + "AND (last_used_step IS NULL OR last_used_step < #{step})")
    int advanceLastUsedStep(@Param("id") Long id, @Param("encryptedSecret") String encryptedSecret,
                            @Param("step") long step);

    /** 登録（し直し）の途中の secret を置く。今の登録（{@code enabled_at} と本番の secret）は変えない。 */
    @Update("UPDATE t_user_mfa SET pending_totp_secret = #{pendingSecret}, pending_key_version = #{keyVersion}, "
            + "pending_created_at = #{createdAt}, updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND deleted_flag = 0")
    int savePending(@Param("id") Long id,
                    @Param("pendingSecret") String pendingSecret,
                    @Param("keyVersion") String keyVersion,
                    @Param("createdAt") java.time.LocalDateTime createdAt);

    /** 登録の途中の secret を本番へ切り替える。読んだ pending のままの時だけ（並行する切替え・作り直しは 0 行）。 */
    @Update("UPDATE t_user_mfa SET encrypted_totp_secret = #{encryptedSecret}, secret_key_version = #{keyVersion}, "
            + "enabled_at = #{enabledAt}, last_used_step = #{step}, enrollment_origin = #{origin}, "
            + "enrollment_origin_at = #{enabledAt}, device_generation = device_generation + 1, pending_totp_secret = NULL, "
            + "pending_key_version = NULL, pending_created_at = NULL, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND pending_totp_secret = #{pendingSecret} AND deleted_flag = 0")
    int activatePending(@Param("id") Long id,
                        @Param("pendingSecret") String pendingSecret,
                        @Param("encryptedSecret") String encryptedSecret,
                        @Param("keyVersion") String keyVersion,
                        @Param("enabledAt") java.time.LocalDateTime enabledAt,
                        @Param("step") long step,
                        @Param("origin") String origin);

    /** 同じ secret を今の形式・鍵で書き直す。読んだ暗号文のままの時だけ（並行する登録し直しを上書きしない）。 */
    @Update("UPDATE t_user_mfa SET encrypted_totp_secret = #{encryptedSecret}, secret_key_version = #{keyVersion}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND encrypted_totp_secret = #{previousSecret} "
            + "AND deleted_flag = 0")
    int rewriteSecret(@Param("id") Long id,
                      @Param("previousSecret") String previousSecret,
                      @Param("encryptedSecret") String encryptedSecret,
                      @Param("keyVersion") String keyVersion);

    /** 管理者の解除。次の登録が「解除の後」であることを残す。 */
    @Update("UPDATE t_user_mfa SET encrypted_totp_secret = NULL, secret_key_version = NULL, "
            + "enabled_at = NULL, last_used_step = NULL, pending_totp_secret = NULL, pending_key_version = NULL, "
            + "pending_created_at = NULL, enrollment_origin = 'ADMIN_RESET', enrollment_origin_at = #{clearedAt}, "
            + "device_generation = device_generation + 1, updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND deleted_flag = 0")
    int clear(@Param("id") Long id, @Param("clearedAt") java.time.LocalDateTime clearedAt);
}
