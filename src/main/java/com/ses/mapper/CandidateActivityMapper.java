package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.CandidateActivity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 候補者ステージ変更履歴マッパー
 */
@Mapper
public interface CandidateActivityMapper extends BaseMapper<CandidateActivity> {

    // 変更者名は候補者と同一tenantの有効ユーザーだけを解決し、他tenantの氏名を漏らさない（#838）。
    @Select("SELECT a.*, CASE WHEN u.real_name IS NOT NULL AND TRIM(u.real_name) <> '' "
            + "THEN u.real_name ELSE u.username END AS changed_by_name "
            + "FROM t_candidate_activity a "
            + "INNER JOIN t_candidate c ON c.id = a.candidate_id AND c.deleted_flag = 0 "
            + "LEFT JOIN sys_user u ON u.id = a.changed_by AND u.tenant_id = c.tenant_id "
            + "AND u.deleted_flag = 0 "
            + "WHERE a.candidate_id = #{candidateId} AND c.tenant_id = #{tenantId} "
            + "ORDER BY a.changed_at DESC, a.id DESC")
    List<CandidateActivity> selectByCandidateIdForTenant(@Param("candidateId") Long candidateId,
                                                         @Param("tenantId") String tenantId);
}
