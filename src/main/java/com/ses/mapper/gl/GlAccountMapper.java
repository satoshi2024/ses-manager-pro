package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface GlAccountMapper extends BaseMapper<GlAccount> {

    @Select("SELECT COUNT(*) FROM t_gl_line WHERE tenant_id = #{tenantId} AND account_id = #{accountId}")
    long countPostedLines(@Param("tenantId") String tenantId, @Param("accountId") Long accountId);

    @Select("SELECT COUNT(*) FROM t_gl_draft_line l INNER JOIN t_gl_draft d ON d.id = l.draft_id "
            + "WHERE l.tenant_id = #{tenantId} AND l.account_id = #{accountId} AND d.deleted_flag = 0")
    long countDraftLines(@Param("tenantId") String tenantId, @Param("accountId") Long accountId);

    /** 法人内の科目ごとの確定仕訳使用行数を一括集計（N+1防止）。 */
    @Select("SELECT l.account_id AS accountId, COUNT(*) AS cnt "
            + "FROM t_gl_line l INNER JOIN t_gl_entry e ON e.id = l.entry_id "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "GROUP BY l.account_id")
    java.util.List<java.util.Map<String, Object>> countPostedLinesByAccount(
            @Param("tenantId") String tenantId, @Param("legalEntityId") Long legalEntityId);
}
