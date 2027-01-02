// 1on1管理（engineer-self-service-portal-v2 B2 / design §6.2）
document.addEventListener('DOMContentLoaded', () => {
    const form = document.getElementById('searchForm');
    if (form) form.addEventListener('submit', (e) => { e.preventDefault(); load(1); });
    load(1);
    initCreateOneOnOne();
});

let page = { current: 1, size: 10, total: 0 };

function load(p) {
    page.current = p || 1;
    const params = {
        engineerName: document.getElementById('searchEngineerName').value || '',
        status: document.getElementById('searchStatus').value || '',
        current: page.current, size: page.size
    };
    SES.api.get('/api/one-on-ones', params).then(d => { page = { current: d.current, size: d.size, total: d.total }; render(d.records || []); }).catch(error => {
        console.error(error);
        console.error(error.message || '1on1一覧の取得に失敗しました');
        // お知らせは数秒で消えるので、表の中に失敗と「もう一度」を残す（#1455）。
        SES.listLoadError.show('#oneonone-body', 7, () => load(page.current));
        document.getElementById('oneonone-pagination').innerHTML = '';
    });
}

const ONE_ON_ONE_STATUS_KEYS = {
    '申請': 'oneOnOne.status.requested',
    '日程確定': 'oneOnOne.status.scheduled',
    '実施済': 'oneOnOne.status.done',
    '取消': 'oneOnOne.status.cancelled'
};

function oneOnOneStatusBadge(status) {
    const map = {
        '申請': 'status-info',
        '日程確定': 'status-primary',
        '実施済': 'status-success',
        '取消': 'status-secondary'
    };
    const cls = map[status] || 'status-secondary';
    // DBの日本語状態は遷移判定だけに使い、表示はロケールへ変換する（#675）。
    const key = ONE_ON_ONE_STATUS_KEYS[status];
    const label = key ? SES.i18n.t(key, status) : (status || '-');
    return `<span class="status-badge ${cls} text-nowrap">${SES.escapeHtml(label)}</span>`;
}

function render(rows) {
    const body = document.getElementById('oneonone-body');
    // 機密相談の列も、保存できる人以外には出さない（#1151追加）。
    const showPrivateNote = !rows.length || rows.some(r => r.canEditPrivateNote);
    const privateHeader = document.getElementById('oneonone-private-note-header');
    if (privateHeader) privateHeader.classList.toggle('d-none', !showPrivateNote);
    if (!rows.length) {
        body.innerHTML = `<tr><td colspan="7" class="text-center py-4 text-muted">${SES.escapeHtml(SES.i18n.t('oneOnOne.noData', '該当する1on1はありません'))}</td></tr>`;
    } else {
    body.innerHTML = rows.map(r => `<tr>
        <td class="text-nowrap">${SES.escapeHtml(r.engineerName || SES.i18n.t('oneOnOne.engineerDeleted'))}</td>
        <td class="text-nowrap">${SES.escapeHtml(r.counterpartName || '')}</td>
        <td style="min-width: 120px;">${(r.candidateDates || []).map(d => `<span class="text-nowrap">${SES.escapeHtml(d)}</span>`).join(', ')}</td>
        <td class="text-nowrap">${SES.escapeHtml(r.scheduledAt ? String(r.scheduledAt).replace('T', ' ').substring(0, 16) : '—')}</td>
        <td class="text-nowrap">${oneOnOneStatusBadge(r.status)}</td>
        <td class="text-nowrap${showPrivateNote ? '' : ' d-none'}">${r.privateNoteRef ? `<span class="status-badge status-danger">${SES.escapeHtml(SES.i18n.t('oneOnOne.hrOnly', 'HR限定'))}</span>` : '—'}</td>
        <td class="text-end text-nowrap"><button type="button" class="btn btn-sm btn-outline-primary text-nowrap" data-id="${r.id}">${SES.escapeHtml(SES.i18n.t('common.detail','詳細'))}</button></td>
    </tr>`).join('');
    body.querySelectorAll('button[data-id]').forEach(b => b.addEventListener('click', () => openDetail(Number(b.dataset.id))));
    }
    const totalPages = Math.max(1, Math.ceil(page.total / page.size));
    document.getElementById('oneonone-pagination').innerHTML =
        `<span>${SES.escapeHtml(SES.pagination.infoText(page.total, page.total === 0 ? 0 : (page.current - 1) * page.size + 1, Math.min(page.current * page.size, page.total)))}</span>
        <span><button class="btn btn-sm btn-outline-secondary" ${page.current <= 1 ? 'disabled' : ''} data-p="${page.current - 1}">${SES.escapeHtml(SES.i18n.t('common.page.prev','前へ'))}</button>
        <button class="btn btn-sm btn-outline-secondary ms-1" ${page.current >= totalPages ? 'disabled' : ''} data-p="${page.current + 1}">${SES.escapeHtml(SES.i18n.t('common.page.next','次へ'))}</button></span>`;
    document.querySelectorAll('#oneonone-pagination button[data-p]').forEach(b => b.addEventListener('click', () => load(Number(b.dataset.p))));
}

function openDetail(id) {
    SES.api.get('/api/one-on-ones/' + id).then(r => {
        const isScheduled = r.status === '日程確定';
        const canSchedule = r.status === '申請';
        // 予定日より前は実施済にできない（#1557の同型。サーバでも断る）。
        const today = new Date();
        const todayText = today.getFullYear() + '-'
            + String(today.getMonth() + 1).padStart(2, '0') + '-'
            + String(today.getDate()).padStart(2, '0');
        const canComplete = isScheduled && !(r.scheduledAt && String(r.scheduledAt) > todayText);
        // 取消は申請・日程確定のみ（取消済・実施済には出さない。#519）
        const canCancel = r.status === '申請' || r.status === '日程確定';
        let html = `<dl class="row mb-2">
            <dt class="col-3">${SES.escapeHtml(SES.i18n.t('oneOnOne.engineerName', '要員名'))}</dt><dd class="col-9">${SES.escapeHtml(r.engineerName || SES.i18n.t('oneOnOne.engineerDeleted'))}</dd>
            <dt class="col-3">${SES.escapeHtml(SES.i18n.t('oneOnOne.counterpart', '相手'))}</dt><dd class="col-9">${SES.escapeHtml(r.counterpartName || '')}</dd>
            <dt class="col-3">${SES.escapeHtml(SES.i18n.t('oneOnOne.dates', '候補日'))}</dt><dd class="col-9">${SES.escapeHtml((r.candidateDates || []).join(', '))}</dd>
            <dt class="col-3">${SES.escapeHtml(SES.i18n.t('oneOnOne.status', '状態'))}</dt><dd class="col-9">${oneOnOneStatusBadge(r.status)}</dd>
            <dt class="col-3">${SES.escapeHtml(SES.i18n.t('oneOnOne.record', '実施記録'))}</dt><dd class="col-9">${SES.escapeHtml(r.employeeVisibleNote || '—')}</dd>
            ${r.cancellationReason ? `<dt class="col-3">${SES.escapeHtml(SES.i18n.t('oneOnOne.cancelReason', '取消理由'))}</dt><dd class="col-9">${SES.escapeHtml(r.cancellationReason)}</dd>` : ''}
        </dl>`;
        if (canSchedule) {
            html += `<div class="mb-2"><label class="form-label text-muted small" for="schedule-date">${SES.escapeHtml(SES.i18n.t('oneOnOne.scheduleDate','確定日程'))}</label>
                <input type="datetime-local" class="form-control form-control-sm bg-dark border-secondary text-light" id="schedule-date">
                <label class="form-label text-muted small mt-2" for="schedule-duration">${SES.escapeHtml(SES.i18n.t('oneOnOne.durationMinutes','長さ（分）'))}</label>
                <input type="number" min="15" step="15" value="60" class="form-control form-control-sm bg-dark border-secondary text-light" id="schedule-duration">
                <label class="form-label text-muted small mt-2" for="schedule-location">${SES.escapeHtml(SES.i18n.t('interview.location','場所'))}</label>
                <input type="text" class="form-control form-control-sm bg-dark border-secondary text-light" id="schedule-location">
                <label class="form-label text-muted small mt-2" for="schedule-url">${SES.escapeHtml(SES.i18n.t('interview.meetingUrl','会議URL'))}</label>
                <input type="url" class="form-control form-control-sm bg-dark border-secondary text-light" id="schedule-url" placeholder="https://"></div>
                <button class="btn btn-sm btn-outline-primary mb-2" id="btn-schedule">${SES.escapeHtml(SES.i18n.t('oneOnOne.schedule','日程確定'))}</button>`;
        }
        if (canComplete) {
            html += `<div class="mb-2"><label class="form-label text-muted small" for="done-note">${SES.escapeHtml(SES.i18n.t('oneOnOne.note','実施記録（本人公開）'))}</label>
                <textarea class="form-control form-control-sm bg-dark border-secondary text-light" id="done-note" rows="2">${SES.escapeHtml(r.employeeVisibleNote || '')}</textarea></div>
                <button class="btn btn-sm btn-outline-success mb-2" id="btn-complete">${SES.escapeHtml(SES.i18n.t('oneOnOne.complete','実施済にする'))}</button>`;
        }
        if (isScheduled && !canComplete) {
            // ボタンが無い理由を伝える（#1764）。
            html += `<p class="text-muted small mb-2" id="complete-hint">${SES.escapeHtml(SES.i18n.t('oneOnOne.completeLater', [String(r.scheduledAt).substring(0, 10)]))}</p>`;
        }
        if (canCancel) {
            html += `<button class="btn btn-sm btn-outline-danger mb-2" id="btn-cancel">${SES.escapeHtml(SES.i18n.t('oneOnOne.cancel','取消'))}</button>`;
        }
        // 機密相談欄は保存できる人（HR・指定管理者）にだけ出す（#1151追加）。
        // マネージャー等に出すと、書いても権限エラーで文が残らない。
        if (!r.canEditPrivateNote) {
            // 欄・ボタン自体を出さない
        } else if (r.privateNoteRef) {
            html += `<div class="mb-2"><label class="form-label text-muted small" for="private-note">${SES.escapeHtml(SES.i18n.t('oneOnOne.privateNote','機密相談（HR限定）'))}</label>
                <textarea class="form-control form-control-sm bg-dark border-secondary text-light" id="private-note" rows="3" placeholder="${SES.escapeHtml(SES.i18n.t('oneOnOne.privateNoteHint','保存済み。更新する場合は入力して保存'))}"></textarea></div>
                <button class="btn btn-sm btn-outline-warning mb-2" id="btn-private">${SES.escapeHtml(SES.i18n.t('oneOnOne.privateSave','機密メモ保存'))}</button>`;
        } else {
            html += `<div class="mb-2"><label class="form-label text-muted small" for="private-note">${SES.escapeHtml(SES.i18n.t('oneOnOne.privateNote','機密相談（HR限定）'))}</label>
                <textarea class="form-control form-control-sm bg-dark border-secondary text-light" id="private-note" rows="3"></textarea></div>
                <button class="btn btn-sm btn-outline-warning mb-2" id="btn-private">${SES.escapeHtml(SES.i18n.t('oneOnOne.privateSave','機密メモ保存'))}</button>`;
        }
        document.getElementById('detail-body').innerHTML = html;
        bootstrap.Modal.getOrCreateInstance(document.getElementById('detailModal')).show();
        const btn = (id, fn) => { const el = document.getElementById(id); if (el) el.addEventListener('click', fn); };
        btn('btn-schedule', () => {
            const date = document.getElementById('schedule-date').value;
            const payload = date && date.includes('T')
                ? { startAt: date, durationMinutes: Number(document.getElementById('schedule-duration').value) || 60,
                    locationType: document.getElementById('schedule-url').value ? 'ONLINE' : 'ONSITE',
                    locationText: document.getElementById('schedule-location').value || null,
                    meetingUrl: document.getElementById('schedule-url').value || null }
                : { scheduledAt: date };
            runOneOnOneAction(r.id, 'schedule', payload, 'oneOnOne.toast.scheduled', '日程を確定しました');
        });
        btn('btn-complete', () => {
            const note = document.getElementById('done-note').value;
            runOneOnOneAction(r.id, 'complete', { employeeVisibleNote: note }, 'oneOnOne.toast.completed', '実施済にしました');
        });
        btn('btn-cancel', () => confirmCancelOneOnOne(r.id));
        btn('btn-private', () => {
            const note = document.getElementById('private-note').value;
            if (!note.trim()) {
                SES.toast.error(SES.i18n.t('oneOnOne.privateNoteEmpty', '機密メモを入力してください'));
                return;
            }
            runOneOnOneAction(r.id, 'private-note', { note }, 'oneOnOne.toast.privateSaved', '機密メモを保存しました');
        });
    }).catch(error => {
        console.error(error);
        console.error(error.message || '1on1詳細の取得に失敗しました');
    });
}

// 取消は元に戻せず要員本人にも伝わるため、理由を必須入力させて確認してから実行する（#519）。
// 理由はサーバでも空・長さを検証し、管理側の詳細に残す。
function confirmCancelOneOnOne(id) {
    return Swal.fire({
        title: SES.i18n.t('oneOnOne.cancelConfirm.title', 'この1on1を取消しますか？'),
        text: SES.i18n.t('oneOnOne.cancelConfirm.text', '取消すと元に戻せません。要員本人の1on1一覧にも取消として表示されます。'),
        icon: 'warning',
        input: 'textarea',
        inputLabel: SES.i18n.t('oneOnOne.cancelReason', '取消理由'),
        inputAttributes: { maxlength: 2000 },
        inputValidator: value => value && value.trim()
            ? undefined
            : SES.i18n.t('error.oneOnOne.cancelReasonRequired', '取消理由を入力してください'),
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        confirmButtonText: SES.i18n.t('oneOnOne.cancel', '取消'),
        cancelButtonText: SES.i18n.t('common.back', '戻る')
    }).then(result => {
        if (!result.isConfirmed) return;
        return runOneOnOneAction(id, 'cancel', { reason: String(result.value || '').trim() },
            'oneOnOne.toast.cancelled', '1on1を取消しました');
    });
}

function runOneOnOneAction(id, action, payload, successKey, successFallback) {
    return SES.api.post('/api/one-on-ones/' + encodeURIComponent(id) + '/' + action, payload)
        .then(() => {
            if (successKey) SES.toast.success(SES.i18n.t(successKey, successFallback));
            load(page.current);
            openDetail(id);
        })
        .catch(error => {
            console.error(error);
            console.error(error.message || '1on1の更新に失敗しました');
        });
}

// 管理側からの登録（#1597）。相手の候補は要員ごとに決まるため、要員を選んだ後に読み込む。
function initCreateOneOnOne() {
    const button = document.getElementById('btn-new-one-on-one');
    const form = document.getElementById('new-one-on-one-form');
    if (!button || !form) return;
    const modalEl = document.getElementById('newOneOnOneModal');
    const engineer = document.getElementById('new-one-on-one-engineer');
    const counterpart = document.getElementById('new-one-on-one-counterpart');
    const submit = document.getElementById('new-one-on-one-submit');
    const option = (value, label) => {
        const el = document.createElement('option');
        el.value = value;
        el.textContent = label;
        return el;
    };
    const resetCounterparts = () => {
        while (counterpart.options.length > 1) counterpart.remove(1);
        counterpart.value = '';
        counterpart.disabled = true;
    };
    button.addEventListener('click', () => {
        form.reset();
        resetCounterparts();
        bootstrap.Modal.getOrCreateInstance(modalEl).show();
        if (engineer.options.length > 1) return;
        SES.api.get('/api/engineers', { size: 500 }).then(result => {
            if (engineer.options.length > 1) return;
            ((result && result.records) || []).forEach(e => engineer.appendChild(option(e.id, e.fullName || '')));
        }).catch(error => console.error(error));
    });
    engineer.addEventListener('change', () => {
        const id = engineer.value;
        resetCounterparts();
        if (!id) return;
        SES.api.get('/api/one-on-ones/counterparts', { engineerId: id }).then(list => {
            if (engineer.value !== id) return;
            resetCounterparts();
            (list || []).forEach(c => counterpart.appendChild(option(c.userId,
                (c.name || '') + '（' + SES.i18n.e('userRole', c.role) + '）')));
            counterpart.disabled = false;
        }).catch(error => console.error(error));
    });
    form.addEventListener('submit', event => {
        event.preventDefault();
        if (submit.disabled) return;
        const dates = Array.from(document.querySelectorAll('.new-one-on-one-date'))
            .map(input => input.value).filter(Boolean);
        if (!engineer.value || !counterpart.value || !dates.length) {
            SES.toast.error(SES.i18n.t('oneOnOne.new.required'));
            return;
        }
        if (new Set(dates).size !== dates.length) {
            SES.toast.error(SES.i18n.t('error.oneOnOne.duplicateDates'));
            return;
        }
        submit.disabled = true;
        SES.api.post('/api/one-on-ones', {
            engineerId: Number(engineer.value), counterpartUserId: Number(counterpart.value), candidateDates: dates
        }).then(() => {
            bootstrap.Modal.getOrCreateInstance(modalEl).hide();
            SES.toast.success(SES.i18n.t('oneOnOne.toast.created'));
            load(1);
        }).catch(error => console.error(error)).finally(() => { submit.disabled = false; });
    });
}
