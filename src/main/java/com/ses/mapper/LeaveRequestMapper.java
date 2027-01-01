package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.LeaveRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface LeaveRequestMapper extends BaseMapper<LeaveRequest> {

    /**
     * 自分が代行した休暇のうち差戻し中のもの（PR #1785 再レビュー中2）。
     * 代行者本人が画面から直して再提出できるよう、tenant内の要員・承認の行だけを返す。
     */
    @Select("""
        SELECT lr.*
        FROM t_leave_request lr
        INNER JOIN t_engineer e ON e.id = lr.engineer_id
                                AND e.tenant_id = #{tenantId}
                                AND e.deleted_flag = 0
        INNER JOIN t_approval_request ar ON ar.id = lr.approval_request_id
                                        AND ar.tenant_id = #{tenantId}
                                        AND ar.deleted_flag = 0
                                        AND ar.status = 'returned'
        WHERE lr.proxy_user_id = #{proxyUserId}
          AND lr.deleted_flag = 0
        ORDER BY lr.id DESC
        LIMIT 100
        """)
    java.util.List<LeaveRequest> selectMyProxyReturned(@Param("proxyUserId") Long proxyUserId,
                                                       @Param("tenantId") String tenantId);
}
