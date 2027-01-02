// 雇用勤怠本人画面（attendance-leave-overtime-compliance / T070、方式A休憩区間 / R2-P1-02）
(() => {
    const month = document.getElementById('attendanceMonth');
    const form = document.getElementById('attendanceDayForm');
    if (!month || !form) return;
    let currentRow = null;
    let loadSeq = 0;
    // サーバーの今日は Asia/Tokyo 基準。ブラウザの現地日付で当月・max を決めると
    // 時差のある環境で当日の実績が選べない／未来日が選べてしまう（#643）。
    const tokyo = Object.fromEntries(new Intl.DateTimeFormat('en-US', {
        timeZone: 'Asia/Tokyo', year: 'numeric', month: '2-digit', day: '2-digit'
    }).formatToParts(new Date()).map(part => [part.type, part.value]));
    const currentMonth = `${tokyo.year}-${tokyo.month}`;
    const today = `${currentMonth}-${tokyo.day}`;
    // 再読み込みしても見ていた月を保つ（#1840）。未来の月は実績を入れられないため選べない。
    const requested = new URLSearchParams(window.location?.search || '').get('month') || '';
    month.max = currentMonth;
    month.value = /^\d{4}-(0[1-9]|1[0-2])$/.test(requested) && requested <= currentMonth ? requested : currentMonth;
    // #643: 実績の日付は当日まで（サーバーでも同じ検証を行う）。
    limitDateToMonth();
    month.addEventListener('change', () => {
        if (!month.value || month.value > currentMonth) month.value = currentMonth;
        // 前の月の版数・状態のまま保存・提出しないよう、読み込みが終わるまで持ち越さない
        currentRow = null;
        limitDateToMonth();
        if (window.history?.replaceState && window.location?.href) {
            const url = new URL(window.location.href);
            url.searchParams.set('month', month.value);
            window.history.replaceState(window.history.state, '', url);
        }
        load(true);
    });
    document.getElementById('attendanceSubmit').addEventListener('click', submit);
    document.getElementById('attendanceWithdraw').addEventListener('click', withdraw);
    form.addEventListener('submit', save);
    ['attendanceClockIn', 'attendanceClockOut'].forEach(id => {
        document.getElementById(id).addEventListener('input', updateNextDayHint);
        document.getElementById(id).addEventListener('change', updateNextDayHint);
    });
    document.getElementById('attendanceBreakAdd').addEventListener('click', () => addBreakRow());
    addBreakRow();
    document.getElementById('attendanceDayBody').addEventListener('click', event => {
        const button = event.target.closest('[data-action="delete"]');
        if (!button) return;
        confirmDialog(t('attendance.delete', '削除'),
            t('attendance.deleteConfirm', 'この日の勤怠を削除しますか？'), true).then(confirmed => {
            if (!confirmed) return;
            pwaRequest('DELETE', {
                month: month.value,
                workDate: button.dataset.date
            }).then(result => handleMutation(result, true)).catch(showError);
        });
    });
    // 圏外下書きが同期送信されたら表・合計を読み直す（#1241追加指摘と同型）。
    // renderは表と状態だけを描き直し、入力フォームの値は触らない。
    window.addEventListener('ses:pwa-synced', event => {
        const screens = (event.detail && event.detail.screens) || [];
        if (screens.includes('attendance')) load();
    });
    load(true);

    /** lock=true の間は入力・提出を止める。同期後の背景の読み直しでは入力中の欄を触らない。 */
    function load(lock) {
        const seq = ++loadSeq;
        document.getElementById('attendanceSubmit').disabled = true;
        if (lock) setFormDisabled(true);
        fetch(`/api/my/attendance?month=${encodeURIComponent(month.value)}`, { cache: 'no-store' }).then(read).then(data => {
            // 遅れて届いた前の月・前の状態で表示を戻さない（#1843）
            if (seq !== loadSeq) return;
            if (data.code !== 200) {
                setFormDisabled(false);
                return showError(data.message);
            }
            const row = (data.data.months || [])[0];
            currentRow = row || null;
            render(row);
        }).catch(error => {
            if (seq !== loadSeq) return;
            // 圏外でも下書きは入力できるように、フォームだけ戻す
            setFormDisabled(false);
            showError(error);
        });
    }

    function setFormDisabled(disabled) {
        form.querySelectorAll('input,select,button').forEach(el => { el.disabled = disabled; });
    }

    /** 日付欄を対象月の中（当日まで）に限る。 */
    function limitDateToMonth() {
        const date = document.getElementById('attendanceDate');
        const [year, monthNumber] = month.value.split('-').map(Number);
        const last = `${month.value}-${String(new Date(year, monthNumber, 0).getDate()).padStart(2, '0')}`;
        date.min = `${month.value}-01`;
        date.max = last < today ? last : today;
        if (date.value && (date.value < date.min || date.value > date.max)) date.value = '';
    }

    /** 送る前に分かる誤り（#1836・#1837）。サーバーでも検証する。 */
    function inputError(body) {
        if (!body.workDate) return t('error.attendance.dateRequired', '日付を入力してください');
        if (body.workDate.slice(0, 7) !== month.value) return t('error.attendance.dateOutsideMonth', '対象月内の日付を指定してください');
        if (!body.clockIn || !body.clockOut) return t('error.attendance.timeRequired', '出勤と退勤の時刻を両方入力してください');
        if (body.breaks.some(b => !b.startTime || !b.endTime || b.startTime === b.endTime)) {
            return t('error.attendance.breakInvalid', '休憩区間が不正です（開始は終了より前で、勤務の範囲内で指定してください）');
        }
        return null;
    }

    function render(row) {
        const state = document.getElementById('attendanceState');
        // #1132: 本人も月の時間外・深夜・休日の合計を確認できるようにする。
        state.textContent = row ? `${t('attendance.status', '状態')}: ${statusLabel(row.status)} / ${t('attendance.totalMinutes', '実働(分)')}: ${row.workedMinutes || 0} / ${t('attendance.overtimeMinutes', '時間外(分)')}: ${row.overtimeMinutes || 0} / ${t('attendance.lateNightMinutes', '深夜(分)')}: ${row.lateNightMinutes || 0} / ${t('attendance.holidayMinutes', '休日(分)')}: ${row.holidayMinutes || 0}` : t('attendance.noRecord', 'まだ入力がありません');
        const locked = row && !['入力中', '差戻し'].includes(row.status);
        document.getElementById('attendanceSubmit').disabled = !row || locked;
        // #1779: 承認前（提出済）だけ本人が取り下げて再編集できる。承認済・締め済では出さない。
        document.getElementById('attendanceWithdraw').classList.toggle('d-none', !row || row.status !== '提出済');
        setFormDisabled(!!locked);
        document.getElementById('attendanceDayBody').innerHTML = (row?.days || []).map(day => `<tr><td>${esc(day.workDate)}${day.proxyInputBy ? ' <span class="status-badge status-warning text-nowrap">' + esc(t('attendance.proxy.inputBadge', '代行入力')) + '</span>' + (day.proxyInputByName ? ' <span class="text-muted small">' + esc(day.proxyInputByName) + '</span>' : '') : ''}</td><td>${esc(day.clockIn || '')}</td><td class="text-nowrap">${esc(SES.util.clockOutLabel(day.clockIn, day.clockOut))}</td><td>${esc(day.breakMinutes || 0)}</td><td>${esc(breakText(day))}</td><td class="text-end">${esc(day.workedMinutes ?? 0)}</td><td class="text-end">${esc(day.overtimeMinutes ?? 0)}</td><td class="text-end">${esc(day.lateNightMinutes ?? 0)}</td><td class="text-end">${esc(day.holidayMinutes ?? 0)}</td><td>${esc(workTypeLabel(day.workType))}</td><td>${locked ? '' : `<button type="button" class="btn btn-sm btn-outline-danger" data-action="delete" data-date="${esc(day.workDate)}">${esc(t('attendance.delete','削除'))}</button>`}</td></tr>`).join('');
    }

    // 状態・勤務区分の内部値（日本語）を表示言語へ変換する。未知の値はそのまま表示する（#480）。
    function statusLabel(status) {
        const keys = {
            '入力中': 'attendance.status.input',
            '提出済': 'attendance.status.submitted',
            '差戻し': 'attendance.status.returned',
            '承認済': 'attendance.status.approved',
            '締め済': 'attendance.status.closed'
        };
        return status && keys[status] ? t(keys[status], status) : (status || '');
    }

    function workTypeLabel(workType) {
        const keys = {
            '通常': 'attendance.workType.normal',
            '所定休日': 'attendance.workType.scheduledHoliday',
            '法定休日': 'attendance.workType.legalHoliday'
        };
        return workType && keys[workType] ? t(keys[workType], workType) : (workType || '');
    }

    function breakText(day) {
        const intervals = (day.breaks || []).filter(b => b.startTime && b.endTime);
        if (intervals.length === 0) return '';
        return intervals.map(b => `${b.startTime}-${b.endTime}`).join(', ');
    }

    function addBreakRow(breaks) {
        const container = document.getElementById('attendanceBreaks');
        const row = document.createElement('div');
        // 「×」が次の行へ落ちないよう1行に固定する（#959）
        row.className = 'd-flex flex-nowrap gap-1 align-items-center mb-1 break-row';
        row.innerHTML = `<div class="flex-fill"><input type="time" class="form-control form-control-sm break-start" aria-label="${esc(t('a11y.breakStart','休憩開始'))}"></div>` +
            `<div class="flex-fill"><input type="time" class="form-control form-control-sm break-end" aria-label="${esc(t('a11y.breakEnd','休憩終了'))}"></div>` +
            `<div class="flex-shrink-0"><button type="button" class="btn btn-sm btn-outline-danger break-remove" title="${esc(t('attendance.breakRemove','削除'))}">&times;</button></div>`;
        row.querySelector('.break-remove').addEventListener('click', () => row.remove());
        container.appendChild(row);
        if (breaks && breaks[0]) {
            row.querySelector('.break-start').value = breaks[0].startTime || '';
            row.querySelector('.break-end').value = breaks[0].endTime || '';
        }
        return row;
    }

    function save(event) {
        event.preventDefault();
        const breaks = [];
        document.querySelectorAll('#attendanceBreaks .break-row').forEach(row => {
            const start = row.querySelector('.break-start').value;
            const end = row.querySelector('.break-end').value;
            if (start || end) breaks.push({ startTime: start || null, endTime: end || null });
        });
        const body = { workDate: value('attendanceDate'), clockIn: value('attendanceClockIn') || null, clockOut: value('attendanceClockOut') || null, breaks, workType: value('attendanceWorkType') };
        const invalid = inputError(body);
        if (invalid) return showError(invalid);
        pwaRequest('POST', body).then(result => handleMutation(result, false)).catch(showError);
    }

    function submit() {
        // 提出後は本人で編集・取消できないため、実行前に必ず確認する（#479）。
        confirmDialog(t('attendance.submit', '提出'),
            t('attendance.submitConfirm', 'この月の勤怠を提出します。提出後は編集できません。よろしいですか？'), false)
            .then(confirmed => {
                if (!confirmed) return;
                fetch(`/api/my/attendance/submit?month=${encodeURIComponent(month.value)}`, { method: 'POST', headers: SES.csrf.header() })
                    .then(read).then(data => handle(data, t('attendance.done.submitted', '勤怠を提出しました'))).catch(showError);
            });
    }

    function withdraw() {
        // #1779: 理由は任意。入力すれば承認者への通知に残る。
        Swal.fire({
            title: t('attendance.withdraw', '提出を取り下げる'),
            text: t('attendance.withdrawConfirm', '提出を取り下げて入力中に戻します。修正後に再提出できます。'),
            icon: 'question',
            input: 'textarea',
            inputLabel: t('attendance.withdrawReason', '取下げ理由（任意）'),
            inputAttributes: { maxlength: '500' },
            showCancelButton: true,
            confirmButtonText: t('common.ok', 'OK'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        }).then(result => {
            if (!result.isConfirmed) return;
            fetch('/api/my/attendance/withdraw', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json', ...SES.csrf.header() },
                body: JSON.stringify({ month: month.value, reason: result.value || null })
            }).then(read).then(data => handle(data, t('attendance.done.withdrawn', '提出を取り下げました'))).catch(showError);
        });
    }

    function confirmDialog(title, text, danger) {
        return Swal.fire({
            title, text,
            icon: danger ? 'warning' : 'question',
            showCancelButton: true,
            confirmButtonColor: danger ? '#d33' : undefined,
            confirmButtonText: t('common.ok', 'OK'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        }).then(result => result.isConfirmed);
    }

    function handle(data, doneMessage) {
        if (data.code !== 200) return showError(data.message);
        clearError();
        SES.toast.success(doneMessage);
        load(true);
    }
    function handleMutation(result, deleted) {
        if (result && (result.skipped || result.paused || result.expired)) {
            // 送信を確かめられなかった時に「保存しました」と出さない（#1836）
            showError(t('pwa.notConfirmed', '保存できたか確認できませんでした。一覧を確認し、無ければもう一度操作してください'));
            load(true);
            return;
        }
        if (result && result.conflict) {
            showError(t('error.pwa.conflict', 'サーバー側で変更がありました。下部の競合内容を確認してください'));
            return;
        }
        clearError();
        if (result && result.queued) {
            SES.toast.info(t('pwa.queued', '端末に保存しました。オンライン復帰後に同期します'));
            return;
        }
        // 保存できたことを知らせる（#1275）。
        SES.toast.success(deleted ? t('common.deleted', '削除しました') : t('common.saved', '保存しました'));
        load(true);
    }
    // 退勤が出勤より前の時刻なら翌日として計算されるため、入力中にも示す（#1275）。
    function updateNextDayHint() {
        const clockIn = value('attendanceClockIn');
        const clockOut = value('attendanceClockOut');
        document.getElementById('attendanceNextDayHint').classList.toggle('d-none',
            !SES.util.isNextDayClockOut(clockIn, clockOut));
    }
    function pwaRequest(method, payload) {
        return SES.pwaQueue.request({
            screen: 'attendance', method, path: '/api/my/pwa/attendance/daily',
            month: month.value, baseVersion: Number(currentRow?.version || 0),
            resourceKey: `attendance:${month.value}`, payload
        });
    }
    function read(response) { return response.json(); }
    function value(id) { return document.getElementById(id).value; }
    function t(key, fallback) { return SES.i18n.t(key, fallback); }
    function esc(value) { return SES.escapeHtml(String(value ?? '')); }
    function clearError() { document.getElementById('attendanceError').classList.add('d-none'); }
    function showError(error) {
        const el = document.getElementById('attendanceError');
        // Errorインスタンスをそのまま文字列化すると「Error: ...」になるため本文だけ出す（#478）。
        const message = SES.errorText(error, t('attendance.error', '勤怠の処理に失敗しました'));
        // #1192: 未紐付けは共通案内（入力無効化付き）だけにし、短い文言を重ねない。
        if (SES.myNotLinked.isMessage(message)) { SES.myNotLinked.show(); el.classList.add('d-none'); return; }
        el.textContent = message;
        el.classList.remove('d-none');
        // 入力欄は一覧の下にあり、上の枠だけでは気づけない（#1836）
        SES.toast.error(message);
        if (el.scrollIntoView) el.scrollIntoView({ block: 'nearest' });
    }
})();
