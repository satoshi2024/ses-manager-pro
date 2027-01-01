/**
 * 初期設定のチェックリスト（管理者だけ。#1602）。ダッシュボード・システム設定・発行法人プロフィールで使う。
 */
// 項目 → [名前, 説明]（サーバーの SetupChecklistService と同じ項目）。
const SETUP_CHECKLIST_LABELS = {
    legalEntity: ['dashboard.setup.legalEntity', 'dashboard.setup.legalEntity.desc'],
    issuerProfile: ['dashboard.setup.issuerProfile', 'dashboard.setup.issuerProfile.desc'],
    bankAccount: ['dashboard.setup.bankAccount', 'dashboard.setup.bankAccount.desc'],
    registrationNumber: ['dashboard.setup.registrationNumber', 'dashboard.setup.registrationNumber.desc'],
    affiliation: ['dashboard.setup.affiliation', 'dashboard.setup.affiliation.desc'],
    employeeLink: ['dashboard.setup.employeeLink', 'dashboard.setup.employeeLink.desc'],
    calendar: ['dashboard.setup.calendar', 'dashboard.setup.calendar.desc'],
    expenseRoute: ['dashboard.setup.expenseRoute', 'dashboard.setup.expenseRoute.desc'],
    leaveRoute: ['dashboard.setup.leaveRoute', 'dashboard.setup.leaveRoute.desc'],
    lifecycleTemplate: ['dashboard.setup.lifecycleTemplate', 'dashboard.setup.lifecycleTemplate.desc'],
    paidLeave: ['dashboard.setup.paidLeave', 'dashboard.setup.paidLeave.desc'],
    payroll: ['dashboard.setup.payroll', 'dashboard.setup.payroll.desc'],
    portalDomain: ['dashboard.setup.portalDomain', 'dashboard.setup.portalDomain.desc']
};

// 初期設定のチェックリスト（管理者だけ。#1602）。枠は管理者の画面にだけ在る。
function loadSetupChecklist() {
    const card = document.getElementById('setup-checklist');
    if (!card) return;
    SES.api.get('/api/dashboard/setup-checklist').then(items => {
        const missing = (items || []).filter(item => !item.done && SETUP_CHECKLIST_LABELS[item.key]);
        const required = missing.filter(item => !item.optional);
        // ダッシュボードでは、任意の設定だけが残っている時は出さない。設定の画面では、済んだことも任意の残りも出す。
        const always = card.dataset.always === 'true';
        card.classList.toggle('d-none', !required.length && !always);
        if (!required.length && !always) return;
        const count = document.getElementById('setup-checklist-count');
        count.textContent = required.length
            ? SES.i18n.t('dashboard.setup.remaining', [required.length]) : SES.i18n.t('dashboard.setup.allDone');
        count.className = 'badge ms-2 ' + (required.length ? 'bg-warning text-dark' : 'bg-success');
        document.getElementById('setup-checklist-items').innerHTML = missing.map(item => {
            const labels = SETUP_CHECKLIST_LABELS[item.key];
            const count = item.missingCount > 0
                ? `<span class="badge bg-secondary ms-2">${SES.escapeHtml(SES.i18n.t('dashboard.setup.count', [item.missingCount]))}</span>` : '';
            const optional = item.optional
                ? `<span class="badge bg-info text-dark ms-2">${SES.escapeHtml(SES.i18n.t('dashboard.setup.optional'))}</span>` : '';
            return `<li class="list-group-item bg-transparent d-flex flex-wrap justify-content-between align-items-center gap-2" data-setup-key="${SES.escapeHtml(item.key)}">
                <div><div class="fw-bold">${SES.escapeHtml(SES.i18n.t(labels[0]))}${count}${optional}</div>
                <div class="small text-muted">${SES.escapeHtml(SES.i18n.t(labels[1]))}</div></div>
                <a class="btn btn-sm btn-outline-primary text-nowrap" href="${SES.escapeHtml(item.link)}">${SES.escapeHtml(SES.i18n.t('dashboard.setup.open'))}</a></li>`;
        }).join('');
    }).catch(error => console.error(error));
}

document.addEventListener('DOMContentLoaded', loadSetupChecklist);
