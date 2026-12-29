package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlEtaxExport;
import org.apache.ibatis.annotations.Mapper;

/** 電子申告用のファイルを出した記録（追記専用）。 */
@Mapper
public interface GlEtaxExportMapper extends AppendOnlyMapper<GlEtaxExport> {

    @Override
    default String appendOnlyTable() {
        return "t_gl_etax_export";
    }
}
