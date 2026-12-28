package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlPostingRule;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface GlPostingRuleMapper extends BaseMapper<GlPostingRule> {

    /** 法人固有の上書きを優先し、無ければテナント既定（legal_entity_id=0）を返す。 */
    @Select("SELECT * FROM m_gl_posting_rule "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id IN (0, #{legalEntityId}) "
            + "AND enabled = 1 ORDER BY sort_order ASC, legal_entity_id DESC")
    List<GlPostingRule> selectEffectiveForEntity(@Param("tenantId") String tenantId,
                                                 @Param("legalEntityId") Long legalEntityId);

    @Select("SELECT * FROM m_gl_posting_rule "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} AND rule_code = #{ruleCode} LIMIT 1")
    GlPostingRule selectExact(@Param("tenantId") String tenantId,
                              @Param("legalEntityId") Long legalEntityId,
                              @Param("ruleCode") String ruleCode);
}
