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
}
