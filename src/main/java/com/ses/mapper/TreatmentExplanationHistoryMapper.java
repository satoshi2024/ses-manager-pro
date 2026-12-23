package com.ses.mapper;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.TreatmentExplanationHistory;
import org.apache.ibatis.annotations.Mapper;

/** 待遇の説明の記録は追記専用。更新・削除は mapper 層でも拒否する（DBはV246のtrigger）。 */
@Mapper
public interface TreatmentExplanationHistoryMapper extends AppendOnlyMapper<TreatmentExplanationHistory> {

    @Override
    default String appendOnlyTable() {
        return "t_treatment_explanation_history";
    }
}
