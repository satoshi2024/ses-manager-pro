package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlAutoJournalPending;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface GlAutoJournalPendingMapper extends BaseMapper<GlAutoJournalPending> {

    @Select("SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id = #{legalEntityId} AND work_month = #{workMonth} AND status = 'PENDING'")
    long countPending(@Param("tenantId") String tenantId,
                      @Param("legalEntityId") Long legalEntityId,
                      @Param("workMonth") String workMonth);
}
