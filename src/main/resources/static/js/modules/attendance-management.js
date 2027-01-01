// 雇用勤怠管理画面（attendance-leave-overtime-compliance / T070 / T072同期カード）
(() => {
    const month = document.getElementById('managementMonth');
    if (!month) return;
    // 承認詳細からの遷移（#746）: month は対象月、engineerId は対象要員の行の強調。
    const urlParams = new URLSearchParams(window.location.search);
    const paramMonth = urlParams.get('month');
    const highlightEngineerId = urlParams.get('engineerId');
    const now = new Date();
    month.value = paramMonth && /^\d{4}-(0[1-9]|1[0-2])$/.test(paramMonth)
        ? paramMonth
        : `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`;
    let managementCurrent = 1;
    let focusDone = false;
    const managementSize = 50;
    document.getElementById('managementReload').addEventListener('click', () => { managementCurrent = 1; load(); });
    month.addEventListener('change', () => { managementCurrent = 1; });
    const prevBtn = document.getElementById('attendanceManagementPrev');
    const nextBtn = document.getElementById('attendanceManagementNext');
    if (prevBtn) prevBtn.addEventListener('click', () => { if (managementCurrent > 1) { managementCurrent--; load(); } });
    if (nextBtn) nextBtn.addEventListener('click', () => { managementCurrent++; load(); });
    load();
    initProxyCard();
    initSyncCard();
    initDiscrepancyCard();

    function load() {
        const listMonth = month.value;
        const url = `/api/work-records/attendance?month=${encodeURIComponent(listMonth)}`
            + `&current=${managementCurrent}&size=${managementSize}`;
        fetch(url).then(r => r.json()).then(data => {
            if (data.code !== 200) return showError(data.message);
            clearError();
            const page = data.data || {};
            const total = Number(page.total || 0);
            const size = Number(page.size) || managementSize;
            const current = Math.max(1, Number(page.current) || managementCurrent);
            const pages = Math.max(1, Math.ceil(total / size) || 1);
            if (total > 0 && current > pages) {
                managementCurrent = pages;
                load();
                return;
            }
            managementCurrent = current;
            const flagsEl = document.getElementById('attendanceRoleFlags');
            const flags = flagsEl ? flagsEl.dataset : {};
            const canApprove = flags.canApprove === 'true';
            const canClose = flags.canClose === 'true';
            const canReopen = flags.canReopen === 'true';
            const canProxy = flags.canProxy === 'true';
            const currentUserId = flags.currentUserId ? Number(flags.currentUserId) : null;
            const months = page.months || [];
            document.getElementById('attendanceManagementBody').innerHTML = months.length === 0
                ? `<tr><td colspan="7" class="text-muted">${esc(SES.i18n.t('attendance.empty', '該当する勤怠がありません'))}</td></tr>`
                : months.map(row => {
                const id = encodeURIComponent(row.engineerId);
                const m = encodeURIComponent(listMonth);
                // 承認・締めの前に日次明細を確認できるよう、状態・権限によらず明細ボタンを出す（#206）
                let actions = `<button type="button" class="btn btn-sm btn-outline-info text-nowrap" data-attendance-detail="${id}" data-month="${m}" data-engineer-name="${esc(row.engineerName || row.engineerId)}">${esc(SES.i18n.t('workRecord.btn.daily', '日次明細'))}</button>`;
                if (canApprove && row.status === '提出済') {
                    actions += action(`/api/work-records/attendance/${id}/reject?month=${m}`, 'attendance.reject', '差戻し', 'btn-outline-warning');
                    // 提出者・代行提出者・日次代行入力者は自己承認できないため、承認ボタン自体を出さない。
                    const selfApproveForbidden = currentUserId !== null
                        && (Number(row.submittedBy) === currentUserId || Number(row.proxySubmittedBy) === currentUserId
                            || row.proxyInputByCurrentUser === true);
                    if (!selfApproveForbidden) actions += action(`/api/work-records/attendance/${id}/approve?month=${m}`, 'attendance.approve', '承認', 'btn-outline-success');
                }
                // #763: 再オープン承認後は「承認済」になる。API（AttendanceServiceImpl.reject）は
                // 承認済からの差戻しも受けるため、差戻しボタンを出して要員が再編集できる状態に戻せるようにする。
                // canApprove（管理者/マネージャー）はサーバー側 requireManagerRole と一致する。
                if (canApprove && row.status === '承認済') actions += action(`/api/work-records/attendance/${id}/reject?month=${m}`, 'attendance.reject', '差戻し', 'btn-outline-warning');
                if (canClose && row.status === '承認済') actions += action(`/api/work-records/attendance/${id}/close?month=${m}`, 'attendance.close', '締め', 'btn-outline-primary');
                if (canReopen && row.status === '締め済') actions += action(`/api/work-records/attendance/${id}/reopen?month=${m}`, 'attendance.reopen', '再オープン', 'btn-outline-secondary', true);
                // 代行提出（#1757）: 入力中・差戻しの月を管理者・HRが代わりに提出する
                if (canProxy && (row.status === '入力中' || row.status === '差戻し')) actions += action(`/api/work-records/attendance/${id}/proxy-submit?month=${m}`, 'attendance.proxy.submit', '代行提出', 'btn-outline-primary');
                const mins = Number(row.workedMinutes || 0);
                const hoursDisplay = `${mins.toLocaleString()}${esc(SES.i18n.t('attendance.minutesUnit', '分'))} <span class="text-muted small">(${(mins / 60).toFixed(1)}h)</span>`;
                // #1132: 承認・締めの前に月の時間外・深夜・休日が見えるようにする。
                const overtimeDisplay = minutesWithHours(row.overtimeMinutes);
                const lateNightDisplay = minutesWithHours(row.lateNightMinutes);
                const holidayDisplay = minutesWithHours(row.holidayMinutes);
                const highlighted = highlightEngineerId && String(row.engineerId) === highlightEngineerId;
                return `<tr data-engineer-id="${esc(row.engineerId)}"${highlighted ? ' class="table-warning"' : ''}><td class="text-nowrap">${esc(row.engineerName || row.engineerId)}</td><td class="text-nowrap">${statusBadge(row.status)}${row.proxySubmittedBy && ['提出済', '承認済', '締め済'].includes(row.status) ? ' <span class="status-badge status-warning text-nowrap">' + esc(SES.i18n.t('attendance.proxy.submittedBadge', '代行提出')) + '</span>' : ''}</td><td class="text-end text-nowrap">${hoursDisplay}</td><td class="text-end text-nowrap">${overtimeDisplay}</td><td class="text-end text-nowrap">${lateNightDisplay}</td><td class="text-end text-nowrap">${holidayDisplay}</td><td class="text-end text-nowrap"><div class="d-inline-flex flex-nowrap justify-content-end gap-1">${actions || '<span class="text-muted">—</span>'}</div></td></tr>`;
            }).join('');
            const highlightedRow = document.querySelector('#attendanceManagementBody tr.table-warning');
            // 対象の要員が後ろのページにいる時は、見つかるまで順に送る（最初の1回だけ。#991）。
            if (highlightEngineerId && !focusDone) {
                if (!highlightedRow && current < pages) {
                    managementCurrent = current + 1;
                    load();
                    return;
                }
                focusDone = true;
                if (!highlightedRow) SES.focusTarget.notice('notFound');
            }
            if (highlightedRow) highlightedRow.scrollIntoView({ behavior: 'smooth', block: 'center' });
            document.querySelectorAll('[data-attendance-action]').forEach(button => button.addEventListener('click', () => run(button)));
            document.querySelectorAll('[data-attendance-detail]').forEach(button => button.addEventListener('click', () => openDailyDetail(button)));
            const start = total === 0 ? 0 : (current - 1) * size + 1;
            const end = Math.min(current * size, total);
            const info = document.getElementById('attendanceManagementPageInfo');
            if (info) {
                info.textContent = SES.pagination.infoText(total, start, end);
            }
            if (prevBtn) prevBtn.disabled = current <= 1;
            if (nextBtn) nextBtn.disabled = current >= pages || total === 0;
        }).catch(showError);
    }
    // 代行入力（#1757）: 対象要員の日次勤怠を管理者・HRが入力する。休憩は区間なしの分数だけ送る。
    function initProxyCard() {
        const saveBtn = document.getElementById('attendanceProxySave');
        if (!saveBtn) return;
        const select = document.getElementById('attendanceProxyEngineer');
        // 中2: 休職中の要員も代行対象に選べるよう含める。
        fetch('/api/engineers/options?includeOnLeave=true').then(r => r.json()).then(data => {
            if (data.code !== 200) return;
            (data.data || []).forEach(e => {
                const opt = document.createElement('option');
                opt.value = e.id;
                opt.textContent = e.name || '';
                select.appendChild(opt);
            });
        }).catch(() => {});
        saveBtn.addEventListener('click', async () => {
            const engineerId = select.value;
            const workDate = document.getElementById('attendanceProxyDate').value;
            // 低1: 足りない項目ごとに文言を分ける。
            if (!engineerId) {
                SES.toast.error(SES.i18n.t('error.proxy.engineerRequired', '代行申請の対象要員を指定してください'));
                return;
            }
            if (!workDate) {
                SES.toast.error(SES.i18n.t('error.attendance.dateRequired', '日付を入力してください'));
                return;
            }
            const breakStart = document.getElementById('attendanceProxyBreakStart').value;
            const breakEnd = document.getElementById('attendanceProxyBreakEnd').value;
            saveBtn.disabled = true;
            // 中4: 既存の入力がある日は、既存値を示して上書き確認を取ってから保存する。
            // 既存値を確認できないときは上書きせず止める（fail-closed）。
            try {
                const monthKey = workDate.slice(0, 7);
                const res = await fetch(`/api/work-records/attendance/${encodeURIComponent(engineerId)}/days?month=${encodeURIComponent(monthKey)}`);
                const data = await res.json();
                if (data.code !== 200) throw new Error(data.message || '');
                const existing = (data.data || []).find(day => day.workDate === workDate);
                if (existing) {
                    const breaks = existing.breaks || [];
                    const result = await Swal.fire({
                        title: SES.i18n.t('attendance.proxy.saveDay', '代行入力を保存'),
                        text: SES.i18n.t('attendance.proxy.existingConfirm',
                            [existing.clockIn || '-', existing.clockOut || '-',
                                existing.breakMinutes ?? 0, breaks.length],
                            '対象日には既存の勤怠があります。代行入力の内容で上書きしますか？'),
                        icon: 'warning',
                        showCancelButton: true,
                        confirmButtonText: SES.i18n.t('attendance.proxy.saveDay', '代行入力を保存'),
                        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
                        ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
                    });
                    if (!result.isConfirmed) { saveBtn.disabled = false; return; }
                }
            } catch (error) {
                showError(error);
                saveBtn.disabled = false;
                return;
            }
            fetch(`/api/work-records/attendance/${encodeURIComponent(engineerId)}/proxy-day`, {
                method: 'POST',
                headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
                body: JSON.stringify({
                    workDate: workDate,
                    clockIn: document.getElementById('attendanceProxyClockIn').value || null,
                    clockOut: document.getElementById('attendanceProxyClockOut').value || null,
                    breaks: (breakStart && breakEnd) ? [{ startTime: breakStart, endTime: breakEnd }] : []
                })
            }).then(r => r.json()).then(data => {
                if (data.code !== 200) return showError(data.message);
                clearError();
                SES.toast.success(SES.i18n.t('attendance.proxy.saved', '代行入力を保存しました'));
                load();
            }).catch(showError).finally(() => { saveBtn.disabled = false; });
        });
    }
    function openDailyDetail(button) {
        const engineerId = button.dataset.attendanceDetail;
        // 明細も、欄の月ではなく一覧に出ている月で開く（#1722 と同じ理由）
        const rowMonth = button.dataset.month || month.value;
        const title = document.getElementById('attendanceDailyTitle');
        if (title) title.textContent = `${SES.i18n.t('workRecord.daily.title', '日次明細')} - ${button.dataset.engineerName || ''} (${rowMonth})`;
        const body = document.getElementById('attendanceDailyBody');
        const errorEl = document.getElementById('attendanceDailyError');
        if (errorEl) errorEl.classList.add('d-none');
        if (body) body.innerHTML = '';
        const modalEl = document.getElementById('attendanceDailyModal');
        if (modalEl && window.bootstrap) bootstrap.Modal.getOrCreateInstance(modalEl).show();
        fetch(`/api/work-records/attendance/${engineerId}/days?month=${encodeURIComponent(rowMonth)}`)
            .then(r => r.json()).then(data => {
                if (data.code !== 200) throw new Error(data.message || '');
                const days = data.data || [];
                if (!body) return;
                body.innerHTML = days.length === 0
                    ? `<tr><td colspan="10" class="text-muted">${esc(SES.i18n.t('attendance.noRecord', 'まだ入力がありません'))}</td></tr>`
                    : days.map(day => `<tr><td class="text-nowrap">${esc(day.workDate || '-')}${day.proxyInputBy ? ' <span class="status-badge status-warning text-nowrap">' + esc(SES.i18n.t('attendance.proxy.inputBadge', '代行入力')) + '</span>' + (day.proxyInputByName ? ' <span class="text-muted small">' + esc(day.proxyInputByName) + '</span>' : '') : ''}</td>`
                        + `<td class="text-nowrap">${esc(day.clockIn || '-')}</td>`
                        + `<td class="text-nowrap">${esc(SES.util.clockOutLabel(day.clockIn, day.clockOut) || '-')}</td>`
                        + `<td class="text-end">${esc(day.breakMinutes ?? 0)}</td>`
                        + `<td class="text-end">${esc(day.workedMinutes ?? 0)}</td>`
                        + `<td class="text-end">${esc(day.overtimeMinutes ?? 0)}</td>`
                        + `<td class="text-end">${esc(day.lateNightMinutes ?? 0)}</td>`
                        + `<td class="text-end">${esc(day.holidayMinutes ?? 0)}</td>`
                        + `<td class="text-nowrap">${esc(workTypeLabel(day.workType))}</td>`
                        + `<td>${esc(day.remarks || '')}</td></tr>`).join('');
            }).catch(error => {
                if (errorEl) {
                    errorEl.textContent = SES.errorText(error, SES.i18n.t('attendance.error', '勤怠の処理に失敗しました'));
                    errorEl.classList.remove('d-none');
                }
            });
    }
    function minutesWithHours(value) {
        const mins = Number(value || 0);
        return `${mins.toLocaleString()}${esc(SES.i18n.t('attendance.minutesUnit', '分'))} <span class="text-muted small">(${(mins / 60).toFixed(1)}h)</span>`;
    }
    function statusBadge(status) {
        const map = {
            '入力中': ['status-primary', 'attendance.status.input'],
            '提出済': ['status-info', 'attendance.status.submitted'],
            '承認済': ['status-success', 'attendance.status.approved'],
            '差戻し': ['status-warning', 'attendance.status.returned'],
            '締め済': ['status-secondary', 'attendance.status.closed']
        };
        const entry = map[status];
        const cls = entry ? entry[0] : 'status-secondary';
        // 状態の内部値（日本語）を表示言語へ変換する。未知の値はそのまま表示する（#608）。
        const label = entry ? SES.i18n.t(entry[1], status) : (status || '-');
        return `<span class="status-badge ${cls} text-nowrap">${esc(label)}</span>`;
    }
    function workTypeLabel(workType) {
        const keys = {
            '通常': 'attendance.workType.normal',
            '所定休日': 'attendance.workType.scheduledHoliday',
            '法定休日': 'attendance.workType.legalHoliday'
        };
        return workType && keys[workType] ? SES.i18n.t(keys[workType], workType) : (workType || '-');
    }
    function action(url, key, fallback, btnClass, reopen) {
        const marker = reopen ? ' data-attendance-reopen="true"' : '';
        const name = key.split('.').pop();
        return `<button type="button" class="btn btn-sm ${btnClass || 'btn-outline-primary'} text-nowrap" data-attendance-action="${esc(url)}" data-attendance-action-name="${esc(name)}"${marker}>${esc(SES.i18n.t(key, fallback))}</button>`;
    }
    // 理由入力はブラウザ標準の prompt ではなく他画面と統一した SweetAlert2 を使う（#609）。
    // サーバー側の上限（必須・500文字）に合わせて入力時点で検証する。
    function promptReason(titleKey, titleFallback, confirmKey, confirmFallback, errorKey, errorFallback) {
        return Swal.fire({
            title: SES.i18n.t(titleKey, titleFallback),
            input: 'textarea',
            inputAttributes: { maxlength: 500 },
            showCancelButton: true,
            confirmButtonText: SES.i18n.t(confirmKey, confirmFallback),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
            inputValidator: (value) => {
                if (!value || !value.trim() || value.trim().length > 500) {
                    return SES.i18n.t(errorKey, errorFallback);
                }
                return undefined;
            },
            ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
        });
    }
    async function run(button) {
        const url = button.dataset.attendanceAction;
        const name = button.dataset.attendanceActionName || '';
        const headers = Object.assign({'Content-Type': 'application/json'}, SES.csrf.header());
        const options = { method: 'POST', headers };
        if (button.dataset.attendanceReopen === 'true') {
            const result = await promptReason('attendance.reopenReasonPrompt', '再オープン理由を入力してください',
                'attendance.reopen', '再オープン', 'error.attendance.reopenReasonRequired', '再オープン理由は必須です（500文字以内）');
            if (!result.isConfirmed || !result.value || !result.value.trim()) return;
            options.body = JSON.stringify({ month: new URL(url, window.location.origin).searchParams.get('month'), reason: result.value.trim() });
        } else {
            // 承認・差戻し・締めは確認ダイアログを挟んでから実行する（#609）
            const confirmTexts = {
                approve: ['attendance.confirm.approve', 'この勤怠を承認しますか？', 'attendance.approve', '承認'],
                reject: ['attendance.confirm.reject', 'この勤怠を差戻ししますか？', 'attendance.reject', '差戻し'],
                close: ['attendance.confirm.close', 'この勤怠を締めますか？締め後は再オープン申請が必要です。', 'attendance.close', '締め'],
                submit: ['attendance.proxy.submitConfirm', 'この要員の勤怠を代行提出します。提出後は編集できず、代行者自身は取り下げられません。よろしいですか？', 'attendance.proxy.submit', '代行提出']
            };
            const entry = confirmTexts[name];
            if (entry) {
                const result = await Swal.fire({
                    title: SES.i18n.t(entry[2], entry[3]),
                    text: SES.i18n.t(entry[0], entry[1]),
                    icon: 'question',
                    showCancelButton: true,
                    confirmButtonText: SES.i18n.t(entry[2], entry[3]),
                    cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
                    ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
                });
                if (!result.isConfirmed) return;
            }
        }
        fetch(url, options).then(r => r.json()).then(data => {
            if (data.code !== 200) return showError(data.message);
            const doneTexts = {
                approve: ['attendance.done.approve', '勤怠を承認しました'],
                reject: ['attendance.done.reject', '勤怠を差戻ししました'],
                close: ['attendance.done.close', '勤怠を締めました'],
                reopen: ['attendance.done.reopen', '再オープン申請を受け付けました'],
                submit: ['proxy.success', '代行申請を受け付けました']
            };
            const done = doneTexts[name];
            if (done) SES.toast.success(SES.i18n.t(done[0], done[1]));
            load();
        }).catch(showError);
    }
    function esc(value) { return SES.escapeHtml(String(value ?? '')); }
    function showError(error) {
        const el = document.getElementById('managementError');
        const text = typeof error === 'string' && error.trim()
            ? error
            : SES.i18n.t('attendance.error', '勤怠の処理に失敗しました');
        el.textContent = text;
        el.classList.remove('d-none');
    }
    function clearError() { document.getElementById('managementError').classList.add('d-none'); }

    // ===== T072: 外部勤怠同期カード =====
    function initSyncCard() {
        const syncMonth = document.getElementById('syncMonth');
        const syncRunPush = document.getElementById('syncRunPush');
        const syncRunPull = document.getElementById('syncRunPull');
        const syncExportCsv = document.getElementById('syncExportCsv');
        const syncRetryFailed = document.getElementById('syncRetryFailed');
        if (!syncMonth) return;
        syncMonth.value = month.value;
        month.addEventListener('change', () => { syncMonth.value = month.value; loadSyncPersons(); loadSyncProgress(); });
        syncMonth.addEventListener('change', () => { loadSyncPersons(); loadSyncProgress(); });
        loadSyncStatus();
        loadSyncPersons();
        loadSyncProgress();

        if (syncRunPush) syncRunPush.addEventListener('click', () => runSync('push'));
        if (syncRunPull) syncRunPull.addEventListener('click', () => runSync('pull'));
        if (syncRetryFailed) syncRetryFailed.addEventListener('click', retryFailed);
        syncExportCsv.addEventListener('click', (e) => {
            e.preventDefault();
            const target = document.getElementById('attendanceSyncError');
            const monthValue = encodeURIComponent(syncMonth.value);
            if (!monthValue) { target.textContent = SES.i18n.t('attendance.sync.monthRequired', '対象月を指定してください'); target.classList.remove('d-none'); return; }
            window.location.href = `/api/work-records/attendance/sync/export-csv?month=${monthValue}`;
        });

        function runSync(direction) {
            const target = document.getElementById('attendanceSyncError');
            target.classList.add('d-none');
            const monthValue = encodeURIComponent(syncMonth.value);
            if (!monthValue) { target.textContent = SES.i18n.t('attendance.sync.monthRequired', '対象月を指定してください'); target.classList.remove('d-none'); return; }
            const headers = Object.assign({'Content-Type': 'application/json'}, SES.csrf.header());
            fetch(`/api/work-records/attendance/sync/run?month=${monthValue}&direction=${direction}`, { method: 'POST', headers })
                .then(r => r.json())
                .then(data => {
                    if (data.code !== 200) { target.textContent = data.message || SES.i18n.t('attendance.sync.failed', '同期に失敗しました'); target.classList.remove('d-none'); return; }
                    // 受付だけをしてすぐ返る（#1715）。進み具合をポーリングで表示する
                    renderProgress(data.data);
                    if (!data.data || !data.data.length) {
                        target.textContent = SES.i18n.t('attendance.sync.noTargets', '対象者がいません');
                        target.classList.remove('d-none');
                    }
                    pollSyncProgress();
                })
                .catch(() => { target.textContent = SES.i18n.t('attendance.sync.failed', '同期に失敗しました'); target.classList.remove('d-none'); });
        }

        function retryFailed() {
            const target = document.getElementById('attendanceSyncError');
            target.classList.add('d-none');
            const monthValue = encodeURIComponent(syncMonth.value);
            if (!monthValue) { target.textContent = SES.i18n.t('attendance.sync.monthRequired', '対象月を指定してください'); target.classList.remove('d-none'); return; }
            const headers = Object.assign({'Content-Type': 'application/json'}, SES.csrf.header());
            fetch(`/api/work-records/attendance/sync/retry-failed?month=${monthValue}&direction=push`, { method: 'POST', headers })
                .then(r => r.json())
                .then(data => {
                    if (data.code !== 200) { target.textContent = data.message || SES.i18n.t('attendance.sync.failed', '同期に失敗しました'); target.classList.remove('d-none'); return; }
                    renderProgress(data.data);
                    if (!data.data || !data.data.length) {
                        target.textContent = SES.i18n.t('attendance.sync.noTargets', '対象者がいません');
                        target.classList.remove('d-none');
                    }
                    pollSyncProgress();
                })
                .catch(() => { target.textContent = SES.i18n.t('attendance.sync.failed', '同期に失敗しました'); target.classList.remove('d-none'); });
        }

        let syncPollTimer = null;
        // 進み具合の取得失敗で出したエラーだけを、次に取れた時に消すための印
        let syncProgressErrorShown = null;
        // 取得失敗は null、実行が0件は [] を返す。失敗を0件と混同すると、
        // ポーリングが「終わった」と誤判定して止まり、表示も消えてしまう。
        function loadSyncProgress() {
            if (!syncMonth.value) return Promise.resolve([]);
            const monthValue = encodeURIComponent(syncMonth.value);
            return fetch(`/api/work-records/attendance/sync/runs?month=${monthValue}`)
                .then(r => r.json())
                .then(data => {
                    if (!data || data.code !== 200 || !Array.isArray(data.data)) {
                        showSyncProgressError(data && data.message);
                        return null;
                    }
                    const runs = data.data;
                    clearSyncProgressError();
                    renderProgress(runs);
                    if (runs.some(run => ['PENDING', 'RUNNING', 'WAITING'].includes(run.status))) {
                        pollSyncProgress();
                    }
                    return runs;
                }).catch(() => {
                    showSyncProgressError(SES.i18n.t('error.networkCheck', '通信エラーが発生しました。ネットワーク接続を確認してください。'));
                    return null;
                });
        }

        function showSyncProgressError(message) {
            const target = document.getElementById('attendanceSyncError');
            if (!target) return;
            target.textContent = message || SES.i18n.t('error.networkCheck', '通信エラーが発生しました。ネットワーク接続を確認してください。');
            target.classList.remove('d-none');
            syncProgressErrorShown = target.textContent;
        }

        function clearSyncProgressError() {
            if (!syncProgressErrorShown) return;
            const shown = syncProgressErrorShown;
            syncProgressErrorShown = null;
            const target = document.getElementById('attendanceSyncError');
            // 別の処理（送信など）が出したエラーは消さない
            if (target && target.textContent === shown) target.classList.add('d-none');
        }

        // 進み具合（何人中何人、失敗が何人）を表示し、終わるまでポーリングする（#1715）。
        // 途中で画面を閉じても裏で進み、開き直すと loadSyncProgress が続きを表示する。
        function pollSyncProgress() {
            if (syncPollTimer) return;
            syncPollTimer = setInterval(() => {
                loadSyncPersons();
                loadSyncProgress().then(runs => {
                    // 取得失敗（null）は「終わった」ではない。タイマーを残して次の周期に取り直す
                    if (runs === null) return;
                    if (!runs.some(run => ['PENDING', 'RUNNING', 'WAITING'].includes(run.status))) {
                        clearInterval(syncPollTimer);
                        syncPollTimer = null;
                        loadSyncStatus();
                        loadSyncPersons();
                    }
                });
            }, 2000);
        }

        function renderProgress(runs) {
            const el = document.getElementById('attendanceSyncProgress');
            if (!el) return;
            const t = SES.i18n.t;
            if (!runs || !runs.length) { el.innerHTML = ''; return; }
            el.innerHTML = runs.map(run => {
                const directionLabel = run.direction === 'pull'
                    ? t('attendance.sync.pull', '照合取得') : t('attendance.sync.push', '送信');
                const statusLabel = t('attendance.sync.runStatus.' + run.status, run.status || '-');
                const badge = run.status === 'SUCCEEDED' ? 'text-bg-success'
                    : (run.status === 'FAILED' ? 'text-bg-danger'
                    : (run.status === 'PARTIAL' || run.status === 'WAITING' ? 'text-bg-warning' : 'text-bg-secondary'));
                let html = `<div><span class="badge ${badge}">${esc(statusLabel)}</span> ${esc(directionLabel)}: `
                    + esc(t('attendance.sync.progress', [run.totalCount || 0, run.doneCount || 0, run.failedCount || 0]));
                if (run.status === 'WAITING' && run.nextAttemptAt) {
                    html += ` <span class="text-muted">${esc(t('attendance.sync.waiting',
                        [String(run.nextAttemptAt).replace('T', ' ').slice(0, 16)]))}</span>`;
                }
                return html + '</div>';
            }).join('');
        }

        // 人ごとの結果（#1714）。画面を開き直しても残り、送り直しが必要な人が分かる。
        function loadSyncPersons() {
            const body = document.getElementById('attendanceSyncPersonsBody');
            if (!body || !syncMonth.value) return;
            const monthValue = encodeURIComponent(syncMonth.value);
            Promise.all(['push', 'pull'].map(direction =>
                fetch(`/api/work-records/attendance/sync/persons?month=${monthValue}&direction=${direction}`)
                    .then(r => r.json()).then(data => (data.code === 200 && data.data) || []).catch(() => [])))
                .then(([pushPeople, pullPeople]) => {
                    const t = SES.i18n.t;
                    const rows = []
                        .concat(pushPeople.map(person => ({...person, directionLabel: t('attendance.sync.push', '送信')})))
                        .concat(pullPeople.map(person => ({...person, directionLabel: t('attendance.sync.pull', '照合取得')})));
                    if (!rows.length) {
                        body.innerHTML = `<tr><td colspan="4" class="text-muted">${esc(t('attendance.sync.persons.empty', '人ごとの結果はまだありません'))}</td></tr>`;
                        return;
                    }
                    body.innerHTML = rows.map(person => {
                        const statusLabel = t('attendance.sync.status.' + person.status, person.status || '-');
                        const badge = person.status === 'SUCCEEDED' ? 'text-bg-success'
                            : (person.status === 'FAILED' ? 'text-bg-danger'
                            : (person.status === 'UNKNOWN' || person.resendRequired ? 'text-bg-warning' : 'text-bg-secondary'));
                        const resend = person.resendRequired
                            ? ` <span class="badge text-bg-warning">${esc(t('attendance.sync.resendRequired', '送り直しが必要'))}</span>` : '';
                        const sentAt = String(person.sentAt || person.finishedAt || '').replace('T', ' ').slice(0, 16);
                        const reason = person.errorMessage
                            ? esc(String(person.errorMessage).replace(/(error\.[A-Za-z0-9_.]+)/g, k => t(k, k))) : '';
                        return `<tr><td class="text-nowrap">${esc(person.engineerName || person.engineerId)} <span class="text-muted small">${esc(person.directionLabel)}</span></td>`
                            + `<td class="text-nowrap"><span class="badge ${badge}">${esc(statusLabel)}</span>${resend}</td>`
                            + `<td class="text-nowrap">${esc(sentAt || '-')}</td><td>${reason}</td></tr>`;
                    }).join('');
                }).catch(() => {});
        }

        function loadSyncStatus() {
            const provider = document.getElementById('attendanceSyncProvider');
            fetch('/api/work-records/attendance/sync/status').then(r => r.json()).then(data => {
                if (data.code !== 200 || !data.data) return;
                const status = data.data;
                const providerLabel = SES.i18n.t('attendance.sync.provider.' + status.provider, status.provider || '');
                provider.textContent = SES.i18n.t('attendance.sync.provider', '連携先') + ': ' + providerLabel
                    + (status.providerAvailable ? '' : ' (' + SES.i18n.t('attendance.sync.unavailable', '未接続・CSV出力をご利用ください') + ')');
                // #1180: 本番で模擬連携のままでは送信・照合取得できないことを明示し、ボタンも止める
                const mockBlocked = status.mockBlockedInProduction === true;
                const warning = document.getElementById('attendanceSyncMockWarning');
                if (warning) warning.classList.toggle('d-none', !mockBlocked);
                if (syncRunPush) syncRunPush.disabled = mockBlocked;
                if (syncRunPull) syncRunPull.disabled = mockBlocked;
                renderResult(status.lastResult);
            }).catch(() => {});
        }

        function renderResult(result) {
            const el = document.getElementById('attendanceSyncResult');
            const t = SES.i18n.t;
            // 未実行（実行日時が無い）の空結果を「成功」と表示しない（#207）
            if (!result || (!result.startedAt && !result.finishedAt)) {
                el.innerHTML = `<span class="badge text-bg-secondary">${esc(t('attendance.sync.notRun', '未実行'))}</span>`;
                return;
            }
            let html = `<span class="badge ${result.success ? 'text-bg-success' : 'text-bg-danger'}">${result.success ? t('attendance.sync.success', '成功') : t('attendance.sync.partial', '部分失敗')}</span> `
                + `${t('attendance.sync.pushed', '送信')}: ${esc(result.pushedCount || 0)} / ${t('attendance.sync.duplicate', '重複のため送信せず')}: ${esc(result.duplicateSkippedCount || 0)}`
                + ` / ${t('attendance.sync.pulled', '取得')}: ${esc(result.pulledCount || 0)} / ${t('attendance.sync.rejected', '拒否')}: ${esc(result.rejectedCount || 0)}`;
            const executedAt = String(result.finishedAt || result.startedAt || '').replace('T', ' ').slice(0, 16);
            if (executedAt) {
                html += `<div class="mt-1 text-muted">${esc(t('attendance.sync.lastRun', [executedAt, result.workMonth || '-']))}</div>`;
            }
            if (result.notLinkedSkippedCount) {
                html += ` / ${t('attendance.sync.notLinked', '未対応付けの要員（対象外）')}: ${esc(result.notLinkedSkippedCount)}`;
            }
            if (result.direction !== 'push') {
                html += `<div class="mt-1">${t('attendance.sync.matched', '一致')}: ${esc(result.matchedCount || 0)}`
                    + ` / ${t('attendance.sync.diff', '差異')}: ${esc(result.diffCount || 0)}`
                    + ` / ${t('attendance.sync.unmatched', '該当なし')}: ${esc(result.unmatchedCount || 0)}</div>`;
                if (result.differences && result.differences.length) {
                    html += `<ul class="mt-1 mb-0 ps-3 text-danger">${result.differences.map(d =>
                        `<li>${esc(d.workDate || '')} ${esc(d.externalValue || '')} ≠ ${esc(d.internalValue || t('attendance.sync.noInternalDay', '（該当日次なし）'))}</li>`).join('')}</ul>`;
                }
            }
            if (result.errors && result.errors.length) {
                // エラーは「engineer=ID: message key」の形。keyだけを表示言語へ置き換える
                html += `<div class="mt-1 text-danger">${result.errors.map(e => esc(String(e).replace(/(error\.[A-Za-z0-9_.]+)/g, k => t(k, k)))).join('<br>')}</div>`;
            }
            el.innerHTML = html;
        }
    }

    // ===== T073: 客先工数差異（read-only比較・理由確認） =====
    function initDiscrepancyCard() {
        const body = document.getElementById('attendanceDiscrepancyBody');
        if (!body) return;
        let discrepancyRequestSeq = 0;
        loadDiscrepancy();
        document.getElementById('managementReload').addEventListener('click', loadDiscrepancy);

        function loadDiscrepancy() {
            // 確認は、欄の月ではなく表に出ている月で保存する（#1722）。応答が前後しても、最後に頼んだ月だけを出す。
            const tableMonth = month.value;
            const seq = ++discrepancyRequestSeq;
            fetch(`/api/work-records/attendance/discrepancy?month=${encodeURIComponent(tableMonth)}`).then(r => r.json()).then(data => {
                if (seq !== discrepancyRequestSeq) return;
                if (data.code !== 200) return showDiscrepancyError(data.message);
                const target = document.getElementById('attendanceDiscrepancyError');
                target.classList.add('d-none');
                const items = (data.data && data.data.items) || [];
                body.innerHTML = items.length === 0
                    ? `<tr><td colspan="7" class="text-muted">${esc(SES.i18n.t('attendance.discrepancy.empty', '差異データがありません'))}</td></tr>`
                    : items.map(row => {
                        const confirmed = row.confirmed;
                        const over = row.overThreshold;
                        const statusBadge = confirmed
                            ? `<span class="badge text-bg-success">${esc(SES.i18n.t('attendance.discrepancy.confirmed', '確認済み'))}</span>`
                            : (over
                                ? `<span class="badge text-bg-danger">${esc(SES.i18n.t('attendance.discrepancy.overThreshold', '要確認'))}</span>`
                                : `<span class="badge text-bg-secondary">${esc(SES.i18n.t('attendance.discrepancy.within', '範囲内'))}</span>`);
                        const confirmBtn = (!confirmed && over)
                            ? `<button type="button" class="btn btn-sm btn-outline-primary" data-discrepancy-confirm="${esc(row.engineerId)}">${esc(SES.i18n.t('attendance.discrepancy.confirm', '確認'))}</button>`
                            : '';
                        return `<tr>
                            <td>${esc(row.engineerName || row.engineerId)}</td>
                            <td class="text-end">${esc(row.attendanceMinutes || 0)}</td>
                            <td class="text-end">${esc(row.contractMinutes || 0)}</td>
                            <td class="text-end">${esc(row.diffMinutes || 0)}</td>
                            <td>${statusBadge}</td>
                            <td>${esc(row.reason || '')}${row.confirmedAt ? `<div class="small text-muted">${esc(row.confirmedBy || '')} ${esc(row.confirmedAt || '')}</div>` : ''}</td>
                            <td>${confirmBtn}</td>
                        </tr>`;
                    }).join('');
                document.querySelectorAll('[data-discrepancy-confirm]').forEach(button =>
                    button.addEventListener('click', () => confirmDiscrepancy(button.dataset.discrepancyConfirm, tableMonth)));
            }).catch(showDiscrepancyError);
        }

        async function confirmDiscrepancy(engineerId, tableMonth) {
            const result = await promptReason('attendance.discrepancy.reasonPrompt', '確認理由を入力してください',
                'attendance.discrepancy.confirm', '確認', 'error.attendance.discrepancy.reasonRequired', '確認理由は必須です（500文字以内）');
            if (!result.isConfirmed || !result.value || !result.value.trim()) return;
            const headers = Object.assign({'Content-Type': 'application/json'}, SES.csrf.header());
            fetch('/api/work-records/attendance/discrepancy/confirm', {
                method: 'POST',
                headers,
                body: JSON.stringify({ engineerId: String(engineerId), month: tableMonth, reason: result.value.trim() })
            }).then(r => r.json()).then(data => {
                if (data.code !== 200) return showDiscrepancyError(data.message);
                SES.toast.success(SES.i18n.t('attendance.discrepancy.done', '工数差異を確認済みにしました'));
                loadDiscrepancy();
            }).catch(showDiscrepancyError);
        }

        function showDiscrepancyError(error) {
            const el = document.getElementById('attendanceDiscrepancyError');
            el.textContent = error || SES.i18n.t('attendance.discrepancy.error', '差異の取得に失敗しました');
            el.classList.remove('d-none');
        }
    }
})();
