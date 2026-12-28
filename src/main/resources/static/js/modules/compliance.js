// コンプライアンス（リスク項目）一覧（labor-compliance-check / FR-10）
$(document).ready(function() {
    loadComplianceFindings();
});

function loadComplianceFindings() {
    $.ajax({
        url: '/api/compliance/findings',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderCompliance(res.data);
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_fetch'));
            }
        },
        error: function(err) {
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('js.common.error_network'));
            }
            $('#complianceTableBody').html(`<tr><td colspan="5" class="text-center text-muted py-4">${SES.i18n.t('js.common.error_network')}</td></tr>`);
        }
    });
}

// ルール再実行: 全ルールを評価して t_compliance_finding へ同期し、
// 契約詳細の「コンプライアンス指摘」欄と結果・対応ステータスを一致させる（#431）
function runComplianceRules() {
    const $btn = $('#complianceRunRulesBtn');
    $btn.prop('disabled', true);
    $.ajax({
        url: '/api/compliance/rules/run',
        method: 'POST',
        success: function(res) {
            if (res.code === 200 && res.data) {
                Toast.success(SES.i18n.t('compliance.runDone',
                    [res.data.contractsEvaluated, res.data.opened, res.data.resolved]));
                loadComplianceFindings();
            } else {
                Toast.error(res.message || SES.i18n.t('compliance.runFailed'));
            }
        },
        error: function(xhr) {
            const msg = xhr.responseJSON && xhr.responseJSON.message;
            Toast.error(msg || SES.i18n.t('compliance.runFailed'));
        },
        complete: function() {
            $btn.prop('disabled', false);
        }
    });
}

function complianceStatusBadge(status) {
    const meta = {
        OPEN: ['compliance.status.open', 'status-danger'],
        ACKNOWLEDGED: ['compliance.status.acknowledged', 'status-warning'],
        IN_PROGRESS: ['compliance.status.inProgress', 'status-warning'],
        RESOLVED: ['compliance.status.resolved', 'status-success'],
        EXCEPTION_APPROVED: ['compliance.status.exceptionApproved', 'status-info']
    }[status];
    if (!meta) {
        // 再実行前で未同期の指摘。契約詳細へは再実行後に反映される
        return `<span class="status-badge status-secondary text-nowrap">${SES.escapeHtml(SES.i18n.t('compliance.status.notSynced'))}</span>`;
    }
    return `<span class="status-badge ${meta[1]} text-nowrap">${SES.escapeHtml(SES.i18n.t(meta[0]))}</span>`;
}

function renderCompliance(rows) {
    const $body = $('#complianceTableBody');
    if (!rows.length) {
        $body.html(`<tr><td colspan="5" class="text-center text-muted py-4">${SES.i18n.t('compliance.noRisk')}</td></tr>`);
        return;
    }
    let html = '';
    rows.forEach(function(r) {
        const badges = (r.findings || []).map(f =>
            `<span class="d-flex flex-wrap align-items-center gap-1 mb-1">`
            + `<span class="status-badge status-warning text-wrap text-start d-inline-block" title="${SES.escapeHtml(f.message)}">${SES.escapeHtml(f.message)}</span>`
            + complianceStatusBadge(f.status)
            // 例外承認中は有効期限も一覧で確認できるようにする（#844）。
            + (f.status === 'EXCEPTION_APPROVED' && f.exceptionExpiresAt
                ? `<span class="small text-muted text-nowrap">${SES.escapeHtml(SES.i18n.t('cpp.finding.expiresAt', '有効期限'))}: ${SES.escapeHtml(String(f.exceptionExpiresAt).replace('T', ' ').slice(0, 16))}</span>`
                : '')
            + `</span>`
        ).join('');
        const contractCell = r.contractId != null && SES.menu.can('contract')
            ? `<a href="/contract/detail/${encodeURIComponent(r.contractId)}" title="${SES.escapeHtml(SES.i18n.t('contract.action.detail'))}">${SES.escapeHtml(r.contractNo || '')}</a>`
            : SES.escapeHtml(r.contractNo || '');
        html += `<tr>
            <td class="text-nowrap">${contractCell}</td>
            <td class="name-cell">${SES.escapeHtml(r.engineerName || '')}</td>
            <td class="name-cell">${SES.escapeHtml(r.projectName || '')}</td>
            <td class="text-nowrap">${SES.escapeHtml(r.contractType || '')}</td>
            <td>${badges}</td>
        </tr>`;
    });
    $body.html(html);
}
