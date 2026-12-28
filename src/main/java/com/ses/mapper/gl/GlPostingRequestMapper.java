package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlPostingRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface GlPostingRequestMapper extends BaseMapper<GlPostingRequest> {

    @Select("SELECT * FROM t_gl_posting_request WHERE id = #{id} FOR UPDATE")
    GlPostingRequest selectByIdForUpdate(@Param("id") Long id);

    @Select("SELECT COALESCE(MAX(event_seq), 0) FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} "
            + "AND source_id = #{sourceId} AND source_event = #{sourceEvent}")
    int selectMaxSeq(@Param("tenantId") String tenantId,
                     @Param("sourceType") String sourceType,
                     @Param("sourceId") Long sourceId,
                     @Param("sourceEvent") String sourceEvent);

    @Select("SELECT * FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND status = 'PENDING' "
            + "AND (next_attempt_at IS NULL OR next_attempt_at <= #{now}) "
            + "ORDER BY id ASC LIMIT #{limit}")
    List<GlPostingRequest> selectDuePending(@Param("tenantId") String tenantId,
                                            @Param("now") LocalDateTime now,
                                            @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} "
            + "AND source_id = #{sourceId} AND source_event = #{sourceEvent} "
            + "AND status IN ('PENDING', 'PROCESSING', 'POSTED')")
    long countActiveOrPosted(@Param("tenantId") String tenantId,
                             @Param("sourceType") String sourceType,
                             @Param("sourceId") Long sourceId,
                             @Param("sourceEvent") String sourceEvent);

    @Select("SELECT id FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND source_type = #{sourceType} "
            + "AND source_id = #{sourceId} AND source_event = #{sourceEvent} "
            + "AND event_seq = #{eventSeq} LIMIT 1")
    Long findIdByKey(@Param("tenantId") String tenantId,
                     @Param("sourceType") String sourceType,
                     @Param("sourceId") Long sourceId,
                     @Param("sourceEvent") String sourceEvent,
                     @Param("eventSeq") int eventSeq);

    @Select("SELECT * FROM t_gl_posting_request "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "ORDER BY id DESC LIMIT #{limit}")
    List<GlPostingRequest> selectRecentByEntity(@Param("tenantId") String tenantId,
                                                @Param("legalEntityId") Long legalEntityId,
                                                @Param("limit") int limit);
}
