package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlFreeeDiffReason;
import org.apache.ibatis.annotations.Mapper;

/** freee との差の理由とメモ（差の指紋つき）。 */
@Mapper
public interface GlFreeeDiffReasonMapper extends BaseMapper<GlFreeeDiffReason> {
}
