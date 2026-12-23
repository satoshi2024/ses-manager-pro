package com.ses.mapper;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.WorkplaceLimitationNotice;
import org.apache.ibatis.annotations.Mapper;

/** 抵触日の通知は追記専用。更新・削除は mapper 層でも拒否する。 */
@Mapper
public interface WorkplaceLimitationNoticeMapper extends AppendOnlyMapper<WorkplaceLimitationNotice> {

    @Override
    default String appendOnlyTable() {
        return "t_workplace_limitation_notice";
    }
}
