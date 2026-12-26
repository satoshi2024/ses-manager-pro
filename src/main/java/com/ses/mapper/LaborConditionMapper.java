package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.LaborCondition;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface LaborConditionMapper extends BaseMapper<LaborCondition> {

    /**
     * 対象者の行を lock した後に、その人の版を現在値で読み直す（#1320）。
     * lock 前の通常 SELECT で REPEATABLE-READ の読み取り時点が決まってしまうため、
     * 同時確定の重なり判定は通常 SELECT では先行確定が見えない。
     * {@code FOR UPDATE} の現在読み取りなら、lock 解放後に確定済みの版も見える。
     * 対象者の判定は {@code LaborConditionServiceImpl.selectForPerson} と同じ
     * （要員と候補者の両方がある版はどちらか一方の一致で拾う）。
     */
    @Select("<script>"
            + "SELECT * FROM t_labor_condition "
            + "WHERE tenant_id = #{tenantId} AND deleted_flag = 0 "
            + "<choose>"
            + "<when test='engineerId != null and candidateId != null'>"
            + "AND (engineer_id = #{engineerId} OR candidate_id = #{candidateId}) "
            + "</when>"
            + "<when test='engineerId != null'>AND engineer_id = #{engineerId} </when>"
            + "<otherwise>AND candidate_id = #{candidateId} </otherwise>"
            + "</choose>"
            + "ORDER BY effective_from DESC, id DESC FOR UPDATE"
            + "</script>")
    List<LaborCondition> selectForPersonForUpdate(@Param("engineerId") Long engineerId,
                                                  @Param("candidateId") Long candidateId,
                                                  @Param("tenantId") String tenantId);

    /** lock 取得後に1版を現在値で読み直す（#1320）。 */
    @Select("SELECT * FROM t_labor_condition "
            + "WHERE tenant_id = #{tenantId} AND id = #{id} AND deleted_flag = 0 FOR UPDATE")
    LaborCondition selectByIdForUpdate(@Param("id") Long id,
                                       @Param("tenantId") String tenantId);
}
