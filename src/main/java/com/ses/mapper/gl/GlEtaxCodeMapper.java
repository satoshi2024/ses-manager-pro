package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlEtaxCode;
import org.apache.ibatis.annotations.Mapper;

/** 国税庁の勘定科目コード表。 */
@Mapper
public interface GlEtaxCodeMapper extends BaseMapper<GlEtaxCode> {
}
