package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlFreeeTrialSnapshot;
import org.apache.ibatis.annotations.Mapper;

/** freee 試算表の取込スナップショット（取込値と取込日時を残す）。 */
@Mapper
public interface GlFreeeTrialSnapshotMapper extends BaseMapper<GlFreeeTrialSnapshot> {
}
