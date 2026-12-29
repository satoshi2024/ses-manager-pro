package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlDepreciationRate;
import org.apache.ibatis.annotations.Mapper;

/** 減価償却率表（別表第八・別表第十）マッパー。 */
@Mapper
public interface GlDepreciationRateMapper extends BaseMapper<GlDepreciationRate> {
}
