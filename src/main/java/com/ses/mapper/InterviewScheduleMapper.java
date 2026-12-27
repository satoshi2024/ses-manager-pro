package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.InterviewSchedule;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface InterviewScheduleMapper extends BaseMapper<InterviewSchedule> {

    /**
     * 要員が対象か参加者になっている、{@code from} 以降に始まる面談・1on1の件数（#1510）。
     * 取消・実施済は数えない。
     */
    @org.apache.ibatis.annotations.Select("""
            SELECT COUNT(*) FROM t_interview_schedule s
            WHERE s.tenant_id = #{tenantId} AND s.deleted_flag = 0
              AND s.start_at >= #{from}
              AND s.status NOT IN ('CANCELLED', 'DONE')
              AND (EXISTS (SELECT 1 FROM t_interview_participant p
                           WHERE p.schedule_id = s.id AND p.tenant_id = s.tenant_id AND p.deleted_flag = 0
                             AND p.participant_type = 'ENGINEER' AND p.participant_id = #{engineerId})
                OR (s.subject_type = 'PROPOSAL' AND EXISTS (SELECT 1 FROM t_proposal pr
                           WHERE pr.id = s.subject_id AND pr.engineer_id = #{engineerId} AND pr.deleted_flag = 0))
                OR (s.subject_type = 'ONE_ON_ONE' AND EXISTS (SELECT 1 FROM t_one_on_one_request o
                           WHERE o.id = s.subject_id AND o.engineer_id = #{engineerId} AND o.deleted_flag = 0)))
            """)
    long countRemainingForEngineer(@org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                                   @org.apache.ibatis.annotations.Param("engineerId") Long engineerId,
                                   @org.apache.ibatis.annotations.Param("from") java.time.LocalDateTime from);
}
