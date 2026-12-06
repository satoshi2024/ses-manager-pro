package com.ses.service.attendance;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.dto.attendance.calendar.WorkCalendarCreateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDaysRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDetailDto;
import com.ses.dto.attendance.calendar.WorkCalendarDto;
import com.ses.dto.attendance.calendar.WorkCalendarGenerateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarHolidayRequest;
import com.ses.dto.attendance.calendar.WorkCalendarSaveResult;
import com.ses.dto.attendance.calendar.WorkCalendarStatusRequest;
import com.ses.dto.attendance.calendar.WorkCalendarUpdateRequest;

/**
 * 休日の設定（勤務の暦）の登録・編集。
 *
 * <p>暦を読む側（{@code AttendanceCalculator}・{@code ServiceSlaCalculator}・{@code StaffingCapacityServiceImpl}・
 * {@code WorkCalendarConditionEvaluator}）の規則は変えない。登録する区分は、3つの読み手の全てが同じ意味に読む値だけにする。</p>
 */
public interface WorkCalendarAdminService {

    IPage<WorkCalendarDto> page(long current, long size, String scopeType, String status, String keyword);

    /** 暦と、指定した期間の日（期間の指定が無ければ暦の有効期間の全ての日）。 */
    WorkCalendarDetailDto detail(Long id, java.time.LocalDate from, java.time.LocalDate to);

    /** 暦を作り、曜日の規則（複製の元・祝日の一覧を含む）から日を一括で作る。 */
    WorkCalendarSaveResult create(WorkCalendarCreateRequest request);

    /** 名称と有効期間を変える。 */
    WorkCalendarSaveResult update(Long id, WorkCalendarUpdateRequest request);

    /** 有効・無効を切り替える。 */
    WorkCalendarSaveResult changeStatus(Long id, WorkCalendarStatusRequest request);

    /** 曜日の規則で日を作る（既にある日を残すか、規則で置き換えるかを選ぶ）。 */
    WorkCalendarSaveResult generate(Long id, WorkCalendarGenerateRequest request);

    /** 個別の日を直す。 */
    WorkCalendarSaveResult saveDays(Long id, WorkCalendarDaysRequest request);

    /** 祝日の一覧（CSV）の日を休日に変える。 */
    WorkCalendarSaveResult applyHolidays(Long id, WorkCalendarHolidayRequest request);
}
