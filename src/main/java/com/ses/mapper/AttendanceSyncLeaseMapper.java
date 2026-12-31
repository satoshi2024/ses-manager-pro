package com.ses.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 外部勤怠同期の法人×月×方向リース（#1714）。
 * 主キーで同時実行を1つに絞り、期限切れのリースは引き継げる（落ちた実行の続きを進められる）。
 */
@Mapper
public interface AttendanceSyncLeaseMapper {

    @Insert("INSERT INTO t_attendance_sync_lease "
            + "(tenant_id, legal_entity_key, work_month, direction, run_id, lease_token, expires_at) "
            + "VALUES (#{tenantId}, #{legalEntityKey}, #{workMonth}, #{direction}, #{runId}, #{leaseToken}, #{expiresAt})")
    int insertLease(@Param("tenantId") String tenantId,
                    @Param("legalEntityKey") long legalEntityKey,
                    @Param("workMonth") String workMonth,
                    @Param("direction") String direction,
                    @Param("runId") Long runId,
                    @Param("leaseToken") String leaseToken,
                    @Param("expiresAt") LocalDateTime expiresAt);

    /** 期限切れのリースだけを引き継ぐ（CAS）。戻り値1=取得、0=他が実行中。 */
    @Update("UPDATE t_attendance_sync_lease SET run_id = #{runId}, lease_token = #{leaseToken}, "
            + "expires_at = #{expiresAt}, updated_at = CURRENT_TIMESTAMP "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_key = #{legalEntityKey} "
            + "AND work_month = #{workMonth} AND direction = #{direction} AND expires_at <= #{now}")
    int takeOverExpired(@Param("tenantId") String tenantId,
                        @Param("legalEntityKey") long legalEntityKey,
                        @Param("workMonth") String workMonth,
                        @Param("direction") String direction,
                        @Param("runId") Long runId,
                        @Param("leaseToken") String leaseToken,
                        @Param("expiresAt") LocalDateTime expiresAt,
                        @Param("now") LocalDateTime now);

    /** 自分のリースの期限を延ばす。戻り値0はリースを失った（他が引き継いだ）ことを表す。 */
    @Update("UPDATE t_attendance_sync_lease SET expires_at = #{expiresAt}, updated_at = CURRENT_TIMESTAMP "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_key = #{legalEntityKey} "
            + "AND work_month = #{workMonth} AND direction = #{direction} AND lease_token = #{leaseToken}")
    int renew(@Param("tenantId") String tenantId,
              @Param("legalEntityKey") long legalEntityKey,
              @Param("workMonth") String workMonth,
              @Param("direction") String direction,
              @Param("leaseToken") String leaseToken,
              @Param("expiresAt") LocalDateTime expiresAt);

    @Delete("DELETE FROM t_attendance_sync_lease "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_key = #{legalEntityKey} "
            + "AND work_month = #{workMonth} AND direction = #{direction} AND lease_token = #{leaseToken}")
    int release(@Param("tenantId") String tenantId,
                @Param("legalEntityKey") long legalEntityKey,
                @Param("workMonth") String workMonth,
                @Param("direction") String direction,
                @Param("leaseToken") String leaseToken);

    @Select("SELECT COUNT(*) FROM t_attendance_sync_lease "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_key = #{legalEntityKey} "
            + "AND work_month = #{workMonth} AND direction = #{direction} AND expires_at > #{now}")
    int countActive(@Param("tenantId") String tenantId,
                    @Param("legalEntityKey") long legalEntityKey,
                    @Param("workMonth") String workMonth,
                    @Param("direction") String direction,
                    @Param("now") LocalDateTime now);
}
