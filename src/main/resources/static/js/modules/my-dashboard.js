// マイダッシュボード（engineer-self-service-portal-v2 A1）
document.addEventListener('DOMContentLoaded', () => {
    loadDashboard();
});

function loadDashboard() {
    SES.api.get('/api/my/profile')
        .then(data => {
            renderProfile(data);
            renderRequestSummary(data);
        })
        .catch((error) => {
            const summary = document.getElementById('my-request-summary');
            // #1192: 未紐付けは共通案内だけにし、「読み込みに失敗」を重ねない。
            if (error && error.notLinked) { if (summary) summary.innerHTML = ''; return; }
            if (summary) summary.innerHTML = '<span class="text-warning">' + SES.escapeHtml(SES.i18n.t('my.dashboard.loadFailed', '読み込みに失敗しました')) + '</span>';
        });
}

// 要員ステータスは日本語の内部値で返るため、表示名だけ言語に合わせる（#458）。
function engineerStatusLabel(status) {
    const keys = { '稼動中': 'engineer.status.active', '退場予定': 'engineer.status.leavingScheduled',
        'Bench': 'engineer.status.bench', '提案中': 'engineer.status.proposed' };
    return keys[status] ? SES.i18n.t(keys[status], status) : status;
}

function renderProfile(data) {
    const name = document.getElementById('my-name');
    const badge = document.getElementById('my-badge');
    if (name) name.textContent = data.fullName || '—';
    if (badge) {
        const bits = [];
        if (data.status) bits.push(SES.escapeHtml(engineerStatusLabel(data.status)));
        if (data.primarySalesUserName) {
            bits.push(SES.escapeHtml(SES.i18n.t('my.dashboard.salesRep', [data.primarySalesUserName], '担当営業: {0}')));
        }
        badge.innerHTML = bits.join(' / ') || '&nbsp;';
    }
}

function renderRequestSummary(data) {
    const el = document.getElementById('my-request-summary');
    if (!el) return;
    const pending = data.pendingChangeRequests || 0;
    el.innerHTML = pending > 0
        ? '<span class="text-info">' + SES.escapeHtml(SES.i18n.t('my.dashboard.pendingRequests', [pending], '申請中/承認待ちの変更申請が {0} 件あります')) + '</span>'
        : '<span>' + SES.escapeHtml(SES.i18n.t('my.dashboard.noPending', '変更申請はありません')) + '</span>';
}
