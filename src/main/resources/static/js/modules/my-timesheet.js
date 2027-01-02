// 要員ポータル（マイ勤怠 / engineer-self-service-timesheet P1）
// 「今日」はサーバーの業務日（Asia/Tokyo）に合わせる。端末ローカル日付だと、
// 海外TZではJST当日の入力が未来日扱いで止まったり、逆に明日が上限になったりする。
function myTodayJst() {
    const parts = new Intl.DateTimeFormat('en-CA', {
        timeZone: 'Asia/Tokyo', year: 'numeric', month: '2-digit', day: '2-digit'
    }).formatToParts(new Date());
    const value = type => parts.find(part => part.type === type).value;
    return `${value('year')}-${value('month')}-${value('day')}`;
}

document.addEventListener('DOMContentLoaded', () => {
    // 通知から開いた時（?month=）は対象の月を出す（#991）。
    const month = new URLSearchParams(window.location.search).get('month');
    document.getElementById('myMonth').value = /^\d{4}-(0[1-9]|1[0-2])$/.test(month || '')
        ? month : myTodayJst().slice(0, 7);
    document.getElementById('myMonth').addEventListener('change', loadMyTimesheet);
    // 圏外下書きが同期送信されたら表・合計を読み直す（#1241追加指摘）。
    // 読み直しで入力中の日次フォームを消さないよう、値を退避して描画後に戻す。
    window.addEventListener('ses:pwa-synced', event => {
        const screens = (event.detail && event.detail.screens) || [];
        if (!screens.includes('timesheet')) return;
        const saved = {};
        document.querySelectorAll('#myContracts input[id]').forEach(input => {
            saved[input.id] = input.value;
        });
        loadMyTimesheet(() => {
            Object.entries(saved).forEach(([id, value]) => {
                const input = document.getElementById(id);
                if (input) input.value = value;
            });
        });
    });
    loadMyTimesheet();
});

let myMonthValue = null;
// 行データはインラインhandlerへ埋め込まず、contractIdをキーにJS Mapで保持する（保存型XSS対策 / R3R-16）。
const myRowMap = new Map();

function loadMyTimesheet(afterRender) {
    myMonthValue = document.getElementById('myMonth').value;
    // 403はこの画面で表示するため共通トーストを抑止する（#770。説明とトーストの二重表示防止）。
    SES.api.get('/api/my/timesheet', { month: myMonthValue }, { suppressForbiddenToast: true })
        .then(data => {
            const rows = (data && data.rows) || [];
            renderMySummary(rows);
            renderMy(rows, data && data.engineerName);
            if (typeof afterRender === 'function') afterRender();
        })
        .catch(err => {
            if (err && err.status === 403) {
                // 未紐付けの403だけ案内付きの説明を出す。それ以外の403（本当の権限エラー）は
                // サーバーの文言をそのまま出し、未紐付けの説明で覆わない。
                if (err.notLinked || (err.serverMessage && SES.myNotLinked.isMessage(err.serverMessage))) {
                    // #1192: 案内は共通表示（SES.myNotLinked）に一本化し、ここでは二重に出さない。
                    document.getElementById('myTimesheetSummary').innerHTML = '';
                    document.getElementById('myContracts').innerHTML = '';
                    SES.myNotLinked.show();
                } else {
                    renderMyError({ code: 403, message: err.serverMessage
                        || SES.i18n.t('error.forbidden', 'アクセス権限がありません。') });
                }
            }
        });
}

// 対象月の最終日を求める（提出期限の目安。バックエンドに期限設定は無いため月末を採用）。
// isoは今日の日付文字列との比較用、displayは表示用（どちらもDateの往復無しで組み立てる。
// 日付専用文字列をnew Date()でUTCとして解釈しローカルgetterで読むと、UTCより遅いTZで1日ずれるため）。
function myMonthEnd(monthValue) {
    const [y, m] = monthValue.split('-').map(Number);
    const lastDay = new Date(y, m, 0).getDate();
    const mm = String(m).padStart(2, '0');
    const dd = String(lastDay).padStart(2, '0');
    return { iso: `${y}-${mm}-${dd}`, display: `${y}/${mm}/${dd}` };
}

// 提出期限・当月合計・承認状況の要約バー。状態集計は既存の workRecord.status.* をそのまま使う。
function renderMySummary(rows) {
    const el = document.getElementById('myTimesheetSummary');
    if (!el) return;
    if (!myMonthValue || rows.length === 0) { el.innerHTML = ''; return; }

    const deadline = myMonthEnd(myMonthValue);
    const today = myTodayJst();
    const hasUnfinished = rows.some(row => !['提出済', '確定'].includes(row.status));
    const overdue = hasUnfinished && today > deadline.iso;

    const monthTotal = rows.reduce((sum, row) => sum + (Number(row.actualHours) || 0), 0);

    const statusOrder = ['入力中', '差戻し', '提出済', '確定'];
    const statusBadgeClass = { '入力中': 'bg-secondary', '差戻し': 'bg-danger', '提出済': 'bg-info', '確定': 'bg-success' };
    const statusCounts = {};
    rows.forEach(row => {
        const status = row.status || '入力中';
        statusCounts[status] = (statusCounts[status] || 0) + 1;
    });
    const statusBadges = statusOrder
        .filter(status => statusCounts[status])
        .map(status => `<span class="badge ${statusBadgeClass[status]} me-1">${SES.escapeHtml(SES.i18n.t('workRecord.status.' + status, status))} (${statusCounts[status]})</span>`)
        .join('');

    el.innerHTML = `
        <div class="card">
            <div class="card-body d-flex flex-wrap gap-4">
                <div>
                    <div class="text-muted small">${SES.i18n.t('my.timesheet.summary.deadline', '提出期限')}</div>
                    <div class="fw-bold ${overdue ? 'text-danger' : ''}" data-field="deadline">
                        ${SES.escapeHtml(deadline.display)}
                        ${overdue ? `<span class="badge bg-danger ms-1">${SES.escapeHtml(SES.i18n.t('my.timesheet.summary.overdue', '期限超過'))}</span>` : ''}
                    </div>
                </div>
                <div>
                    <div class="text-muted small">${SES.i18n.t('my.timesheet.summary.monthTotal', '当月合計')}</div>
                    <div class="fw-bold" data-field="monthTotal">${SES.escapeHtml(monthTotal.toFixed(1))} h</div>
                </div>
                <div>
                    <div class="text-muted small">${SES.i18n.t('my.timesheet.summary.approvalStatus', '承認状況')}</div>
                    <div data-field="approvalStatus">${statusBadges}</div>
                </div>
            </div>
        </div>`;
}

/**
 * エラー時の表示。特に未紐付け(403)は新規要員が初日に必ず見る画面なので、
 * エラー文だけを置いて行き止まりにせず、次に何をすればよいかを示す。
 */
function renderMyError(data) {
    const summary = document.getElementById('myTimesheetSummary');
    if (summary) summary.innerHTML = '';
    const container = document.getElementById('myContracts');
    container.innerHTML = '';
    const box = document.createElement('div');
    if (data.code === 403 && data.notLinked) {
        box.className = 'alert alert-warning';
        const title = document.createElement('div');
        title.className = 'fw-bold mb-1';
        title.textContent = data.message || SES.i18n.t('error.my.notLinked');
        const guide = document.createElement('div');
        guide.className = 'small';
        guide.textContent = SES.i18n.t('my.notLinked.guide');
        box.appendChild(title);
        box.appendChild(guide);
    } else {
        box.className = 'alert alert-danger';
        box.textContent = data.message || SES.i18n.t('error.general', 'エラーが発生しました。しばらくしてから再度お試しください');
    }
    container.appendChild(box);
}

function renderMy(rows, engineerName) {
    const container = document.getElementById('myContracts');
    container.innerHTML = '';
    myRowMap.clear();
    if (engineerName) {
        container.innerHTML += `<h5 class="mb-3 text-light"><i class="bi bi-person me-2"></i>${SES.escapeHtml(engineerName)}</h5>`;
    }
    if (rows.length === 0) {
        container.innerHTML += '<div class="alert alert-secondary">'
            + SES.escapeHtml(SES.i18n.t('my.timesheet.noContracts', '対象の契約がありません'))
            + '</div>';
        return;
    }
    rows.forEach(row => {
        myRowMap.set(String(row.contractId), row);
        const editable = !row.status || ['入力中', '差戻し', '未入力'].includes(row.status);
        const card = document.createElement('div');
        card.className = 'card mb-3';
        let dailyRows = (row.dailies || []).map(d => `
            <tr>
                <td>${SES.escapeHtml(d.workDate)}</td>
                <td>${SES.escapeHtml(d.startTime || '')}</td>
                <td class="text-nowrap">${SES.escapeHtml(SES.util.clockOutLabel(d.startTime, d.endTime))}</td>
                <td>${SES.escapeHtml(String(d.breakMinutes || 0))}</td>
                <td>${SES.escapeHtml(String(d.workedHours || ''))}</td>
                <td>${d.remarks ? SES.escapeHtml(d.remarks) : ''}</td>
                <td>${editable ? `<button class="btn btn-sm btn-outline-danger" data-action="delete-daily" data-contract-id="${SES.escapeHtml(String(row.contractId))}" data-work-date="${SES.escapeHtml(String(d.workDate))}">×</button>` : ''}</td>
            </tr>`).join('');
        // 差戻し理由は専用フィールド(rejectComment)を表示する。業務備考(remarks)は表示しない（R3R-12）。
        const rejectBanner = (row.status === '差戻し' && row.rejectComment)
            ? `<div class="alert alert-warning py-1">${SES.escapeHtml(SES.i18n.t('my.timesheet.rejectComment', '差戻しコメント'))}: ${SES.escapeHtml(row.rejectComment)}</div>` : '';
        card.innerHTML = `
            <div class="card-header d-flex justify-content-between align-items-center gap-2">
                <span>${SES.escapeHtml(row.projectName || '')} <small class="text-muted">${SES.escapeHtml(row.contractNo || '')}</small></span>
                <span class="badge bg-info align-self-center flex-shrink-0">${SES.escapeHtml(SES.i18n.t('workRecord.status.' + (row.status || '入力中'), row.status || '入力中'))}</span>
            </div>
            <div class="card-body">
                ${rejectBanner}
                <div class="table-responsive">
                <table class="table table-sm table-bordered">
                    <thead><tr>
                        <th>${SES.i18n.t('my.timesheet.date','日付')}</th>
                        <th>${SES.i18n.t('my.timesheet.start','開始')}</th>
                        <th>${SES.i18n.t('my.timesheet.end','終了')}</th>
                        <th>${SES.i18n.t('my.timesheet.break','休憩(分)')}</th>
                        <th>${SES.i18n.t('my.timesheet.hours','稼働(h)')}</th>
                        <th>${SES.i18n.t('my.timesheet.remarks','備考')}</th>
                        <th></th>
                    </tr></thead>
                    <tbody>${dailyRows}</tbody>
                </table>
                </div>
                ${editable ? dailyForm(row.contractId) : ''}
                <div class="mt-2">${SES.i18n.t('my.timesheet.total','合計')}: <strong>${SES.escapeHtml(String(row.actualHours || 0))} h</strong></div>
                ${editable ? `<button class="btn btn-primary mt-2" data-action="submit-month" data-contract-id="${SES.escapeHtml(String(row.contractId))}">${SES.i18n.t('my.timesheet.submit','提出')}</button>` : ''}
                ${(row.workRecordId && ['提出済', '確定'].includes(row.status)) ? `<a class="btn btn-outline-info mt-2" href="/api/my/timesheet/${encodeURIComponent(row.workRecordId)}/report.pdf" target="_blank">PDF</a>` : ''}
            </div>`;
        container.appendChild(card);
    });
    wireMyHandlers(container);
}

// data-action属性を持つ要素へイベントリスナーを紐付ける（インラインhandler廃止）。
function wireMyHandlers(container) {
    container.querySelectorAll('[data-action="delete-daily"]').forEach(btn => {
        btn.addEventListener('click', () => deleteMyDaily(btn.dataset.contractId, btn.dataset.workDate));
    });
    container.querySelectorAll('[data-action="submit-month"]').forEach(btn => {
        btn.addEventListener('click', () => submitMyByMonth(btn.dataset.contractId));
    });
    container.querySelectorAll('[data-action="save-daily"]').forEach(btn => {
        btn.addEventListener('click', () => saveMyDaily(btn.dataset.contractId));
    });
}

function dailyForm(contractId) {
    // 日次入力は6列圧縮レイアウトを維持（col-12/col-6 + col-md）。ロールバックしない。
    // 日付は対象月内に制限し（#468）、スマホ幅の折り返しでも何の欄か分かるよう
    // 各入力にラベルを付ける（#469）。
    const monthEnd = myMonthValue ? myMonthEnd(myMonthValue).iso : '';
    // 今日より後の日は実績として入力できない（#887）。日付欄の上限を月末と今日の早い方にする。
    // 最終判定はサーバー（Asia/Tokyoの今日）で、ここは入力時の案内。
    const today = myTodayJst();
    const maxDate = monthEnd && monthEnd < today ? monthEnd : today;
    const id = name => `daily-${name}-${contractId}`;
    const field = (colClass, name, labelKey, fallback, input) => `
            <div class="${colClass}">
                <label class="form-label small mb-1" for="${id(name)}">${SES.escapeHtml(SES.i18n.t(labelKey, fallback))}</label>
                ${input}
            </div>`;
    return `
        <div class="row g-2 align-items-end" id="dailyForm-${contractId}">
            ${field('col-12 col-md', 'workDate', 'my.timesheet.date', '日付',
                `<input type="date" class="form-control form-control-sm" id="${id('workDate')}" name="workDate" min="${myMonthValue ? myMonthValue + '-01' : ''}" max="${maxDate}">`)}
            ${field('col-6 col-md', 'startTime', 'my.timesheet.start', '開始',
                `<input type="time" class="form-control form-control-sm" id="${id('startTime')}" name="startTime">`)}
            ${field('col-6 col-md', 'endTime', 'my.timesheet.end', '終了',
                `<input type="time" class="form-control form-control-sm" id="${id('endTime')}" name="endTime"><div class="form-text text-warning d-none" data-next-day-hint role="status">${SES.escapeHtml(SES.i18n.t('attendance.nextDayHint', '翌日の退勤として計算します'))}</div>`)}
            ${field('col-6 col-md', 'breakMinutes', 'my.timesheet.break', '休憩(分)',
                `<input type="number" class="form-control form-control-sm" id="${id('breakMinutes')}" name="breakMinutes" value="60" min="0" max="1440">`)}
            ${field('col-6 col-md', 'remarks', 'my.timesheet.remarks', '備考',
                `<input type="text" class="form-control form-control-sm" id="${id('remarks')}" name="remarks" maxlength="200" placeholder="${SES.escapeHtml(SES.i18n.t('my.timesheet.remarks', '備考'))}">`)}
            <div class="col-12 col-md-auto"><button class="btn btn-sm btn-success w-100" data-action="save-daily" data-contract-id="${SES.escapeHtml(String(contractId))}">${SES.escapeHtml(SES.i18n.t('my.timesheet.add', '追加'))}</button></div>
        </div>`;
}

// 終了が開始より前の時刻なら翌日として計算されるため、入力中に示す（#1275）。
function updateMyNextDayHint(event) {
    const form = event.target.closest('[id^="dailyForm-"]');
    if (!form || !['startTime', 'endTime'].includes(event.target.name)) return;
    form.querySelector('[data-next-day-hint]').classList.toggle('d-none', !SES.util.isNextDayClockOut(
        form.querySelector('[name=startTime]').value, form.querySelector('[name=endTime]').value));
}
document.addEventListener('input', updateMyNextDayHint);
document.addEventListener('change', updateMyNextDayHint);

function saveMyDaily(contractId) {
    const form = document.getElementById('dailyForm-' + contractId);
    const body = {
        contractId: contractId,
        workMonth: myMonthValue,
        workDate: form.querySelector('[name=workDate]').value,
        startTime: form.querySelector('[name=startTime]').value || null,
        endTime: form.querySelector('[name=endTime]').value || null,
        breakMinutes: parseInt(form.querySelector('[name=breakMinutes]').value, 10) || 0,
        remarks: form.querySelector('[name=remarks]').value || null
    };
    if (!body.workDate) {
        SES.toast.error(SES.i18n.t('validation.required', SES.i18n.t('my.timesheet.date', '日付')));
        return;
    }
    if (myMonthValue && !body.workDate.startsWith(myMonthValue + '-')) {
        SES.toast.error(SES.i18n.t('error.pwa.dateOutsideTargetMonth', '対象月内の日付を指定してください'));
        return;
    }
    // 今日より後の日は送信前に止める（#887。サーバー側でも同じ判定で400になる）。
    if (body.workDate > myTodayJst()) {
        SES.toast.error(SES.i18n.t('error.workRecord.futureDate', '今日より後の日の実績は入力・提出・確定できません'));
        return;
    }
    // 開始・終了未入力や休憩の負値・超過は送信前に止め、入力を残したまま修正させる（#466）。
    if (!body.startTime || !body.endTime
            || !Number.isInteger(body.breakMinutes) || body.breakMinutes < 0 || body.breakMinutes > 1440) {
        SES.toast.error(SES.i18n.t('error.workRecord.dailyInvalidTime', '勤務時間が不正です（0〜24時間で入力してください）'));
        return;
    }
    const toMinutes = value => Number(value.slice(0, 2)) * 60 + Number(value.slice(3, 5));
    let workedMinutes = toMinutes(body.endTime) - toMinutes(body.startTime);
    if (workedMinutes < 0) workedMinutes += 24 * 60;
    if (body.breakMinutes > workedMinutes) {
        SES.toast.error(SES.i18n.t('error.workRecord.dailyInvalidTime', '勤務時間が不正です（0〜24時間で入力してください）'));
        return;
    }
    const row = myRowMap.get(String(contractId)) || {};
    SES.pwaQueue.request({
        screen: 'timesheet', method: 'POST', path: '/api/my/pwa/timesheet/daily',
        month: myMonthValue, baseVersion: Number(row.version || 0),
        resourceKey: `timesheet:${contractId}:${myMonthValue}`, payload: body
    }).then(handleMyMutation).catch(err => SES.toast.error(SES.errorText(err, SES.i18n.t('error.general', 'エラーが発生しました'))));
}

function deleteMyDaily(contractId, workDate) {
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle', '削除確認'),
        text: SES.i18n.t('confirm.delete', '削除してもよろしいですか？この操作は取り消せません'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#d33',
        confirmButtonText: SES.i18n.t('common.delete', '削除'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        const row = myRowMap.get(String(contractId)) || {};
        SES.pwaQueue.request({
            screen: 'timesheet', method: 'DELETE', path: '/api/my/pwa/timesheet/daily',
            month: myMonthValue, baseVersion: Number(row.version || 0),
            resourceKey: `timesheet:${contractId}:${myMonthValue}`,
            payload: { contractId, workMonth: myMonthValue, workDate }
         }).then(mutation => handleMyMutation(mutation, true)).catch(err => SES.toast.error(SES.errorText(err, SES.i18n.t('error.general', 'エラーが発生しました'))));
    });
}

function handleMyMutation(result, deleted) {
    if (result && result.conflict) {
        SES.toast.error(SES.i18n.t('error.pwa.conflict', 'サーバー側で変更がありました。下部の競合内容を確認してください'));
        return;
    }
    if (result && (result.skipped || result.paused || result.expired)) {
        // 送信を確かめられなかった時に「保存しました」と出さない（#1836）
        SES.toast.error(SES.i18n.t('pwa.notConfirmed', '保存できたか確認できませんでした。一覧を確認し、無ければもう一度操作してください'));
        loadMyTimesheet();
        return;
    }
    if (result && result.queued) {
        SES.toast.info(SES.i18n.t('pwa.queued', '端末に保存しました。オンライン復帰後に同期します'));
        return;
    }
    SES.toast.success(deleted ? SES.i18n.t('common.deleted', '削除しました') : SES.i18n.t('common.saved', '保存しました'));
    loadMyTimesheet();
}

function submitMyByMonth(contractId) {
    const row = myRowMap.get(String(contractId)) || {};
    let missingDays = 0;
    let missingDates = [];
    if (myMonthValue) {
        let [y, m] = myMonthValue.split('-');
        let daysInMonth = new Date(y, m, 0).getDate();
        // 未来日は入力できないため、未入力警告はJSTの今日までを数える（未来月は0日）。
        // 全月を数えると月中提出で必ず未来日が警告に並んでしまう。
        const today = myTodayJst();
        const lastDay = myMonthValue < today.slice(0, 7) ? daysInMonth
            : myMonthValue === today.slice(0, 7)
                ? Math.min(daysInMonth, Number(today.slice(8, 10))) : 0;
        let enteredDates = new Set((row.dailies || []).map(d => d.workDate));

        let cStart = row.contractStartDate ? new Date(row.contractStartDate) : null;
        let cEnd = row.contractEndDate ? new Date(row.contractEndDate) : null;

        for (let i = 1; i <= lastDay; i++) {
            let d = new Date(y, m - 1, i);
            let dStr = y + '-' + m + '-' + String(i).padStart(2, '0');

            if (d.getDay() !== 0 && d.getDay() !== 6) { // Weekdays only
                let inContract = true;
                if (cStart && dStr < row.contractStartDate) inContract = false;
                if (cEnd && dStr > row.contractEndDate) inContract = false;

                if (inContract && !enteredDates.has(dStr)) {
                    missingDays++;
                    missingDates.push(dStr);
                }
            }
        }
    }

    let html = SES.escapeHtml(SES.i18n.t('my.timesheet.submit.confirm', '提出しますか？'));
    if (missingDays > 0) {
        html = SES.escapeHtml(SES.i18n.t(
            'my.timesheet.submit.missingWeekdays',
            [missingDays, missingDates.join(', ')],
            '未入力の平日が {0} 日あります:\n{1}\n\nこのまま提出しますか？'
        )).replace(/\n/g, '<br>');
    }

    Swal.fire({
        title: SES.i18n.t('my.timesheet.submit', '提出'),
        html: html,
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.ok', 'OK'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        const url = '/api/my/timesheet/submit-by-month?contractId=' + encodeURIComponent(contractId)
            + '&workMonth=' + encodeURIComponent(myMonthValue);
        SES.api.post(url, {})
            .then(() => {
                SES.toast.success(SES.i18n.t('my.timesheet.submitted', '提出しました'));
                loadMyTimesheet();
            })
            .catch(() => { /* SES.apiが共通トーストを表示 */ });
    });
}

function submitMy(workRecordId) {
    Swal.fire({
        title: SES.i18n.t('my.timesheet.submit', '提出'),
        text: SES.i18n.t('my.timesheet.submit.confirm', '提出しますか？'),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.ok', 'OK'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.api.post('/api/my/timesheet/' + encodeURIComponent(workRecordId) + '/submit', {})
            .then(() => {
                SES.toast.success(SES.i18n.t('my.timesheet.submitted', '提出しました'));
                loadMyTimesheet();
            })
            .catch(() => { /* SES.apiが共通トーストを表示 */ });
    });
}
