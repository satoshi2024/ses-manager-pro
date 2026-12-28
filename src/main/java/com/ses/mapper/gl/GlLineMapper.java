package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlLine;
import org.apache.ibatis.annotations.Mapper;

/** 確定仕訳明細の追記専用 mapper。 */
@Mapper
public interface GlLineMapper extends AppendOnlyMapper<GlLine> {

    @Override
    default String appendOnlyTable() {
        return "t_gl_line";
    }
}
