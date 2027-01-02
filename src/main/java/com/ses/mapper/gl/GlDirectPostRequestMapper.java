package com.ses.mapper.gl;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 仕訳の即時確定の依頼番号（二重送信の防止。GL-R16 #1646）。 */
@Mapper
public interface GlDirectPostRequestMapper {

    /**
     * 依頼番号の行を用意して lock する（先の計上が途中なら、その commit か rollback を待つ）。
     * 一意キー違反で知らせる形だと、待っていた全員が共有 lock を持ったまま行 lock へ進み、
     * 3 つ以上が重なった時に deadlock になる（#1855）。ON DUPLICATE KEY UPDATE は初めから排他 lock を取る。
     * 使用済みかどうかは {@link #selectEntryIdForUpdate} で見る。
     */
    @Insert("INSERT INTO t_gl_direct_post_request (tenant_id, legal_entity_id, request_key) "
            + "VALUES (#{tenantId}, #{legalEntityId}, #{requestKey}) "
            + "ON DUPLICATE KEY UPDATE request_key = request_key")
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
