package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlFreeeTrialRow;
import org.apache.ibatis.annotations.Mapper;

/** freee 試算表の取込行（科目ごと、取込時点の値）。 */
@Mapper
public interface GlFreeeTrialRowMapper extends BaseMapper<GlFreeeTrialRow> {
}
