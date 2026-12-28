package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlAutoJournalPending;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface GlAutoJournalPendingMapper extends BaseMapper<GlAutoJournalPending> {

    @Select("SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE tenant_id = #{tenantId} "
            + "AND (legal_entity_id = #{legalEntityId} OR legal_entity_id IS NULL) "
            + "AND work_month = #{workMonth} AND status = 'PENDING'")
    long countPending(@Param("tenantId") String tenantId,
                      @Param("legalEntityId") Long legalEntityId,
                      @Param("workMonth") String workMonth);

    @Select("SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id IS NULL AND work_month = #{workMonth} AND status = 'PENDING'")
    long countUnassignedPending(@Param("tenantId") String tenantId,
                                @Param("workMonth") String workMonth);

    @Select("SELECT * FROM t_gl_auto_journal_pending WHERE id = #{id} AND tenant_id = #{tenantId} FOR UPDATE")
    GlAutoJournalPending selectByIdForUpdate(@Param("id") Long id, @Param("tenantId") String tenantId);

    @Select("SELECT * FROM t_gl_auto_journal_pending WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id = #{legalEntityId} AND work_month = #{workMonth} "
            + "AND source_type = #{sourceType} AND source_id = #{sourceId} AND source_event = #{sourceEvent} "
            + "AND status = 'PENDING' ORDER BY id ASC FOR UPDATE")
    List<GlAutoJournalPending> selectActivePendingForUpdate(@Param("tenantId") String tenantId,
                                                            @Param("legalEntityId") Long legalEntityId,
                                                            @Param("workMonth") String workMonth,
                                                            @Param("sourceType") String sourceType,
                                                            @Param("sourceId") Long sourceId,
                                                            @Param("sourceEvent") String sourceEvent);

    @Select("SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id = #{legalEntityId} AND work_month = #{workMonth} "
            + "AND source_type = #{sourceType} AND source_id = #{sourceId} AND source_event = #{sourceEvent} "
            + "AND status = 'IGNORED'")
    long countIgnored(@Param("tenantId") String tenantId,
                      @Param("legalEntityId") Long legalEntityId,
                      @Param("workMonth") String workMonth,
                      @Param("sourceType") String sourceType,
                      @Param("sourceId") Long sourceId,
                      @Param("sourceEvent") String sourceEvent);
}
