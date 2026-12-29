package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlFreeeAccountMapping;
import org.apache.ibatis.annotations.Mapper;

/** freee 科目と自社科目（m_gl_account）の対応表。 */
@Mapper
public interface GlFreeeAccountMappingMapper extends BaseMapper<GlFreeeAccountMapping> {
}
