package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlPeriodEvent;
import org.apache.ibatis.annotations.Mapper;

/** 会計締め・再開・期確定の追記専用履歴 mapper。 */
@Mapper
public interface GlPeriodEventMapper extends AppendOnlyMapper<GlPeriodEvent> {

    @Override
    default String appendOnlyTable() {
        return "t_gl_period_event";
    }
}
