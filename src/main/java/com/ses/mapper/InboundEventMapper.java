package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.integrationhub.InboundEvent;
import com.ses.dto.integrationhub.InboundEventAdminRow;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** NF-05 inbound event replay/claim mapper。 */
@Mapper
public interface InboundEventMapper extends BaseMapper<InboundEvent> {
    @Select("""
        <script>
        SELECT admin_reference AS reference, client_id, provider_name, provider_event_id, signature_valid, status, result_code,
               received_at, processed_at, retention_expires_at
        FROM t_inbound_event
        <where>
          <if test="status != null and status != ''">AND status = #{status}</if>
          <if test="providerName != null and providerName != ''">AND provider_name LIKE #{providerName} ESCAPE '!'</if>
        </where>
        ORDER BY received_at DESC, id DESC
        LIMIT #{limit} OFFSET #{offset}
        </script>
        """)
    List<InboundEventAdminRow> selectAdminPage(@Param("status") String status,
                                               @Param("providerName") String providerName,
                                               @Param("limit") long limit,
                                               @Param("offset") long offset);

    @Select("""
        <script>
        SELECT COUNT(*) FROM t_inbound_event
        <where>
          <if test="status != null and status != ''">AND status = #{status}</if>
          <if test="providerName != null and providerName != ''">AND provider_name LIKE #{providerName} ESCAPE '!'</if>
        </where>
        </script>
        """)
    long countAdminPage(@Param("status") String status, @Param("providerName") String providerName);

    @Select("SELECT * FROM t_inbound_event WHERE client_id = #{clientId} "
            + "AND provider_name = #{providerName} AND provider_event_id = #{providerEventId} LIMIT 1")
    InboundEvent selectByProviderEvent(@Param("clientId") String clientId,
                                       @Param("providerName") String providerName,
                                       @Param("providerEventId") String providerEventId);

    @Select("SELECT * FROM t_inbound_event WHERE client_id = #{clientId} "
            + "AND provider_name = #{providerName} AND provider_event_id = #{providerEventId} FOR UPDATE")
    InboundEvent selectByProviderEventForUpdate(@Param("clientId") String clientId,
                                                @Param("providerName") String providerName,
                                                @Param("providerEventId") String providerEventId);

    @Select("SELECT * FROM t_inbound_event WHERE id = #{id} FOR UPDATE")
    InboundEvent selectForUpdate(@Param("id") Long id);

    @Select("SELECT * FROM t_inbound_event WHERE admin_reference = #{adminReference} FOR UPDATE")
    InboundEvent selectByAdminReferenceForUpdate(@Param("adminReference") String adminReference);

    @Update("UPDATE t_inbound_event SET status = 'PROCESSING', lease_token = #{leaseToken}, "
            + "lease_expires_at = #{leaseExpiresAt}, version = version + 1, updated_at = #{now} "
            + "WHERE id = #{id} AND version = #{version} AND status = 'RECEIVED'")
    int claim(@Param("id") Long id, @Param("version") Integer version, @Param("leaseToken") String leaseToken,
              @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt, @Param("now") LocalDateTime now);

    @Update("UPDATE t_inbound_event SET status = 'PROCESSING', lease_token = #{leaseToken}, "
            + "lease_expires_at = #{leaseExpiresAt}, version = version + 1, updated_at = #{now} "
            + "WHERE id = #{id} AND version = #{version} AND status = 'PROCESSING' "
            + "AND lease_expires_at IS NOT NULL AND lease_expires_at <= #{now}")
    int reclaimExpired(@Param("id") Long id, @Param("version") Integer version, @Param("leaseToken") String leaseToken,
                       @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt, @Param("now") LocalDateTime now);

    @Update("UPDATE t_inbound_event SET status = 'RECEIVED', lease_token = NULL, lease_expires_at = NULL, "
            + "version = version + 1, updated_at = #{now} "
            + "WHERE status = 'PROCESSING' AND lease_expires_at IS NOT NULL AND lease_expires_at <= #{now}")
    int recoverExpiredLeases(@Param("now") LocalDateTime now);

    @Update("UPDATE t_inbound_event SET status = 'CONFLICT', result_code = 'PAYLOAD_HASH_CONFLICT', "
            + "processed_at = #{now}, terminal_at = #{now}, retention_class = 'FAILED_DLQ_PAYLOAD_90D', "
            + "retention_expires_at = #{retentionExpiresAt}, version = version + 1, updated_at = #{now} "
            + "WHERE id = #{id} AND version = #{version} AND raw_body_hash <> #{rawBodyHash} "
            + "AND status IN ('RECEIVED', 'PROCESSING')")
    int transitionConflict(@Param("id") Long id, @Param("version") Integer version,
                           @Param("rawBodyHash") String rawBodyHash, @Param("now") LocalDateTime now,
                           @Param("retentionExpiresAt") LocalDateTime retentionExpiresAt);

    @Update("UPDATE t_inbound_event SET status = #{status}, result_code = #{resultCode}, "
            + "processed_at = #{terminalAt}, terminal_at = #{terminalAt}, retention_class = #{retentionClass}, "
            + "retention_expires_at = #{retentionExpiresAt}, lease_token = NULL, lease_expires_at = NULL, "
            + "version = version + 1, updated_at = #{terminalAt} "
            + "WHERE id = #{id} AND version = #{version} AND status = 'PROCESSING' "
            + "AND lease_token = #{leaseToken} "
            + "AND #{status} IN ('PROCESSED', 'DUPLICATE', 'CONFLICT', 'DLQ')")
    int transitionTerminal(@Param("id") Long id, @Param("version") Integer version,
                           @Param("leaseToken") String leaseToken,
                           @Param("status") String status, @Param("resultCode") String resultCode,
                           @Param("retentionClass") String retentionClass,
                           @Param("terminalAt") LocalDateTime terminalAt,
                           @Param("retentionExpiresAt") LocalDateTime retentionExpiresAt);

    @Delete("DELETE FROM t_inbound_event WHERE id = #{id} AND version = #{version} "
            + "AND retention_expires_at IS NOT NULL "
            + "AND retention_expires_at <= #{now} AND status IN ('PROCESSED', 'DUPLICATE', 'CONFLICT', 'DLQ')")
    int deleteExpired(@Param("id") Long id, @Param("version") Integer version, @Param("now") LocalDateTime now);
}
