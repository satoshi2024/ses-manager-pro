// 休日の設定（勤務の暦）の画面
(function (window, $) {
    'use strict';

    var PAGE_SIZE = 20;
    /** 日の編集を開いた時に読み込む日数（終わりの日の無い表。サーバーの1つの表の期間の上限と同じ）。 */
    var LOADED_DAYS = 1096;
    /** 1回に保存できる日数の上限（サーバーの上限と同じ）。超える前に、保存してから次の月へ進んでもらう。 */
    var MAX_DAYS_PER_SAVE = 400;
    var MAX_DAYS_PER_MONTH = 31;
    var currentPage = 1;
    var rows = {};
    var editing = null;      // 名称・期間を変えている表
    /**
     * 日を編集している表（calendar, days: {日付: 登録済みの日}, drafts: {日付: 変えたが保存していない日}, loadedTo: 読み込んだ最後の日,
     * months: 後から読み込んだ月, month: 表示している月）。月を切り替えても変えた日を失わないよう、画面の行ではなく drafts に持つ。
     */
    var dayEditor = null;
    var closingDays = false;
    var scopeRequest = 0;    // 範囲の候補の要求の番号（遅れて届いた前の範囲の候補を使わない）

    var DAY_TYPES = [
        {value: '通常', key: 'workCalendar.dayType.working'},
        {value: '所定休日', key: 'workCalendar.dayType.scheduledHoliday'},
        {value: '法定休日', key: 'workCalendar.dayType.legalHoliday'}
    ];
    var WEEKDAY_KEYS = ['workCalendar.weekday.mon', 'workCalendar.weekday.tue', 'workCalendar.weekday.wed',
        'workCalendar.weekday.thu', 'workCalendar.weekday.fri', 'workCalendar.weekday.sat', 'workCalendar.weekday.sun'];
    var SCOPE_KEYS = {
        COMPANY: 'workCalendar.scope.company',
        LEGAL_ENTITY: 'workCalendar.scope.legalEntity',
        ORGANIZATION: 'workCalendar.scope.organization',
        ENGINEER: 'workCalendar.scope.engineer'
    };

    function t(key) {
        return SES.i18n.t(key);
    }

    function esc(value) {
        return SES.escapeHtml(value);
    }

    function editable() {
        return $('#workCalendarConfig').attr('data-editable') === 'true';
    }

    // ---------- 通信 ----------

    function request(method, url, payload, onSuccess) {
        var options = {url: url, method: method};
        if (method === 'GET') {
            options.data = payload || {};
        } else {
            options.contentType = 'application/json';
            options.data = JSON.stringify(payload);
        }
        return $.ajax(options).done(function (res) {
            if (res.code !== 200) { Toast.error(res.message); return; }
            onSuccess(res.data);
        }).fail(function (xhr) {
            Toast.error((xhr && xhr.responseJSON && xhr.responseJSON.message) || t('common.msg.networkError'));
        });
    }

    /**
     * 保存する。計算済みの勤怠・当日の全社の表に影響する時は、サーバーが何も書かずに件数を返すので、確認してから送り直す。
     */
    function save(method, url, payload, onSaved) {
        request(method, url, payload, function (result) {
            if (result.saved) { onSaved(result); return; }
            Swal.fire({
                title: t('workCalendar.confirm.title'),
                html: impactHtml(result),
                icon: 'warning',
                showCancelButton: true,
                confirmButtonText: t('workCalendar.confirm.continue'),
                cancelButtonText: t('common.btn.cancel')
            }).then(function (answer) {
                if (answer.isConfirmed) {
                    save(method, url, $.extend({}, payload, {confirmed: true}), onSaved);
                }
            });
        });
    }

    function impactHtml(result) {
        var lines = [];
        if (result.attendanceDays > 0) {
            lines.push(SES.i18n.t('workCalendar.confirm.attendance', [result.attendanceDays, result.confirmedAttendanceDays]));
            lines.push(t('workCalendar.confirm.attendanceNote'));
        }
        if (result.pendingLeaves > 0 || result.approvedLeaves > 0) {
            lines.push(SES.i18n.t('workCalendar.confirm.leave', [result.pendingLeaves, result.approvedLeaves]));
            lines.push(t('workCalendar.confirm.leaveNote'));
        }
        if (result.companyWideUncovered) {
            lines.push(t('workCalendar.confirm.uncovered'));
        }
        if (result.scopeUncovered) {
            lines.push(t('workCalendar.confirm.scopeUncovered'));
        }
        return '<div class="text-start">' + lines.map(function (line) { return '<p>' + esc(line) + '</p>'; }).join('') + '</div>';
    }

    // ---------- 一覧 ----------

    function load(page) {
        currentPage = page || 1;
        request('GET', '/api/work-calendars', {
            current: currentPage, size: PAGE_SIZE,
            scopeType: $('#searchScope').val(), status: $('#searchStatus').val(), keyword: $('#searchKeyword').val()
        }, function (data) {
            rows = {};
            (data.records || []).forEach(function (row) { rows[row.id] = row; });
            renderRows(data.records || []);
            renderPagination(data);
        });
    }

    function scopeLabel(row) {
        var label = t(SCOPE_KEYS[row.scopeType] || SCOPE_KEYS.COMPANY);
        if (row.scopeType === 'LEGAL_ENTITY') { return label + ' ' + (row.legalEntityName || row.legalEntityId); }
        if (row.scopeType === 'ORGANIZATION') { return label + ' ' + (row.organizationName || row.organizationId); }
        if (row.scopeType === 'ENGINEER') { return label + ' ' + (row.engineerName || row.engineerId); }
        return label;
    }

    function button(action, id, icon, key, style) {
        return '<button type="button" class="btn btn-sm btn-outline-' + style + ' text-nowrap" data-action="' + action
            + '" data-id="' + id + '"><i class="bi ' + icon + ' me-1"></i>' + esc(t(key)) + '</button>';
    }

    function renderRows(records) {
        var body = $('#workCalendarTableBody');
        if (!records.length) {
            body.html('<tr><td colspan="6" class="text-center text-muted py-4">' + esc(t('common.msg.noData')) + '</td></tr>');
            return;
        }
        body.html(records.map(function (row) {
            var active = row.status === '有効';
            var status = '<div class="d-inline-flex align-items-center gap-1 flex-nowrap">' + (active
                ? '<span class="status-badge status-success text-nowrap">' + esc(t('workCalendar.status.active')) + '</span>'
                : '<span class="status-badge status-secondary text-nowrap">' + esc(t('workCalendar.status.inactive')) + '</span>');
            if (row.current) {
                status += '<span class="status-badge status-info text-nowrap">' + esc(t('workCalendar.status.current')) + '</span>';
            }
            status += '</div>';
            // #565: 4つの操作ボタンを1行に固定すると1440px幅でも表の右端で見切れるため、収まらない分は折り返す
            var actions = button('days', row.id, 'bi-calendar3', editable() ? 'workCalendar.days.edit' : 'workCalendar.days.view', 'primary');
            if (editable()) {
                actions += button('edit', row.id, 'bi-pencil', 'workCalendar.edit', 'secondary')
                    + button('copy', row.id, 'bi-files', 'workCalendar.copy', 'secondary')
                    + button('toggle', row.id, 'bi-power', active ? 'workCalendar.deactivate' : 'workCalendar.activate', 'warning');
            }
            return '<tr><td class="ps-3">' + esc(row.name) + '</td><td class="text-nowrap">' + esc(scopeLabel(row)) + '</td><td>'
                // 狭い幅では「〜」の後ろだけで折り返す（日付の途中では折らない。#965）
                + '<span class="text-nowrap">' + esc(row.validFrom) + ' 〜</span> <span class="text-nowrap">' + esc(row.validTo || '') + '</span></td><td class="text-end tabular-nums text-nowrap">'
                + esc(row.dayCount) + ' (' + esc(row.holidayCount) + ')</td><td class="text-nowrap">' + status
                + '</td><td class="text-end pe-3"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">' + actions + '</div></td></tr>';
        }).join(''));
    }

    function renderPagination(data) {
        var total = Number(data.total || 0);
        var pages = Math.max(1, Math.ceil(total / PAGE_SIZE));
        $('#workCalendarPagination').html('<div class="text-muted small ps-2">'
            + esc(SES.i18n.t('workCalendar.total', [total])) + '</div><nav id="workCalendarPages"></nav>');
        SES.pagination.render('workCalendarPages', Number(data.current || 1), pages, load);
    }

    // ---------- 曜日の規則 ----------

    function dayTypeOptions(selected) {
        var known = DAY_TYPES.some(function (type) { return type.value === selected; });
        var html = DAY_TYPES.map(function (type) {
            return '<option value="' + esc(type.value) + '"' + (type.value === selected ? ' selected' : '') + '>'
                + esc(t(type.key)) + '</option>';
        }).join('');
        // 以前の版が入れた区分は、そのまま見せて選び直せるようにする（選び直すまで保存の対象にしない）。
        return known || !selected ? html : '<option value="' + esc(selected) + '" selected>' + esc(selected) + '</option>' + html;
    }

    function renderWeekRules(selector) {
        $(selector).html(WEEKDAY_KEYS.map(function (key, index) {
            var type = index < 5 ? '通常' : (index === 5 ? '所定休日' : '法定休日');
            var label = t(key);
            return '<tr data-day="' + (index + 1) + '"><td class="text-nowrap">' + esc(label) + '</td><td>'
                + '<select class="form-select form-select-sm bg-dark border-secondary text-light rule-type" aria-label="' + esc(label) + '">'
                + dayTypeOptions(type) + '</select></td><td style="max-width: 120px;">'
                + '<input type="number" min="1" max="1440" class="form-control form-control-sm bg-dark border-secondary text-light rule-minutes" '
                + 'aria-label="' + esc(label + ' ' + t('workCalendar.days.minutes')) + '" value="' + (type === '通常' ? 480 : '') + '"'
                + (type === '通常' ? '' : ' disabled') + '></td></tr>';
        }).join(''));
    }

    function readWeekRules(selector) {
        return $(selector).find('tr').map(function () {
            var type = $(this).find('.rule-type').val();
            return {
                dayOfWeek: Number($(this).attr('data-day')),
                dayType: type,
                scheduledMinutes: type === '通常' ? numberOrNull($(this).find('.rule-minutes').val()) : null
            };
        }).get();
    }

    function numberOrNull(value) {
        return value === '' || value == null ? null : Number(value);
    }

    /** 区分が稼働日でなければ所定時間を空にして入力できなくする。 */
    function syncMinutes(select, input) {
        var working = $(select).val() === '通常';
        $(input).prop('disabled', !working);
        if (working && !$(input).val()) { $(input).val(480); }
        if (!working) { $(input).val(''); }
    }

    // ---------- 登録・複製 ----------

    function fiscalYear() {
        var now = new Date();
        var start = now.getMonth() >= 3 ? now.getFullYear() : now.getFullYear() - 1;
        return {from: start + '-04-01', to: (start + 1) + '-03-31'};
    }

    function openCreate(source) {
        var period = fiscalYear();
        $('#createCopyFromId').val(source ? source.id : '');
        $('#createScope').val(source ? source.scopeType : 'COMPANY');
        $('#createName').val(source ? source.name : '');
        $('#createValidFrom').val(source ? source.validFrom : period.from);
        $('#createValidTo').val(source && source.validTo ? source.validTo : period.to);
        $('#createHolidayCsv').val('');
        $('#createHolidayFile').val('');
        $('#createHolidayType').val('所定休日');
        renderWeekRules('#createWeekRules');
        loadScopeTargets(source);
        $('#workCalendarCreateTitle').text(source ? t('workCalendar.copy.title') : t('workCalendar.new'));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('workCalendarCreateModal')).show();
    }

    function loadScopeTargets(source) {
        var scope = $('#createScope').val();
        var token = ++scopeRequest;
        var target = $('#createScopeTarget').empty();
        $('#createScopeTargetColumn').toggleClass('d-none', scope === 'COMPANY');
        // 全社の表だけでは勤怠・休暇に使えないことを、作る時点で知らせる（#1602）。
        $('#createScopeCompanyHint').toggleClass('d-none', scope !== 'COMPANY');
        var urls = {
            LEGAL_ENTITY: '/api/autocomplete/legal-entities',
            ORGANIZATION: '/api/autocomplete/organizations',
            ENGINEER: '/api/engineers/options'
        };
        if (!urls[scope]) { return; }
        request('GET', urls[scope], {}, function (items) {
            if (token !== scopeRequest) { return; }
            target.html((items || []).map(function (item) {
                var label = scope === 'LEGAL_ENTITY' ? item.id + ' ' + item.name : item.name;
                return '<option value="' + item.id + '">' + esc(label) + '</option>';
            }).join(''));
            if (!items || !items.length) { Toast.warning(t('workCalendar.scopeTarget.empty')); }
            if (source && source.scopeType === scope) {
                target.val(String(source.legalEntityId || source.organizationId || source.engineerId || ''));
            }
        });
    }

    function saveCreate() {
        var scope = $('#createScope').val();
        var targetId = numberOrNull($('#createScopeTarget').val());
        if (scope !== 'COMPANY' && targetId === null) {
            Toast.error(t('workCalendar.scopeTarget.required'));
            return;
        }
        save('POST', '/api/work-calendars', {
            scopeType: scope,
            legalEntityId: scope === 'LEGAL_ENTITY' ? targetId : null,
            organizationId: scope === 'ORGANIZATION' ? targetId : null,
            engineerId: scope === 'ENGINEER' ? targetId : null,
            name: $('#createName').val(),
            validFrom: $('#createValidFrom').val() || null,
            validTo: $('#createValidTo').val() || null,
            weekRules: readWeekRules('#createWeekRules'),
            holidayCsv: $('#createHolidayCsv').val(),
            holidayDayType: $('#createHolidayType').val(),
            copyFromId: numberOrNull($('#createCopyFromId').val())
        }, function (result) {
            bootstrap.Modal.getOrCreateInstance(document.getElementById('workCalendarCreateModal')).hide();
            Toast.success(SES.i18n.t('workCalendar.created', [result.changedDays]));
            if (scope === 'LEGAL_ENTITY') { Toast.info(t('workCalendar.guide.legalEntityCreated')); }
            notifyHolidays(result);
            load(1);
        });
    }

    function notifyHolidays(result) {
        if (result.invalidHolidayLines && result.invalidHolidayLines.length) {
            Toast.warning(SES.i18n.t('workCalendar.holiday.invalidLines', [result.invalidHolidayLines.slice(0, 20).join(', ')]));
        }
        if (result.skippedHolidays > 0) {
            Toast.info(SES.i18n.t('workCalendar.holiday.skipped', [result.skippedHolidays]));
        }
    }

    // ---------- 名称・期間 ----------

    /** 全社の表を編集する時に、同じ期間の有効な法人の表（お問い合わせの期限はそちらを使う）があることを出す。 */
    function showOverridden(selector, count) {
        $(selector).toggleClass('d-none', !(count > 0))
            .text(count > 0 ? SES.i18n.t('workCalendar.guide.overridden', [count]) : '');
    }

    function openEdit(row) {
        editing = row;
        showOverridden('#workCalendarEditOverridden', row.legalEntityCalendars);
        $('#editName').val(row.name);
        $('#editValidFrom').val(row.validFrom);
        $('#editValidTo').val(row.validTo || '');
        bootstrap.Modal.getOrCreateInstance(document.getElementById('workCalendarEditModal')).show();
    }

    function saveEdit() {
        if (!editing) { return; }
        save('PUT', '/api/work-calendars/' + editing.id, {
            name: $('#editName').val(),
            validFrom: $('#editValidFrom').val() || null,
            validTo: $('#editValidTo').val() || null,
            version: editing.version
        }, function (result) {
            bootstrap.Modal.getOrCreateInstance(document.getElementById('workCalendarEditModal')).hide();
            Toast.success(t('workCalendar.saved'));
            notifyMissingDays(result);
            load(currentPage);
        });
    }

    /** 期間を変えた後・有効にした後に、日が未登録の日があれば知らせる。 */
    function notifyMissingDays(result) {
        if (result.missingDays > 0) {
            Toast.warning(SES.i18n.t('workCalendar.missingDays', [result.missingDays]));
        }
    }

    function toggle(row) {
        var activate = row.status !== '有効';
        Swal.fire({
            title: t(activate ? 'workCalendar.activate.confirm' : 'workCalendar.deactivate.confirm'),
            text: row.name,
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t(activate ? 'workCalendar.activate' : 'workCalendar.deactivate'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (answer) {
            if (!answer.isConfirmed) { return; }
            save('PUT', '/api/work-calendars/' + row.id + '/status',
                {status: activate ? '有効' : '無効', version: row.version}, function (result) {
                    Toast.success(t('workCalendar.saved'));
                    notifyMissingDays(result);
                    load(currentPage);
                });
        });
    }

    // ---------- 日の編集 ----------

    function openDays(id, month) {
        request('GET', '/api/work-calendars/' + id, {}, function (detail) {
            var days = {};
            (detail.days || []).forEach(function (day) { days[day.date] = day; });
            dayEditor = {calendar: detail.calendar, days: days, drafts: {}, months: {},
                loadedTo: detail.calendar.validTo || plusDays(detail.calendar.validFrom, LOADED_DAYS - 1)};
            $('#workCalendarDaysTitle').text(detail.calendar.name);
            $('#workCalendarDaysUsed').toggleClass('d-none', !(detail.attendanceDays > 0))
                .text(detail.attendanceDays > 0 ? SES.i18n.t('workCalendar.days.used', [detail.attendanceDays]) : '');
            showOverridden('#workCalendarDaysOverridden', detail.legalEntityCalendars);
            var from = detail.calendar.validFrom;
            $('#daysMonth').attr('min', from.substring(0, 7))
                .attr('max', detail.calendar.validTo ? detail.calendar.validTo.substring(0, 7) : null)
                .val(month || defaultMonth(detail.calendar));
            $('#generateFrom').val(from);
            $('#generateTo').val(detail.calendar.validTo || '');
            $('#generateOverwrite').prop('checked', false);
            $('#holidayCsv').val('');
            $('#holidayFile').val('');
            renderWeekRules('#generateWeekRules');
            $('#workCalendarDayTools').toggleClass('d-none', !editable());
            $('#saveWorkCalendarDays').toggleClass('d-none', !editable());
            closingDays = false;
            $('#workCalendarDaysBody').empty();
            showMonth();
            bootstrap.Modal.getOrCreateInstance(document.getElementById('workCalendarDaysModal')).show();
        });
    }

    function plusDays(date, days) {
        var value = new Date(Number(date.substring(0, 4)), Number(date.substring(5, 7)) - 1, Number(date.substring(8, 10)) + days);
        return value.getFullYear() + '-' + pad(value.getMonth() + 1) + '-' + pad(value.getDate());
    }

    /** 選んだ月を出す。終わりの日の無い表は、最初に読み込んだ範囲の外の月をその時に読む（未登録と出さない）。 */
    function showMonth() {
        var month = $('#daysMonth').val();
        var editor = dayEditor;
        if (editor) { editor.month = month; }
        if (!editor || !/^\d{4}-\d{2}$/.test(month || '')) { renderDays(); return; }
        var from = month + '-01';
        var to = month + '-' + pad(new Date(Number(month.substring(0, 4)), Number(month.substring(5, 7)), 0).getDate());
        if (to <= editor.loadedTo || editor.calendar.validTo || editor.months[month]) { renderDays(); return; }
        request('GET', '/api/work-calendars/' + editor.calendar.id, {from: from, to: to}, function (detail) {
            (detail.days || []).forEach(function (day) { editor.days[day.date] = day; });
            editor.months[month] = true;
            if (dayEditor === editor && $('#daysMonth').val() === month) { renderDays(); }
        });
    }

    function defaultMonth(calendar) {
        var now = new Date();
        var today = now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate());
        if (today >= calendar.validFrom && (!calendar.validTo || today <= calendar.validTo)) { return today.substring(0, 7); }
        return calendar.validFrom.substring(0, 7);
    }

    function pad(value) {
        return String(value).padStart(2, '0');
    }

    function renderDays() {
        var month = $('#daysMonth').val();
        var body = $('#workCalendarDaysBody');
        if (!dayEditor || !/^\d{4}-\d{2}$/.test(month || '')) { body.empty(); return; }
        var year = Number(month.substring(0, 4));
        var number = Number(month.substring(5, 7));
        var last = new Date(year, number, 0).getDate();
        var html = '';
        for (var day = 1; day <= last; day++) {
            var date = month + '-' + pad(day);
            if (date < dayEditor.calendar.validFrom
                || (dayEditor.calendar.validTo && date > dayEditor.calendar.validTo)) { continue; }
            html += dayRow(date, new Date(year, number - 1, day).getDay(), dayEditor.drafts[date] || dayEditor.days[date]);
        }
        body.html(html || '<tr><td colspan="4" class="text-center text-muted">' + esc(t('workCalendar.days.outside')) + '</td></tr>');
    }

    function dayRow(date, weekday, day) {
        var label = date + ' (' + t(WEEKDAY_KEYS[(weekday + 6) % 7]) + ')';
        var readonly = editable() ? '' : ' disabled';
        var type = day ? day.dayType : '';
        var working = type === '通常' || type === '所定日';
        return '<tr data-date="' + date + '"><td class="text-nowrap' + (working ? '' : ' text-warning') + '">' + esc(label) + '</td>'
            + '<td><select class="form-select form-select-sm bg-dark border-secondary text-light day-type" aria-label="' + esc(label) + '"' + readonly + '>'
            + (day ? '' : '<option value="" selected>' + esc(t('workCalendar.days.missing')) + '</option>')
            + dayTypeOptions(type) + '</select></td>'
            + '<td style="max-width: 120px;"><input type="number" min="1" max="1440" class="form-control form-control-sm bg-dark border-secondary text-light day-minutes" aria-label="'
            + esc(label + ' ' + t('workCalendar.days.minutes')) + '" value="' + (day && day.scheduledMinutes != null ? esc(day.scheduledMinutes) : '') + '"'
            + (working ? readonly : ' disabled') + '></td>'
            + '<td><input type="text" maxlength="100" class="form-control form-control-sm bg-dark border-secondary text-light day-name" aria-label="'
            + esc(label + ' ' + t('workCalendar.days.name')) + '" value="' + esc(day && day.dayName ? day.dayName : '') + '"' + readonly + '></td></tr>';
    }

    /** 画面の月の行を読み、登録済みの日と違う日を drafts に入れる（同じに戻した日は外す）。 */
    function collectDrafts() {
        $('#workCalendarDaysBody tr[data-date]').each(function () {
            var date = $(this).attr('data-date');
            var before = dayEditor.days[date];
            var type = $(this).find('.day-type').val();
            if (!type) { return; }
            var minutes = type === '通常' ? numberOrNull($(this).find('.day-minutes').val()) : null;
            var name = String($(this).find('.day-name').val() || '').trim() || null;
            if (before && before.dayType === type && (before.dayName || null) === name
                && (type !== '通常' || (before.scheduledMinutes == null ? null : before.scheduledMinutes) === minutes)) {
                delete dayEditor.drafts[date];
                return;
            }
            dayEditor.drafts[date] = {date: date, dayType: type, scheduledMinutes: minutes, dayName: name};
        });
    }

    /** 変えた日（他の月で変えた日も含む）。 */
    function changedDays() {
        if (!dayEditor || !editable()) { return []; }
        collectDrafts();
        return Object.keys(dayEditor.drafts).sort().map(function (date) { return dayEditor.drafts[date]; });
    }

    /** 変えたが保存していない日があれば、捨ててよいか確かめてから続ける。 */
    function confirmDiscard(callback) {
        var count = changedDays().length;
        if (!count) { callback(); return; }
        Swal.fire({
            title: t('workCalendar.days.unsaved.title'),
            text: SES.i18n.t('workCalendar.days.unsaved', [count]),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('workCalendar.days.unsaved.discard'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (answer) {
            if (answer.isConfirmed) { dayEditor.drafts = {}; callback(); }
        });
    }

    /**
     * 月を切り替える。変えた日は月をまたいで持つが、1回に保存できる日数を次の月で超え得る時は、切り替えずに先に保存してもらう
     * （超えてからでは、保存できず全て捨てるしかない）。
     */
    function changeMonth() {
        if (dayEditor && editable()) {
            collectDrafts();
            if (Object.keys(dayEditor.drafts).length > MAX_DAYS_PER_SAVE - MAX_DAYS_PER_MONTH) {
                $('#daysMonth').val(dayEditor.month);
                Toast.warning(SES.i18n.t('workCalendar.days.tooManyDrafts', [Object.keys(dayEditor.drafts).length]));
                return;
            }
        }
        showMonth();
    }

    function afterDaysSaved(result) {
        Toast.success(SES.i18n.t('workCalendar.days.saved', [result.changedDays]));
        notifyHolidays(result);
        load(currentPage);
        openDays(dayEditor.calendar.id, $('#daysMonth').val());
    }

    function saveDays() {
        var days = changedDays();
        if (!days.length) { Toast.info(t('workCalendar.days.noChange')); return; }
        save('PUT', '/api/work-calendars/' + dayEditor.calendar.id + '/days',
            {days: days, version: dayEditor.calendar.version}, afterDaysSaved);
    }

    function generateDays() {
        confirmDiscard(executeGenerate);
    }

    function executeGenerate() {
        save('POST', '/api/work-calendars/' + dayEditor.calendar.id + '/days/generate', {
            from: $('#generateFrom').val() || null,
            to: $('#generateTo').val() || null,
            weekRules: readWeekRules('#generateWeekRules'),
            overwrite: $('#generateOverwrite').is(':checked'),
            version: dayEditor.calendar.version
        }, afterDaysSaved);
    }

    function applyHolidays() {
        confirmDiscard(executeApplyHolidays);
    }

    function executeApplyHolidays() {
        save('POST', '/api/work-calendars/' + dayEditor.calendar.id + '/holidays', {
            csv: $('#holidayCsv').val(), dayType: $('#holidayType').val(), version: dayEditor.calendar.version
        }, afterDaysSaved);
    }

    /** 祝日の一覧の file を読む。内閣府の CSV（Shift_JIS）と UTF-8 のどちらも読めるようにする。 */
    function readHolidayFile(input, target) {
        var file = input.files && input.files[0];
        if (!file) { return; }
        if (file.size > 1024 * 1024) { Toast.error(t('workCalendar.holiday.fileTooLarge')); input.value = ''; return; }
        file.arrayBuffer().then(function (buffer) {
            var text;
            try {
                text = new TextDecoder('utf-8', {fatal: true}).decode(buffer);
            } catch (e) {
                text = new TextDecoder('shift_jis').decode(buffer);
            }
            $(target).val(text);
        }).catch(function () { Toast.error(t('workCalendar.holiday.fileUnreadable')); });
    }

    $(function () {
        $('#searchForm').on('submit', function (e) { e.preventDefault(); load(1); });
        $('#newWorkCalendarButton').on('click', function () { openCreate(null); });
        $('#createScope').on('change', function () { loadScopeTargets(null); });
        $('#createWorkCalendarSave').on('click', saveCreate);
        $('#editWorkCalendarSave').on('click', saveEdit);
        $('#saveWorkCalendarDays').on('click', saveDays);
        $('#generateDays').on('click', generateDays);
        $('#applyHolidays').on('click', applyHolidays);
        $('#daysMonth').on('change', changeMonth);
        $('#workCalendarDaysModal').on('hide.bs.modal', function (e) {
            if (closingDays || !changedDays().length) { return; }
            e.preventDefault();
            confirmDiscard(function () {
                closingDays = true;
                bootstrap.Modal.getOrCreateInstance(document.getElementById('workCalendarDaysModal')).hide();
            });
        });
        $('#createHolidayFile').on('change', function () { readHolidayFile(this, '#createHolidayCsv'); });
        $('#holidayFile').on('change', function () { readHolidayFile(this, '#holidayCsv'); });
        $(document).on('change', '.rule-type', function () { syncMinutes(this, $(this).closest('tr').find('.rule-minutes')); });
        $(document).on('change', '.day-type', function () { syncMinutes(this, $(this).closest('tr').find('.day-minutes')); });
        $('#workCalendarTableBody').on('click', 'button[data-action]', function () {
            var row = rows[$(this).attr('data-id')];
            if (!row) { return; }
            var action = $(this).attr('data-action');
            if (action === 'days') { openDays(row.id); }
            if (action === 'edit') { openEdit(row); }
            if (action === 'copy') { openCreate(row); }
            if (action === 'toggle') { toggle(row); }
        });
        load(1);
    });
}(window, jQuery));
