package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlFixedAsset;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 固定資産・繰延資産台帳マッパー。 */
@Mapper
public interface GlFixedAssetMapper extends BaseMapper<GlFixedAsset> {

    /** 行を FOR UPDATE で取る（同時に押した時に直列にする。#1646）。 */
    @Select("SELECT * FROM t_fixed_asset WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0 FOR UPDATE")
    GlFixedAsset selectByIdForUpdate(@Param("id") Long id, @Param("tenantId") String tenantId);
}
