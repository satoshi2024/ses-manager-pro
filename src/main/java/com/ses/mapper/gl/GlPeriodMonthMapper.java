package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlPeriodMonth;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface GlPeriodMonthMapper extends BaseMapper<GlPeriodMonth> {

    @Insert("INSERT IGNORE INTO t_gl_period_month (tenant_id, legal_entity_id, period_id, work_month, status, version) "
            + "VALUES (#{tenantId}, #{legalEntityId}, #{periodId}, #{workMonth}, 'OPEN', 0)")
    int initIfAbsent(@Param("tenantId") String tenantId,
                     @Param("legalEntityId") Long legalEntityId,
                     @Param("periodId") Long periodId,
                     @Param("workMonth") String workMonth);

    @Select("SELECT * FROM t_gl_period_month WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id = #{legalEntityId} AND work_month = #{workMonth} FOR UPDATE")
    GlPeriodMonth lock(@Param("tenantId") String tenantId,
                       @Param("legalEntityId") Long legalEntityId,
                       @Param("workMonth") String workMonth);

    /**
     * 業務月次締めの解除前に会計締め済み法人がないか現在読取りで確認する。
     * 承認フロー等の先行 SELECT で REPEATABLE READ の snapshot が固定されていても
     * 最新状態を読むためロック付きで取得する（H2 でも解釈できるよう FOR UPDATE を使用。
     * 呼出側は t_monthly_closing を先にロックしているため closeMonth と同順）。
     */
    @Select("SELECT * FROM t_gl_period_month WHERE tenant_id = #{tenantId} "
            + "AND work_month = #{workMonth} AND status <> 'OPEN' ORDER BY id ASC FOR UPDATE")
    List<GlPeriodMonth> selectClosedByTenantMonth(@Param("tenantId") String tenantId,
                                                  @Param("workMonth") String workMonth);

    @Select("SELECT * FROM t_gl_period_month WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id = #{legalEntityId} AND period_id = #{periodId} ORDER BY work_month ASC FOR UPDATE")
    List<GlPeriodMonth> lockAllByPeriod(@Param("tenantId") String tenantId,
                                        @Param("legalEntityId") Long legalEntityId,
                                        @Param("periodId") Long periodId);

    @Select("SELECT * FROM t_gl_period_month WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id = #{legalEntityId} AND work_month = #{workMonth}")
    GlPeriodMonth findWithoutLock(@Param("tenantId") String tenantId,
                                  @Param("legalEntityId") Long legalEntityId,
                                  @Param("workMonth") String workMonth);

    @Select("SELECT COUNT(*) FROM t_gl_period_month WHERE tenant_id = #{tenantId} "
            + "AND period_id = #{periodId} AND status <> 'OPEN'")
    long countNonOpenByPeriod(@Param("tenantId") String tenantId, @Param("periodId") Long periodId);
}
