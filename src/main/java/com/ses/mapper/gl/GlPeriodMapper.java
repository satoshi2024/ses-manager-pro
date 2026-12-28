package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlPeriod;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface GlPeriodMapper extends BaseMapper<GlPeriod> {

    @Select("SELECT * FROM t_gl_period WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "ORDER BY period_number ASC FOR UPDATE")
    List<GlPeriod> selectAllForUpdate(@Param("tenantId") String tenantId,
                                      @Param("legalEntityId") Long legalEntityId);

    @Select("SELECT * FROM t_gl_period WHERE id = #{id} AND tenant_id = #{tenantId} FOR UPDATE")
    GlPeriod selectByIdForUpdate(@Param("id") Long id, @Param("tenantId") String tenantId);

    @Select("SELECT * FROM t_gl_period WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "AND start_date <= #{txDate} AND end_date >= #{txDate} LIMIT 1")
    GlPeriod selectByDate(@Param("tenantId") String tenantId,
                          @Param("legalEntityId") Long legalEntityId,
                          @Param("txDate") LocalDate txDate);
}
