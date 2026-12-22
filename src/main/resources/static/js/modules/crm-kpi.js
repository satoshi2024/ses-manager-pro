$(function () { loadCrmKpi(); });

/** 担当者名の表示名（#573）。未割当・不明（削除済みユーザー）は表示言語に合わせる。 */
function crmKpiOwnerLabel(owner) {
    if (!owner.ownerUserId) {
        return SES.i18n.t('crm.opportunity.unassigned', '未割当');
    }
    if (!owner.ownerName || owner.ownerName === '不明') {
        return SES.i18n.t('crm.kpi.unknown', '不明');
    }
    return owner.ownerName;
}

/** システム定義ラベル（不明・未入力）の表示名（#573）。利用者入力はそのまま出す。 */
function crmKpiSystemLabel(value) {
    if (value === '不明') {
        return SES.i18n.t('crm.kpi.unknown', '不明');
    }
    if (value === '未入力') {
        return SES.i18n.t('crm.kpi.notEntered', '未入力');
    }
    return value || '';
}

function loadCrmKpi() {
    $.get('/api/crm/opportunities/kpi', function (res) {
        if (res.code !== 200) { Toast.error(res.message || SES.i18n.t('crm.kpi.error')); return; }
        const data = res.data || {}, forecast = data.forecast || {};
        $('#kpi-opportunity-forecast').text(`¥${Number(forecast.opportunityAmount || 0).toLocaleString()} (${forecast.opportunityCount || 0})`);
        $('#kpi-proposal-forecast').text(`¥${Number(forecast.proposalAmount || 0).toLocaleString()} (${forecast.proposalCount || 0})`);
        $('#kpi-owner-body').html((data.owners || []).map(o => `<tr><td>${o.ownerUserId ? `<a href="/crm/opportunities?ownerUserId=${o.ownerUserId}" class="link-info">${SES.escapeHtml(crmKpiOwnerLabel(o))}</a>` : SES.escapeHtml(crmKpiOwnerLabel(o))}</td><td class="text-end tabular-nums">${o.leadCount}</td><td class="text-end tabular-nums">${o.convertedLeadCount}</td><td class="text-end tabular-nums">${o.leadConversionRate || 0}%</td><td class="text-end tabular-nums">${o.opportunityConversionRate || 0}%</td></tr>`).join('') || '<tr><td colspan="5" class="text-muted">-</td></tr>');
        $('#kpi-stage-body').html((data.stages || []).map(s => `<tr><td><a href="/crm/opportunities?stage=${encodeURIComponent(s.stage)}" class="link-info">${SES.escapeHtml(SES.i18n.e('opportunityStage', s.stage))}</a></td><td class="text-end tabular-nums">${s.count}</td><td class="text-end tabular-nums">¥${Number(s.amount || 0).toLocaleString()}</td><td class="text-end tabular-nums">¥${Number(s.weightedAmount || 0).toLocaleString()}</td><td class="text-end tabular-nums">${s.averageStagnationDays}</td><td class="text-end tabular-nums">${s.averageNoActivityDays}</td></tr>`).join(''));
        $('#kpi-lost-body').html((data.lostReasons || []).map(r => `<tr><td>${SES.escapeHtml(crmKpiSystemLabel(r.reason))}</td><td class="text-end tabular-nums">${r.count}</td><td class="text-end tabular-nums">¥${Number(r.amount || 0).toLocaleString()}</td></tr>`).join('') || '<tr><td class="text-muted">-</td></tr>');
        $('#kpi-source-body').html((data.sources || []).map(s => `<tr><td>${SES.escapeHtml(crmKpiSystemLabel(s.source))}</td><td class="text-end tabular-nums">${s.convertedLeadCount}/${s.leadCount}</td><td class="text-end tabular-nums">${s.roiRate || 0}%</td></tr>`).join('') || '<tr><td class="text-muted">-</td></tr>');
    }).fail(() => Toast.error(SES.i18n.t('crm.kpi.error')));
}
