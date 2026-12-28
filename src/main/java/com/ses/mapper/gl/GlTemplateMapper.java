package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlTemplate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface GlTemplateMapper extends BaseMapper<GlTemplate> {

    @Select("SELECT * FROM m_gl_template WHERE id = #{id} AND tenant_id = #{tenantId} FOR UPDATE")
    GlTemplate selectByIdForUpdate(@Param("id") Long id, @Param("tenantId") String tenantId);
}
