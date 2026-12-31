// 変更申請管理（engineer-self-service-portal-v2 A1 / design §6.2）
document.addEventListener('DOMContentLoaded', () => {
    const form = document.getElementById('searchForm');
    if (form) form.addEventListener('submit', (e) => { e.preventDefault(); load(1); });
    load(1);
    // 承認詳細からの遷移（#746）: openId の変更申請の詳細モーダルを開く。
    const openId = new URLSearchParams(window.location.search).get('openId');
    if (openId && /^\d+$/.test(openId)) {
        loadDetail(openId);
        bootstrap.Modal.getOrCreateInstance(document.getElementById('detailModal')).show();
    }
});

let crPage = { current: 1, size: 10, total: 0 };

function load(page) {
    crPage.current = page || 1;
    const params = {
        engineerName: document.getElementById('searchEngineerName').value || '',
        requestType: document.getElementById('searchType').value || '',
        status: document.getElementById('searchStatus').value || '',
        current: crPage.current,
        size: crPage.size
    };
    SES.api.get('/api/engineer-change-requests', params)
        .then(data => { crPage = { current: data.current, size: data.size, total: data.total }; render(data.records || []); })
        .catch(error => {
            console.error(error);
            console.error(error.message || '変更申請一覧の取得に失敗しました');
        });
}

function changeRequestTypeLabel(rawType) {
    const typeKey = String(rawType || '').replace(/\.change$/, '');
    return SES.i18n.t('changeRequest.type.' + typeKey, typeKey);
}

function changeRequestStatusBadge(status) {
    const map = {
        '下書き': ['status-secondary', 'changeRequest.status.draft'],
        '申請中': ['status-info', 'changeRequest.status.applied'],
        '承認済': ['status-success', 'changeRequest.status.approved'],
        '反映済': ['status-primary', 'changeRequest.status.reflected'],
        '差戻し': ['status-warning', 'changeRequest.status.returned'],
        '取下げ': ['status-secondary', 'changeRequest.status.withdrawn'],
        '却下': ['status-danger', 'changeRequest.status.rejected'],
        '競合': ['status-danger', 'changeRequest.status.conflict']
    };
    const entry = map[status];
    const cls = entry ? entry[0] : 'status-secondary';
    // 状態の内部値（日本語）を表示言語へ変換する。未知の値はそのまま表示する（#611）。
    const label = entry ? SES.i18n.t(entry[1], status) : (status || '-');
    return `<span class="status-badge ${cls} text-nowrap">${SES.escapeHtml(label)}</span>`;
}

function formatChangeRequestDateTime(val) {
    if (SES.util && typeof SES.util.formatDateTime === 'function') {
        return val ? SES.util.formatDateTime(val) : '—';
    }
    return val ? String(val).replace('T', ' ').substring(0, 16) : '—';
}

function render(rows) {
    const body = document.getElementById('requests-body');
    if (!rows.length) { body.innerHTML = '<tr><td colspan="7" class="text-center py-4 text-muted">' + SES.escapeHtml(SES.i18n.t('changeRequest.empty', '変更申請はありません')) + '</td></tr>'; return; }
    body.innerHTML = rows.map(r => `
        <tr>
            <td class="text-nowrap">${SES.escapeHtml(String(r.id))}</td>
            <td class="text-nowrap">${SES.escapeHtml(r.engineerName || '')}</td>
            <td class="text-nowrap">${SES.escapeHtml(changeRequestTypeLabel(r.requestType))}</td>
            <td class="text-nowrap">${changeRequestStatusBadge(r.status)}</td>
            <td class="text-nowrap">${SES.escapeHtml(approvalStatusLabel(r.approvalStatus))}</td>
            <td class="text-nowrap">${r.unappliedApproved ? '<span class="status-badge status-warning">' + SES.escapeHtml(SES.i18n.t('changeRequest.unapplied', '未反映')) + '</span>' : SES.escapeHtml(formatChangeRequestDateTime(r.appliedAt))}</td>
            <td class="text-nowrap"><button class="btn btn-sm btn-outline-primary text-nowrap" data-id="${r.id}" data-bs-toggle="modal" data-bs-target="#detailModal">${SES.escapeHtml(SES.i18n.t('common.detail','詳細'))}</button></td>
        </tr>`).join('');
    body.querySelectorAll('button[data-id]').forEach(btn => btn.addEventListener('click', () => loadDetail(btn.dataset.id)));
    const pag = document.getElementById('requests-pagination');
    const totalPages = Math.max(1, Math.ceil(crPage.total / crPage.size));
    const crStart = crPage.total === 0 ? 0 : (crPage.current - 1) * crPage.size + 1;
    const crEnd = Math.min(crPage.current * crPage.size, crPage.total);
    pag.innerHTML = `<span>${SES.escapeHtml(SES.pagination.infoText(crPage.total, crStart, crEnd))}</span>
        <span>
          <button class="btn btn-sm btn-outline-secondary" ${crPage.current <= 1 ? 'disabled' : ''} data-page="${crPage.current - 1}">${SES.escapeHtml(SES.i18n.t('common.page.prev','前へ'))}</button>
          <button class="btn btn-sm btn-outline-secondary ms-1" ${crPage.current >= totalPages ? 'disabled' : ''} data-page="${crPage.current + 1}">${SES.escapeHtml(SES.i18n.t('common.page.next','次へ'))}</button>
        </span>`;
    pag.querySelectorAll('button[data-page]').forEach(btn => btn.addEventListener('click', () => load(Number(btn.dataset.page))));
}

function loadDetail(id) {
    SES.api.get('/api/engineer-change-requests/' + id)
        .then(r => {
            const payload = parseJson(r.payloadJson);
            const diff = parseJson(r.diffJson);
            let html = `<dl class="row mb-0">
                <dt class="col-3">${SES.escapeHtml(SES.i18n.t('changeRequest.id','ID'))}</dt><dd class="col-9">${SES.escapeHtml(String(r.id))}</dd>
                <dt class="col-3">${SES.escapeHtml(SES.i18n.t('changeRequest.type','種別'))}</dt><dd class="col-9">${SES.escapeHtml(changeRequestTypeLabel(r.requestType))}</dd>
                <dt class="col-3">${SES.escapeHtml(SES.i18n.t('changeRequest.status','状態'))}</dt><dd class="col-9">${changeRequestStatusBadge(r.status)}</dd>
                <dt class="col-3">${SES.escapeHtml(SES.i18n.t('changeRequest.approvalStatus','承認状態'))}</dt><dd class="col-9">${SES.escapeHtml(approvalStatusLabel(r.approvalStatus))}</dd>
                <dt class="col-3">${SES.escapeHtml(SES.i18n.t('changeRequest.reflect','反映'))}</dt><dd class="col-9">${r.unappliedApproved ? '<span class="status-badge status-warning">' + SES.escapeHtml(SES.i18n.t('changeRequest.unapplied','未反映（監視対象）')) + '</span>' : SES.escapeHtml(formatChangeRequestDateTime(r.appliedAt))}</dd>
                ${r.reason ? `<dt class="col-3">${SES.escapeHtml(SES.i18n.t('changeRequest.reason','申請理由'))}</dt><dd class="col-9">${SES.escapeHtml(r.reason)}</dd>` : ''}
                ${r.approvalComment ? `<dt class="col-3">${SES.escapeHtml(SES.i18n.t('changeRequest.approvalComment','却下・差戻しの理由'))}</dt><dd class="col-9">${SES.escapeHtml(r.approvalComment)}</dd>` : ''}
                ${r.attachmentDocumentId ? `<dt class="col-3">${SES.escapeHtml(SES.i18n.t('changeRequest.attachment','添付書類'))}</dt><dd class="col-9"><a href="/api/engineer-change-requests/${r.id}/attachment" class="btn btn-sm btn-outline-info" target="_blank"><i class="bi bi-paperclip"></i> ${SES.escapeHtml(SES.i18n.t('changeRequest.downloadAttachment','添付ダウンロード'))} (#${r.attachmentDocumentId})</a></dd>` : ''}
            </dl>`;
            html += `<hr><h6>${SES.escapeHtml(SES.i18n.t('changeRequest.payload','申請内容'))}</h6>` + renderPayloadTable(payload, r.skillNames);
            if (Object.keys(diff).length) {
                html += `<h6>${SES.escapeHtml(SES.i18n.t('changeRequest.diff','変更差分'))}</h6>` + renderDiffTable(diff, r.skillNames);
            }
            document.getElementById('detail-body').innerHTML = html;
        })
        .catch(error => {
            console.error(error);
            console.error(error.message || '変更申請詳細の取得に失敗しました');
        });
}

function parseJson(s) {
    if (!s) return {};
    try { return JSON.parse(s); } catch (E) { return {}; }
}

function changeRequestFieldLabel(key) {
    const labels = { before: 'changeRequest.field.before', after: 'changeRequest.field.after', fullName: 'changeRequest.field.fullName', fullNameKana: 'changeRequest.field.fullNameKana', initialName: 'changeRequest.field.initialName', gender: 'changeRequest.field.gender', birthDate: 'changeRequest.field.birthDate', nationality: 'changeRequest.field.nationality', nearestStation: 'changeRequest.field.nearestStation', prefecture: 'changeRequest.field.prefecture', railwayCompany: 'changeRequest.field.railwayCompany', expectedUnitPrice: 'changeRequest.field.expectedUnitPrice', availableDate: 'changeRequest.field.availableDate', experienceYears: 'changeRequest.field.experienceYears', japaneseLevel: 'changeRequest.field.japaneseLevel', resumeSummary: 'changeRequest.field.resumeSummary', email: 'changeRequest.field.email', phone: 'changeRequest.field.phone', skills: 'changeRequest.field.skills', careers: 'changeRequest.field.careers', skillId: 'changeRequest.field.skillId', skill: 'changeRequest.field.skill', proficiency: 'changeRequest.field.proficiency', periodFrom: 'changeRequest.field.periodFrom', periodTo: 'changeRequest.field.periodTo', projectName: 'changeRequest.field.projectName', clientIndustry: 'changeRequest.field.clientIndustry', role: 'changeRequest.field.role', description: 'changeRequest.field.description', techStack: 'changeRequest.field.techStack', teamSize: 'changeRequest.field.teamSize' };
    return labels[key] ? SES.i18n.t(labels[key], key) : key;
}

function formatChangeRequestValue(val) {
    if (val === null || val === undefined || val === '') return '—';
    if (Array.isArray(val)) {
        return val.length ? val.map(item => formatChangeRequestValue(item)).join(' / ') : '—';
    }
    if (typeof val === 'object') {
        const entries = Object.keys(val).filter(k => val[k] !== null && val[k] !== undefined && val[k] !== '');
        return entries.length
            ? entries.map(k => changeRequestFieldLabel(k) + ': ' + formatChangeRequestValue(val[k])).join('、')
            : '—';
    }
    return String(val);
}

// 配列（skills/careers）は項目ごとの一覧、オブジェクトは「項目名: 値」の行として整形する。
// JSON生表示にしない。値・項目名とも必ず escape してから HTML に埋め込む（#330）。
function formatChangeRequestValueHtml(val, skillNames) {
    if (val === null || val === undefined || val === '') return '—';
    if (Array.isArray(val)) {
        if (!val.length) return '—';
        return '<ul class="mb-0 ps-3">' + val.map(item =>
            `<li>${formatChangeRequestValueHtml(item, skillNames)}</li>`).join('') + '</ul>';
    }
    if (typeof val === 'object') {
        const entries = Object.keys(val).filter(k => val[k] !== null && val[k] !== undefined && val[k] !== '');
        if (!entries.length) return '—';
        return entries.map(k => {
            // skillId はサーバーが解決したスキル名で表示する（#612）。解決できないIDは従来どおりIDを出す。
            if (k === 'skillId' && skillNames && skillNames[val[k]]) {
                return `${SES.escapeHtml(changeRequestFieldLabel('skill'))}: ${SES.escapeHtml(String(skillNames[val[k]]))}`;
            }
            return `${SES.escapeHtml(changeRequestFieldLabel(k))}: ${formatChangeRequestValueHtml(val[k], skillNames)}`;
        }).join('<br>');
    }
    return SES.escapeHtml(String(val));
}

function renderPayloadTable(payload, skillNames) {
    const keys = Object.keys(payload || {});
    if (!keys.length) return '<p class="text-muted small mb-0">—</p>';
    const rows = keys.map(k => `<tr><th class="text-nowrap" style="width:35%">${SES.escapeHtml(changeRequestFieldLabel(k))}</th><td>${formatChangeRequestValueHtml(payload[k], skillNames)}</td></tr>`).join('');
    return `<div class="table-responsive"><table class="table table-sm table-bordered align-middle"><tbody>${rows}</tbody></table></div>`;
}

function renderDiffTable(diff, skillNames) {
    const rows = Object.keys(diff || {}).map(k => {
        const entry = diff[k];
        // skill/career の diff は {skills:[...]} / {careers:[...]} 形式で before/after を持たない。
        // その場合は申請後の内容として after 側に整形表示し、before は「—」にする（#330）。
        const hasBeforeAfter = entry !== null && typeof entry === 'object' && !Array.isArray(entry)
            && ('before' in entry || 'after' in entry);
        const label = (hasBeforeAfter && entry.label) || changeRequestFieldLabel(k);
        const before = hasBeforeAfter ? entry.before : undefined;
        const after = hasBeforeAfter ? entry.after : entry;
        return `<tr><th class="text-nowrap" style="width:25%">${SES.escapeHtml(label)}</th><td>${formatChangeRequestValueHtml(before, skillNames)}</td><td class="text-center" style="width:2rem">→</td><td>${formatChangeRequestValueHtml(after, skillNames)}</td></tr>`;
    }).join('');
    const head = `<thead><tr><th></th><th>${SES.escapeHtml(changeRequestFieldLabel('before'))}</th><th></th><th>${SES.escapeHtml(changeRequestFieldLabel('after'))}</th></tr></thead>`;
    return `<div class="table-responsive"><table class="table table-sm table-bordered align-middle">${head}<tbody>${rows}</tbody></table></div>`;
}

function approvalStatusLabel(status) {
    if (!status) return '—';
    const labels = {
        requested: 'approval.status.requested', in_review: 'approval.status.inReview',
        returned: 'approval.status.returned', approved: 'approval.status.approved',
        rejected: 'approval.status.rejected', withdrawn: 'approval.status.withdrawn',
        conflict: 'approval.status.conflict'
    };
    return labels[status] ? SES.i18n.t(labels[status], status) : status;
}
