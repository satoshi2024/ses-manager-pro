package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlLedgerSwitch;
import org.apache.ibatis.annotations.Mapper;

/** 正式帳簿の切り替え状態マッパー。 */
@Mapper
public interface GlLedgerSwitchMapper extends BaseMapper<GlLedgerSwitch> {
}
