package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlPeriodSequence;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface GlPeriodSequenceMapper extends BaseMapper<GlPeriodSequence> {

    @Insert("INSERT IGNORE INTO t_gl_period_sequence (tenant_id, legal_entity_id, period_id, next_number) "
            + "VALUES (#{tenantId}, #{legalEntityId}, #{periodId}, 1)")
    int initIfAbsent(@Param("tenantId") String tenantId,
                     @Param("legalEntityId") Long legalEntityId,
                     @Param("periodId") Long periodId);

    @Select("SELECT * FROM t_gl_period_sequence WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id = #{legalEntityId} AND period_id = #{periodId} FOR UPDATE")
    GlPeriodSequence lock(@Param("tenantId") String tenantId,
                          @Param("legalEntityId") Long legalEntityId,
                          @Param("periodId") Long periodId);

    @Update("UPDATE t_gl_period_sequence SET next_number = next_number + 1 WHERE id = #{id}")
    int increment(@Param("id") Long id);
}
