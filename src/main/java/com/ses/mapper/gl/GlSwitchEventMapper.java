package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlSwitchEvent;
import org.apache.ibatis.annotations.Mapper;

/** 切り替え履歴の追記専用 mapper（更新・削除は mapper 層でも拒否する）。 */
@Mapper
public interface GlSwitchEventMapper extends AppendOnlyMapper<GlSwitchEvent> {

    @Override
    default String appendOnlyTable() {
        return "t_gl_switch_event";
    }
}
