package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlStatement;
import org.apache.ibatis.annotations.Mapper;

/**
 * 確定決算書スナップショット（追記専用）。
 * MySQL trigger と併せて UPDATE / DELETE を mapper 層でも拒否する。
 */
@Mapper
public interface GlStatementMapper extends AppendOnlyMapper<GlStatement> {

    @Override
    default String appendOnlyTable() {
        return "t_gl_statement";
    }
}
