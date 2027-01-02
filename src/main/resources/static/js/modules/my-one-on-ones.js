// 1on1（engineer-self-service-portal-v2 B2）
let oneOnOnePage = 1;
const ONEONONE_PAGE_SIZE = 10;

document.addEventListener('DOMContentLoaded', () => {
    loadSalesUsers();
    load();
    document.getElementById('oneonone-status-filter').addEventListener('change', () => { oneOnOnePage = 1; load(); });
    document.getElementById('oneonone-prev').addEventListener('click', () => { if (oneOnOnePage > 1) { oneOnOnePage--; load(); } });
    document.getElementById('oneonone-next').addEventListener('click', () => { oneOnOnePage++; load(); });
    document.getElementById('oneonone-submit').addEventListener('click', create);
    // 再オープン時に前回の候補日を残さない（#491）。
    document.getElementById('oneOnOneModal').addEventListener('hidden.bs.modal', resetCandidateDates);
});

function loadSalesUsers() {
    // 相手候補（担当営業・HR・上長）はサーバーが本人scopeで解決する（#490）。
    SES.api.get('/api/my/one-on-ones/counterparts').then(candidates => {
        const sel = document.getElementById('oneonone-counterpart');
        sel.innerHTML = '';
        const roleKeys = { '営業': 'my.oneOnOne.role.sales', 'HR': 'my.oneOnOne.role.hr', 'マネージャー': 'my.oneOnOne.role.manager' };
        (candidates || []).forEach(c => {
            const opt = document.createElement('option');
            opt.value = c.userId;
            const roleLabel = roleKeys[c.role] ? SES.i18n.t(roleKeys[c.role], c.role) : c.role;
            opt.textContent = (c.name || c.userId) + (roleLabel ? '（' + roleLabel + '）' : '');
            sel.appendChild(opt);
        });
        if (!sel.options.length) {
            const opt = document.createElement('option');
            opt.value = '';
            opt.textContent = SES.i18n.t('my.oneOnOne.noCounterpart', '相談相手が未設定です');
            sel.appendChild(opt);
        }
    }).catch(error => {
        console.error(error);
        if (error && error.notLinked) return; // #1192: 共通案内を表示済み
        Toast.error(SES.errorText(error, SES.i18n.t('my.oneOnOne.noCounterpart', '相談相手が未設定です')));
    });
}

function load() {
    const status = document.getElementById('oneonone-status-filter').value;
    const params = { current: oneOnOnePage, size: ONEONONE_PAGE_SIZE };
    if (status) params.status = status;
    SES.api.get('/api/my/one-on-ones', params)
        .then(data => {
            render(data.records || []);
            const pages = Math.max(1, Number(data.pages || 1));
            if (oneOnOnePage > pages) { oneOnOnePage = pages; load(); return; }
            document.getElementById('oneonone-page-info').textContent =
                SES.i18n.t('my.oneOnOne.pageInfo', [oneOnOnePage, pages, Number(data.total || 0)], '{0} / {1}');
            document.getElementById('oneonone-prev').disabled = oneOnOnePage <= 1;
            document.getElementById('oneonone-next').disabled = oneOnOnePage >= pages;
        })
        .catch(error => {
            console.error(error);
            if (error && error.notLinked) return; // #1192: 共通案内を表示済み
            Toast.error(SES.errorText(error, SES.i18n.t('myOneOnOne.msg.listFetchFailed')));
        });
}

const ONEONONE_STATUS_KEYS = { '申請': 'oneOnOne.status.requested', '日程確定': 'oneOnOne.status.scheduled', '実施済': 'oneOnOne.status.done', '取消': 'oneOnOne.status.cancelled' };
function oneOnOneStatusLabel(status) {
    return ONEONONE_STATUS_KEYS[status] ? SES.i18n.t(ONEONONE_STATUS_KEYS[status], status) : (status || '');
}

async function showDetail(id) {
    try {
        const r = await SES.api.get('/api/my/one-on-ones/' + id);
        const row = (label, value) => '<div class="mb-2"><span class="text-muted">' + SES.escapeHtml(label)
            + '</span><div style="white-space:pre-wrap">' + SES.escapeHtml(value || '—') + '</div></div>';
        document.getElementById('oneonone-detail-body').innerHTML =
            row(SES.i18n.t('my.oneOnOne.counterpart', '相手'), r.counterpartName)
            + row(SES.i18n.t('my.oneOnOne.dates', '候補日'), (r.candidateDates || []).join(', '))
            + row(SES.i18n.t('my.oneOnOne.scheduled', '確定日程'), r.scheduledAt)
            + row(SES.i18n.t('my.oneOnOne.status', '状態'), typeof oneOnOneStatusLabel === 'function' ? oneOnOneStatusLabel(r.status) : r.status)
            + row(SES.i18n.t('my.oneOnOne.note', '実施記録'), r.employeeVisibleNote);
        bootstrap.Modal.getOrCreateInstance(document.getElementById('oneOnOneDetailModal')).show();
    } catch (e) {
        console.error(e);
        Toast.error(SES.errorText(e, SES.i18n.t('myOneOnOne.msg.detailFetchFailed')));
    }
}

function render(rows) {
    const body = document.getElementById('oneonone-body');
    if (!rows.length) { body.innerHTML = '<tr><td colspan="6" class="text-center py-4 text-muted">' + SES.escapeHtml(SES.i18n.t('my.oneOnOne.empty', '1on1申請はありません')) + '</td></tr>'; return; }
    body.innerHTML = rows.map(r => {
        const canCancel = r.status === '申請';
        const ops = `<button class="btn btn-sm btn-outline-info me-1" data-detail-id="${r.id}">${SES.escapeHtml(SES.i18n.t('common.detail','詳細'))}</button>`
            + (canCancel ? `<button class="btn btn-sm btn-outline-secondary" data-id="${r.id}">${SES.escapeHtml(SES.i18n.t('my.oneOnOne.cancel','取消'))}</button>` : '');
        return `<tr>
            <td class="text-nowrap">${SES.escapeHtml(r.counterpartName || '')}</td>
            <td style="min-width: 120px;">${(r.candidateDates || []).map(d => `<span class="text-nowrap">${SES.escapeHtml(d)}</span>`).join(', ')}</td>
            <td class="text-nowrap">${SES.escapeHtml(r.scheduledAt || '—')}</td>
            <td class="text-nowrap">${SES.escapeHtml(oneOnOneStatusLabel(r.status))}</td>
            <td style="min-width: 10rem;">${SES.escapeHtml(r.employeeVisibleNote || '—')}</td>
            <td class="text-nowrap">${ops}</td>
        </tr>`;
    }).join('');
    body.querySelectorAll('button[data-id]').forEach(btn => btn.addEventListener('click', () => cancel(btn.dataset.id)));
    body.querySelectorAll('button[data-detail-id]').forEach(btn => btn.addEventListener('click', () => showDetail(btn.dataset.detailId)));
}

function resetCandidateDates() {
    [1, 2, 3, 4, 5].forEach(n => { document.getElementById('candidate-' + n).value = ''; });
}

async function cancel(id) {
    const result = await Swal.fire({
        title: SES.i18n.t('my.oneOnOne.cancelConfirm', 'この1on1申請を取消しますか？'),
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('my.oneOnOne.cancel', '取消'),
        cancelButtonText: SES.i18n.t('common.back', '戻る')
    });
    if (!result.isConfirmed) return;
    try {
        await SES.api.post('/api/my/one-on-ones/' + id + '/cancel', {});
        Toast.success(SES.i18n.t('my.oneOnOne.cancelled', '1on1申請を取消しました'));
        load();
    } catch (e) {
        console.error(e);
        Toast.error(SES.errorText(e, SES.i18n.t('myOneOnOne.msg.cancelFailed')));
    }
}

async function create() {
    const counterpartUserId = document.getElementById('oneonone-counterpart').value;
    const dates = [1, 2, 3, 4, 5].map(n => document.getElementById('candidate-' + n).value).filter(v => v);
    if (!counterpartUserId || !dates.length) {
        Toast.error(SES.i18n.t('my.oneOnOne.required', '相手と候補日を指定してください'));
        return;
    }
    if (new Set(dates).size !== dates.length) {
        Toast.error(SES.i18n.t('error.oneOnOne.duplicateDates'));
        return;
    }
    try {
        await SES.api.post('/api/my/one-on-ones', { counterpartUserId: Number(counterpartUserId), candidateDates: dates });
        Toast.success(SES.i18n.t('my.oneOnOne.created', '1on1を申請しました'));
        resetCandidateDates();
        load();
        const modal = bootstrap.Modal.getInstance(document.getElementById('oneOnOneModal'));
        if (modal) modal.hide();
    } catch (e) {
        console.error(e);
        Toast.error(SES.errorText(e, SES.i18n.t('myOneOnOne.msg.requestFailed')));
    }
}
