package com.ses.mapper;

import com.ses.dto.attendance.calendar.WorkCalendarDayCount;
import com.ses.dto.attendance.calendar.WorkCalendarLeaveRow;
import com.ses.entity.WorkCalendar;
import com.ses.entity.WorkCalendarDay;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

/** 休日の設定の画面だけが使う照会と書込み（読む側の {@code WorkCalendarMapper} とは分ける）。 */
@Mapper
public interface WorkCalendarAdminMapper {

    /**
     * 同じ範囲の暦の行を排他 lock して返す（ID昇順。有効・無効を問わない）。重なりの検査と登録を直列にする。行が1件も無い範囲では
     * {@code REPEATABLE READ} の gap lock が同時の登録どうしを止め（片方が deadlock で 409 になる）、二重に登録できない。
     * 範囲の見方は読む側（{@code AttendanceCalculator.resolveCalendar}）と同じ: 要員が付いていれば要員、組織が付いていれば組織、
     * 法人だけなら法人、どれも無ければ全社。
     */
    @Select("""
            <script>
            SELECT * FROM m_work_calendar WHERE deleted_flag = 0
            <choose>
              <when test='engineerId != null'>AND engineer_id = #{engineerId}</when>
              <when test='organizationId != null'>AND organization_id = #{organizationId} AND engineer_id IS NULL</when>
              <when test='legalEntityId != null'>AND legal_entity_id = #{legalEntityId}
                AND organization_id IS NULL AND engineer_id IS NULL</when>
              <otherwise>AND legal_entity_id IS NULL AND organization_id IS NULL AND engineer_id IS NULL</otherwise>
            </choose>
            ORDER BY id FOR UPDATE
            </script>
            """)
    List<WorkCalendar> selectScopeForUpdate(@Param("legalEntityId") Long legalEntityId,
                                            @Param("organizationId") Long organizationId,
                                            @Param("engineerId") Long engineerId);

    /** 日をまとめて登録する（同じ日があれば置き換える）。 */
    @Insert("""
            <script>
            INSERT INTO m_work_calendar_day (calendar_id, calendar_date, day_type, scheduled_minutes, day_name)
            VALUES
            <foreach collection='days' item='day' separator=','>
              (#{calendarId}, #{day.calendarDate}, #{day.dayType}, #{day.scheduledMinutes}, #{day.dayName})
            </foreach>
            ON DUPLICATE KEY UPDATE day_type = VALUES(day_type), scheduled_minutes = VALUES(scheduled_minutes),
              day_name = VALUES(day_name)
            </script>
            """)
    int upsertDays(@Param("calendarId") Long calendarId, @Param("days") List<WorkCalendarDay> days);

    /** 暦ごとの日の件数と休日の件数。 */
    @Select("""
            <script>
            SELECT calendar_id AS calendarId, COUNT(*) AS dayCount,
                   SUM(CASE WHEN day_type IN ('所定休日', '法定休日') THEN 1 ELSE 0 END) AS holidayCount
            FROM m_work_calendar_day
            WHERE calendar_id IN
            <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            GROUP BY calendar_id
            </script>
            """)
    List<WorkCalendarDayCount> countDays(@Param("ids") List<Long> ids);

    /** 期間の中の、登録済みの日の件数。 */
    @Select("SELECT COUNT(*) FROM m_work_calendar_day WHERE calendar_id = #{calendarId} "
            + "AND calendar_date >= #{from} AND calendar_date <= #{to}")
    long countDaysBetween(@Param("calendarId") Long calendarId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** この暦で計算済みの勤怠の日数。 */
    @Select("SELECT COUNT(*) FROM t_employee_attendance WHERE work_calendar_id = #{calendarId} AND deleted_flag = 0")
    long countAttendance(@Param("calendarId") Long calendarId);

    /** この暦で計算済みの勤怠のうち、指定した日のもの。 */
    @Select("""
            <script>
            SELECT COUNT(*) FROM t_employee_attendance
            WHERE work_calendar_id = #{calendarId} AND deleted_flag = 0 AND work_date IN
            <foreach collection='dates' item='date' open='(' separator=',' close=')'>#{date}</foreach>
            </script>
            """)
    long countAttendanceOn(@Param("calendarId") Long calendarId, @Param("dates") List<LocalDate> dates);

    /** この暦で計算済みの勤怠のうち、指定した日のもので、月が提出済み・承認済み・締め済みのもの。 */
    @Select("""
            <script>
            SELECT COUNT(*) FROM t_employee_attendance a
            WHERE a.work_calendar_id = #{calendarId} AND a.deleted_flag = 0 AND a.work_date IN
            <foreach collection='dates' item='date' open='(' separator=',' close=')'>#{date}</foreach>
              AND EXISTS (SELECT 1 FROM t_attendance_month m
                          WHERE m.engineer_id = a.engineer_id AND m.deleted_flag = 0
                            AND m.status IN ('提出済', '承認済', '締め済')
                            AND YEAR(m.work_month) = YEAR(a.work_date) AND MONTH(m.work_month) = MONTH(a.work_date))
            </script>
            """)
    long countConfirmedAttendanceOn(@Param("calendarId") Long calendarId, @Param("dates") List<LocalDate> dates);

    /**
     * 期間に掛かる、この範囲の要員の申請中・差戻し・承認済みの休暇。休暇の分の計算は申請の行の要員・組織・法人で暦を引く
     * （個人 → 組織 → 法人の順。全社の暦は使わない）。休暇の期間の全てを上の範囲の有効な暦が覆うものは、この範囲の暦を読まないため除く。
     * 却下・取下げは承認の行だけが変わり、休暇の行は「申請中」のまま残るため、承認の行を見て除く（重複の検査
     * {@code LeaveServiceImpl} と同じ扱い）。差戻しも承認の行だけが変わり、再提出できるため数える。
     */
    @Select("""
            <script>
            SELECT l.start_date AS startDate, l.end_date AS endDate, l.status AS status
            FROM t_leave_request l
            LEFT JOIN t_approval_request a ON a.id = l.approval_request_id
            WHERE l.deleted_flag = 0 AND l.status IN ('申請中', '差戻し', '承認済')
              AND (l.status = '承認済' OR a.id IS NULL OR a.status NOT IN ('rejected', 'withdrawn'))
              AND l.start_date &lt;= #{to} AND l.end_date &gt;= #{from}
            <choose>
              <when test='engineerId != null'>AND l.engineer_id = #{engineerId}</when>
              <when test='organizationId != null'>AND l.organization_id = #{organizationId}
                AND NOT EXISTS (SELECT 1 FROM m_work_calendar c WHERE c.deleted_flag = 0 AND c.status = '有効'
                  AND c.engineer_id = l.engineer_id
                  AND c.valid_from &lt;= l.start_date AND (c.valid_to IS NULL OR c.valid_to &gt;= l.end_date))</when>
              <otherwise>AND l.legal_entity_id = #{legalEntityId}
                AND NOT EXISTS (SELECT 1 FROM m_work_calendar c WHERE c.deleted_flag = 0 AND c.status = '有効'
                  AND (c.engineer_id = l.engineer_id
                    OR (c.organization_id = l.organization_id AND c.engineer_id IS NULL))
                  AND c.valid_from &lt;= l.start_date AND (c.valid_to IS NULL OR c.valid_to &gt;= l.end_date))</otherwise>
            </choose>
            </script>
            """)
    List<WorkCalendarLeaveRow> selectLeaves(@Param("legalEntityId") Long legalEntityId,
                                            @Param("organizationId") Long organizationId,
                                            @Param("engineerId") Long engineerId,
                                            @Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * この範囲の要員の、期間の中の計算済みの勤怠の件数（新しく覆う期間の影響。上の範囲の暦で計算したものは除く）。{@code confirmedOnly} は
     * 月が提出済み・承認済み・締め済みのものだけ。
     */
    @Select("""
            <script>
            SELECT COUNT(*) FROM t_employee_attendance a
            LEFT JOIN m_work_calendar c ON c.id = a.work_calendar_id
            WHERE a.deleted_flag = 0 AND a.work_date &gt;= #{from} AND a.work_date &lt;= #{to}
            <choose>
              <when test='engineerId != null'>AND a.engineer_id = #{engineerId}</when>
              <when test='organizationId != null'>AND a.organization_id = #{organizationId} AND c.engineer_id IS NULL</when>
              <otherwise>AND a.legal_entity_id = #{legalEntityId} AND c.engineer_id IS NULL AND c.organization_id IS NULL</otherwise>
            </choose>
            <if test='confirmedOnly'>
              AND EXISTS (SELECT 1 FROM t_attendance_month m
                          WHERE m.engineer_id = a.engineer_id AND m.deleted_flag = 0
                            AND m.status IN ('提出済', '承認済', '締め済')
                            AND YEAR(m.work_month) = YEAR(a.work_date) AND MONTH(m.work_month) = MONTH(a.work_date))
            </if>
            </script>
            """)
    long countScopeAttendance(@Param("legalEntityId") Long legalEntityId, @Param("organizationId") Long organizationId,
                              @Param("engineerId") Long engineerId, @Param("from") LocalDate from,
                              @Param("to") LocalDate to, @Param("confirmedOnly") boolean confirmedOnly);

    /** 有効期間の外（始まりより前か終わりより後）に出る、計算済みの勤怠の日。 */
    @Select("""
            SELECT DISTINCT work_date FROM t_employee_attendance
            WHERE work_calendar_id = #{calendarId} AND deleted_flag = 0
              AND (work_date < #{from} OR work_date > #{to})
            ORDER BY work_date
            """)
    List<LocalDate> selectAttendanceDatesOutside(@Param("calendarId") Long calendarId, @Param("from") LocalDate from,
                                                 @Param("to") LocalDate to);
}
