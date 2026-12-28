package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlRecurringDraftLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 毎月下書き生成ログ mapper。 */
@Mapper
public interface GlRecurringDraftLogMapper extends BaseMapper<GlRecurringDraftLog> {

    @Select("SELECT COUNT(*) FROM t_gl_recurring_draft_log "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "AND template_id = #{templateId} AND work_month = #{workMonth}")
    long countGenerated(@Param("tenantId") String tenantId,
                        @Param("legalEntityId") Long legalEntityId,
                        @Param("templateId") Long templateId,
                        @Param("workMonth") String workMonth);

    @Insert("INSERT INTO t_gl_recurring_draft_log (tenant_id, legal_entity_id, template_id, work_month, draft_id) "
            + "VALUES (#{tenantId}, #{legalEntityId}, #{templateId}, #{workMonth}, #{draftId})")
    int insertLog(@Param("tenantId") String tenantId,
                  @Param("legalEntityId") Long legalEntityId,
                  @Param("templateId") Long templateId,
                  @Param("workMonth") String workMonth,
                  @Param("draftId") Long draftId);
}
