package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlCarryForward;
import org.apache.ibatis.annotations.Mapper;

/** 会計期間の繰越管理マッパー。 */
@Mapper
public interface GlCarryForwardMapper extends BaseMapper<GlCarryForward> {
}
