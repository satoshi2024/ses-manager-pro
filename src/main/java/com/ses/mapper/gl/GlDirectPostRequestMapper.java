package com.ses.mapper.gl;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 仕訳の即時確定の依頼番号（二重送信の防止。GL-R16 #1646）。 */
@Mapper
public interface GlDirectPostRequestMapper {

    /** 依頼番号を取る。使用済みなら一意キー違反になる（先の計上が途中なら、その commit か rollback を待つ）。 */
    @Insert("INSERT INTO t_gl_direct_post_request (tenant_id, legal_entity_id, request_key) "
            + "VALUES (#{tenantId}, #{legalEntityId}, #{requestKey})")
    int claim(@Param("tenantId") String tenantId, @Param("legalEntityId") Long legalEntityId,
              @Param("requestKey") String requestKey);

    @Update("UPDATE t_gl_direct_post_request SET entry_id = #{entryId} "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} AND request_key = #{requestKey}")
    int complete(@Param("tenantId") String tenantId, @Param("legalEntityId") Long legalEntityId,
                 @Param("requestKey") String requestKey, @Param("entryId") Long entryId);

    @Select("SELECT entry_id FROM t_gl_direct_post_request "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} AND request_key = #{requestKey} FOR UPDATE")
    Long selectEntryIdForUpdate(@Param("tenantId") String tenantId, @Param("legalEntityId") Long legalEntityId,
                                @Param("requestKey") String requestKey);
}
