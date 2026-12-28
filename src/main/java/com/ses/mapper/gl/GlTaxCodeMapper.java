package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlTaxCode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;

@Mapper
public interface GlTaxCodeMapper extends BaseMapper<GlTaxCode> {

    @Select("SELECT * FROM m_gl_tax_code WHERE tenant_id = #{tenantId} AND code = #{code} AND enabled = 1 "
            + "AND effective_from <= #{txDate} AND (effective_to IS NULL OR effective_to >= #{txDate}) "
            + "ORDER BY effective_from DESC LIMIT 1")
    GlTaxCode selectEffective(@Param("tenantId") String tenantId,
                              @Param("code") String code,
                              @Param("txDate") LocalDate txDate);
}
