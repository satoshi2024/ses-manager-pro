package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.EmployeeAttendance;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface EmployeeAttendanceMapper extends BaseMapper<EmployeeAttendance> {

    /**
     * 指定期間にその人が代行入力した日次行を持つ要員ID（重複なし）。
     * 管理一覧で承認ボタンを出し分けるためだけに使い、日次行自体は物化しない。
     */
    @Select("""
            <script>
            SELECT DISTINCT engineer_id
            FROM t_employee_attendance
            WHERE proxy_input_by = #{proxyInputBy}
              AND work_date &gt;= #{fromDate}
              AND work_date &lt;= #{toDate}
              AND deleted_flag = 0
              AND engineer_id IN
              <foreach collection="engineerIds" item="engineerId" open="(" separator="," close=")">
                #{engineerId}
              </foreach>
            </script>
            """)
    List<Long> selectEngineerIdsProxyInputBy(@Param("proxyInputBy") Long proxyInputBy,
                                             @Param("fromDate") LocalDate fromDate,
                                             @Param("toDate") LocalDate toDate,
                                             @Param("engineerIds") List<Long> engineerIds);
}
