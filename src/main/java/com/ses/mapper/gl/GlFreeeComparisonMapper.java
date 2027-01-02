package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlFreeeComparison;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** freee との月次比較の状態（法人×月、一致の記録と再確認）。 */
@Mapper
public interface GlFreeeComparisonMapper extends BaseMapper<GlFreeeComparison> {

    /** 月の取込を 1 本にするための lock（#1903）。ほかの取込が持っていれば待たずに失敗する。 */
    @Select("SELECT id FROM t_gl_freee_comparison WHERE id = #{id} FOR UPDATE NOWAIT")
    Long lockForImport(@Param("id") Long id);
}
