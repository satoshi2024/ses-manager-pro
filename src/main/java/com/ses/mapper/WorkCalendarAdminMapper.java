package com.ses.mapper;

import com.ses.dto.attendance.calendar.WorkCalendarDayCount;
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
