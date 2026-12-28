package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlMasterHistory;
import org.apache.ibatis.annotations.Mapper;

/** 会計マスタ変更履歴の追記専用 mapper。 */
@Mapper
public interface GlMasterHistoryMapper extends AppendOnlyMapper<GlMasterHistory> {

    @Override
    default String appendOnlyTable() {
        return "m_gl_master_history";
    }
}
