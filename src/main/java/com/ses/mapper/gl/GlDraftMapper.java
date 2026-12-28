package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlDraft;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;

@Mapper
public interface GlDraftMapper extends BaseMapper<GlDraft> {

    @Select("SELECT * FROM t_gl_draft WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0 FOR UPDATE")
    GlDraft selectByIdForUpdate(@Param("id") Long id, @Param("tenantId") String tenantId);

    @Select("SELECT COUNT(*) FROM t_gl_draft WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "AND deleted_flag = 0 AND transaction_date >= #{startDate} AND transaction_date <= #{endDate}")
    long countByDateRange(@Param("tenantId") String tenantId,
                          @Param("legalEntityId") Long legalEntityId,
                          @Param("startDate") LocalDate startDate,
                          @Param("endDate") LocalDate endDate);
}
