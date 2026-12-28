package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlExpenseCategory;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface GlExpenseCategoryMapper extends BaseMapper<GlExpenseCategory> {

    @Select("SELECT * FROM m_gl_expense_category "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id IN (0, #{legalEntityId}) "
            + "AND enabled = 1 ORDER BY sort_order ASC, legal_entity_id DESC")
    List<GlExpenseCategory> selectEffectiveForEntity(@Param("tenantId") String tenantId,
                                                     @Param("legalEntityId") Long legalEntityId);

    @Select("SELECT * FROM m_gl_expense_category "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id IN (0, #{legalEntityId}) "
            + "AND category_code = #{categoryCode} AND enabled = 1 "
            + "ORDER BY legal_entity_id DESC LIMIT 1")
    GlExpenseCategory resolve(@Param("tenantId") String tenantId,
                              @Param("legalEntityId") Long legalEntityId,
                              @Param("categoryCode") String categoryCode);
}
