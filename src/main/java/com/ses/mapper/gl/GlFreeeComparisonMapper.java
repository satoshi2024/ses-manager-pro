package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlFreeeComparison;
import org.apache.ibatis.annotations.Mapper;

/** freee との月次比較の状態（法人×月、一致の記録と再確認）。 */
@Mapper
public interface GlFreeeComparisonMapper extends BaseMapper<GlFreeeComparison> {
}
