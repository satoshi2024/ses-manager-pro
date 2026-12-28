package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlSetting;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;

@Mapper
public interface GlSettingMapper extends BaseMapper<GlSetting> {

    @Select("SELECT * FROM m_gl_setting WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "AND effective_from <= #{asOf} ORDER BY effective_from DESC LIMIT 1")
    GlSetting selectEffective(@Param("tenantId") String tenantId,
                              @Param("legalEntityId") Long legalEntityId,
                              @Param("asOf") LocalDate asOf);

    @Select("SELECT * FROM m_gl_setting WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "ORDER BY effective_from DESC LIMIT 1")
    GlSetting selectLatest(@Param("tenantId") String tenantId,
                           @Param("legalEntityId") Long legalEntityId);
}
