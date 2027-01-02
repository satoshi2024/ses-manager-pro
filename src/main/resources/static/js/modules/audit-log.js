// 監査ログ画面

let auditLogUri = '';

$(document).ready(function() {
    $('#searchUsername, #searchUriKeyword, #searchReferenceType, #searchReferenceId').on('input', updateAuditLogExportLink);
    $('#searchMethod, #searchFromDate, #searchToDate, #searchResult').on('change', updateAuditLogExportLink);
    // 通知から開いた時（?uri=）は、対象の操作の記録だけを出す（#991）。
    const uri = new URLSearchParams(window.location.search).get('uri');
    if (uri && uri.startsWith('/api/')) {
        auditLogUri = uri;
        SES.focusTarget.notice('only');
        // CSVは対象だけに絞れないため、画面と違う内容を出さないよう隠す。
        $('#auditLogExportLink').addClass('d-none');
    }
    loadAuditLogs(1);
});

/** 検索ボタン。通知の対象だけの表示をやめて、入力した条件で探す。 */
function searchAuditLogs() {
    if (auditLogUri) {
        auditLogUri = '';
        $('#focus-target-notice').remove();
        $('#auditLogExportLink').removeClass('d-none');
    }
    loadAuditLogs(1);
}

// 絞り込み条件を集める（#1174: 期間・URI・対象・結果を含む）。一覧とCSVで同じ条件を使う。
function auditLogFilters() {
    const filters = {};
    const fields = {
        username: '#searchUsername',
        method: '#searchMethod',
        fromDate: '#searchFromDate',
        toDate: '#searchToDate',
        uriKeyword: '#searchUriKeyword',
        referenceType: '#searchReferenceType',
        referenceId: '#searchReferenceId',
        result: '#searchResult'
    };
    Object.entries(fields).forEach(([key, selector]) => {
        const value = ($(selector).val() || '').trim();
        if (value) filters[key] = value;
    });
    return filters;
}

// 絞り込み条件をCSV出力リンクへ反映する（#260・#1174）
function updateAuditLogExportLink() {
    const params = new URLSearchParams(auditLogFilters());
    const query = params.toString();
    $('#auditLogExportLink').attr('href', '/api/audit-logs/export.csv' + (query ? '?' + query : ''));
}

function loadAuditLogs(page = 1) {
    updateAuditLogExportLink();
    const data = Object.assign({ current: page, size: 10 }, auditLogFilters());
    if (auditLogUri) data.uri = auditLogUri;

    $.ajax({
        url: '/api/audit-logs',
        method: 'GET',
        data: data,
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderAuditLogs(res.data.records || res.data);
                if (res.data.total !== undefined) {
                    renderPagination(res.data);
                }
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.fetchFail'));
            }
        },
        error: function(err) {
            console.error(err);
            // 前の結果を残すと条件を無視したように見えるため、理由を表に出す（#1809）
            const reason = (err && err.responseJSON && err.responseJSON.message) || SES.i18n.t('common.msg.fetchFail');
            $('#audit-log-table-body').html('<tr><td colspan="7" class="text-center text-danger py-4">'
                + SES.escapeHtml(reason) + '</td></tr>');
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('common.msg.networkError'));
            }
        }
    });
}

function formatAuditDateTime(value) {
    if (!value) return '-';
    const s = String(value);
    const m = s.match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}:\d{2}:\d{2})/);
    if (m) {
        return `${m[1]}/${m[2]}/${m[3]} ${m[4]}`;
    }
    return s;
}

function actorTypeLabel(value) {
    const keys = {
        HUMAN: 'auditLog.actorType.HUMAN',
        SYSTEM: 'auditLog.actorType.SYSTEM',
        SCHEDULER: 'auditLog.actorType.SCHEDULER',
        PROVIDER: 'auditLog.confirmationSource.WEBHOOK',
        UNAUTHENTICATED: 'auditLog.actorType.UNAUTHENTICATED',
        LEGACY_UNRESOLVED: 'auditLog.actorType.LEGACY_UNRESOLVED'
    };
    return keys[value] ? SES.i18n.t(keys[value]) : (value || SES.i18n.t('auditLog.actorType.LEGACY_UNRESOLVED'));
}

function confirmationSourceLabel(value) {
    const keys = {
        MANUAL_API: 'auditLog.confirmationSource.MANUAL_API',
        BATCH: 'auditLog.confirmationSource.BATCH',
        WEBHOOK: 'auditLog.confirmationSource.WEBHOOK',
        SCHEDULER_POLL: 'auditLog.confirmationSource.SCHEDULER_POLL',
        PROVIDER_SYNC: 'auditLog.confirmationSource.PROVIDER_SYNC',
        PROVIDER_CALLBACK: 'auditLog.confirmationSource.PROVIDER_CALLBACK',
        LEGACY_UNRESOLVED: 'auditLog.confirmationSource.LEGACY_UNRESOLVED'
    };
    return keys[value] ? SES.i18n.t(keys[value]) : (value || SES.i18n.t('auditLog.confirmationSource.LEGACY_UNRESOLVED'));
}

// 要員の派遣の雇用条件（#1077）: 監査の前後の状態を、変わった項目だけ読める形で出す。
// 文章の項目は指紋（set#…）しか残していないため、値は出さず変わったことだけを示す。
const DISPATCH_EMPLOYMENT_FIELDS = [
    ['term', 'dispatchEmployment.termType'],
    ['emp', 'dispatchEmployment.employmentPeriod'],
    ['cont', 'dispatchEmployment.continuousFrom'],
    ['valid', 'dispatchEmployment.validPeriod'],
    ['flag0', 'dispatchEmployment.salaryRaiseFlag'],
    ['flag1', 'dispatchEmployment.retirementAllowanceFlag'],
    ['flag2', 'dispatchEmployment.bonusFlag'],
    ['flag3', 'dispatchEmployment.agreementTargetFlag'],
    ['agr', 'dispatchEmployment.laborAgreementId'],
    ['wage', 'dispatchEmployment.wageDeterminationDetail'],
    ['leave', 'dispatchEmployment.leaveDetail'],
    ['complaint', 'dispatchEmployment.complaintHandlingDetail'],
    ['contact', 'dispatchEmployment.explanationContactDetail']
];

function parseDispatchEmploymentState(state) {
    if (!state || !String(state).startsWith('term=')) return null;
    const values = {};
    String(state).split(';').forEach(part => {
        const at = part.indexOf('=');
        if (at > 0) values[part.slice(0, at)] = part.slice(at + 1);
    });
    (values.flags || '').split('/').forEach((flag, index) => { values['flag' + index] = flag; });
    return values;
}

function auditStateValue(field, value) {
    if (value === undefined || value === '' || value === '-' || value === 'empty') {
        return SES.i18n.t('auditLog.change.empty');
    }
    if (field === 'term') {
        const terms = { FIXED_TERM: 'dispatchEmployment.term.fixedTerm', INDEFINITE: 'dispatchEmployment.term.indefinite' };
        return terms[value] ? SES.i18n.t(terms[value]) : value;
    }
    if (field === 'emp' || field === 'valid') {
        return value.split('..').map(date => date === '-' ? '' : date).join(' ～ ');
    }
    if (field === 'flag3') {
        return SES.i18n.t(value === '1' ? 'dispatchEmployment.agreementTarget.yes' : 'dispatchEmployment.agreementTarget.no');
    }
    if (field.startsWith('flag')) {
        return SES.i18n.t(value === '1' ? 'dispatchEmployment.presence.yes' : 'dispatchEmployment.presence.no');
    }
    return value.startsWith('set') ? SES.i18n.t('auditLog.change.entered') : value;
}

function auditChangesHtml(log) {
    const before = parseDispatchEmploymentState(log.beforeState);
    const after = parseDispatchEmploymentState(log.afterState);
    if (!before && !after) return '';
    const lines = DISPATCH_EMPLOYMENT_FIELDS.map(([field, labelKey]) => {
        const from = before ? before[field] : undefined;
        const to = after ? after[field] : undefined;
        if (from === to) return '';
        // 状態は255文字で切れることがある。片側にだけ無い項目は、変わったと決めつけない。
        if (before && after && (from === undefined || to === undefined)) return '';
        const isText = [from, to].every(value => String(value).startsWith('set'));
        const change = isText
            ? SES.i18n.t('auditLog.change.changed')
            : `${auditStateValue(field, from)} → ${auditStateValue(field, to)}`;
        return `<li>${SES.escapeHtml(SES.i18n.t(labelKey))}: ${SES.escapeHtml(change)}</li>`;
    }).join('');
    return lines ? `<ul class="list-unstyled text-muted mb-0 mt-1 audit-change-list">${lines}</ul>` : '';
}

function renderAuditLogs(records) {
    const tbody = $('#audit-log-table-body');
    tbody.empty();

    if (!records || records.length === 0) {
        tbody.append('<tr><td colspan="7" class="text-center text-muted py-4">' + SES.i18n.t('common.msg.noData') + '</td></tr>');
        return;
    }

    records.forEach(log => {
        const statusClass = log.status >= 200 && log.status < 300 ? 'text-accent-green' : 'text-danger';
        const actorType = actorTypeLabel(log.actorType || 'LEGACY_UNRESOLVED');
        const confirmationSource = confirmationSourceLabel(log.confirmationSource || 'LEGACY_UNRESOLVED');
        const tr = `
            <tr>
                <td class="ps-4 py-2 text-muted small text-nowrap font-monospace">${SES.escapeHtml(formatAuditDateTime(log.createdAt))}</td>
                <td class="py-2 text-nowrap">${SES.escapeHtml(log.username || '-')}</td>
                <td class="py-2 text-nowrap"><span class="status-badge status-secondary">${SES.escapeHtml(log.method)}</span></td>
                <td class="py-2 small audit-uri-cell"><span class="font-monospace">${SES.escapeHtml(log.uri)}</span>${auditChangesHtml(log)}</td>
                <td class="py-2 ${statusClass} fw-bold text-nowrap">${log.status}</td>
                <td class="py-2 text-nowrap"><span class="status-badge status-secondary">${SES.escapeHtml(actorType)}</span></td>
                <td class="py-2 text-nowrap"><span class="status-badge status-info">${SES.escapeHtml(confirmationSource)}</span></td>
            </tr>
        `;
        tbody.append(tr);
    });
}

function renderPagination(pageData) {
    const container = $('.card-footer');
    if (pageData.total === 0) {
        container.html('<div class="text-muted small ps-2">' + SES.i18n.t('auditLog.pagination.zero') + '</div>');
        return;
    }

    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);

    let html = `<div class="text-muted small ps-2">${SES.i18n.t('auditLog.pagination.info', { total: pageData.total, start: start, end: end })}</div>
        <nav aria-label="Page navigation"><ul class="pagination pagination-sm mb-0 pe-2">`;

    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link" href="javascript:void(0)" onclick="loadAuditLogs(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link" href="javascript:void(0)"><i class="bi bi-chevron-left"></i></a></li>`;
    }
    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active"><a class="page-link fw-bold" href="javascript:void(0)">${i}</a></li>`;
        } else if (i <= 3 || i >= pageData.pages - 2 || Math.abs(i - pageData.current) <= 1) {
            html += `<li class="page-item"><a class="page-link" href="javascript:void(0)" onclick="loadAuditLogs(${i})">${i}</a></li>`;
        }
    }
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link" href="javascript:void(0)" onclick="loadAuditLogs(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link" href="javascript:void(0)"><i class="bi bi-chevron-right"></i></a></li>`;
    }
    html += `</ul></nav>`;
    container.html(html);
}
