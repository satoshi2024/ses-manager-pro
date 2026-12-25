// 自分のカレンダー接続（#1256）。設定が無いproviderのボタンは出さない。
document.addEventListener('DOMContentLoaded', () => {
    const options = () => ({
        includeCustomerName: document.getElementById('cal-include-customer').checked,
        includeEngineerName: document.getElementById('cal-include-engineer').checked,
        includeMeetingUrl: document.getElementById('cal-include-url').checked
    });
    const t = key => SES.i18n.t(key);
    const esc = v => SES.escapeHtml(v == null ? '' : String(v));
    const PROVIDER_NAMES = { GOOGLE: 'Google', MICROSOFT: 'Microsoft' };
    // SES.api が失敗をトーストで出すので、ここでは記録だけする。
    const report = e => console.error(e);
    const showFailed = id => {
        document.getElementById(id).innerHTML = '<p class="text-danger small mb-0">' + esc(t('calendar.loadFailed')) + '</p>';
    };
    SES.api.get('/api/profile/calendar-connections/subscription').then(sub => {
        document.getElementById('cal-include-customer').checked = !!sub.includeCustomerName;
        document.getElementById('cal-include-engineer').checked = !!sub.includeEngineerName;
        document.getElementById('cal-include-url').checked = !!sub.includeMeetingUrl;
    }).catch(e => { Toast.error(t('calendar.loadFailed')); report(e); });
    document.getElementById('btn-issue-subscription').addEventListener('click', () => {
        SES.api.post('/api/profile/calendar-connections/subscription', options()).then(r => {
            const box = document.getElementById('subscription-url');
            box.textContent = r.url;
            box.classList.remove('d-none');
        }).catch(report);
    });
    document.getElementById('btn-disable-subscription').addEventListener('click', () => {
        SES.api.delete('/api/profile/calendar-connections/subscription').then(() => {
            document.getElementById('subscription-url').classList.add('d-none');
            Toast.success(t('common.msg.saved'));
        }).catch(report);
    });
    function loadConnections() {
        SES.api.get('/api/profile/calendar-connections').then(rows => {
            document.getElementById('calendar-connections').innerHTML = (rows || []).map(r => `
                <div class="d-flex flex-wrap justify-content-between align-items-center gap-2 py-2 border-bottom border-secondary">
                    <div><strong>${esc(PROVIDER_NAMES[r.provider] || r.provider)}</strong>
                        <span class="badge bg-secondary ms-2">${SES.escapeHtml(SES.i18n.t('calendar.status.' + r.status, r.status))}</span>
                        ${r.lastErrorKind ? `<span class="text-warning small ms-2">${esc(t('calendar.hasError'))}</span>` : ''}
                    </div>
                    <div class="d-flex gap-2">
                        ${r.configured
                            ? `<a class="btn btn-sm btn-primary" href="/integrations/calendar/${r.provider.toLowerCase()}/authorize">${SES.escapeHtml(SES.i18n.t('calendar.connect', '接続する'))}</a>
                               <button type="button" class="btn btn-sm btn-outline-danger" data-disconnect="${r.provider}">${SES.escapeHtml(SES.i18n.t('calendar.disconnect', '接続を切る'))}</button>`
                            : `<span class="text-muted small">${SES.escapeHtml(SES.i18n.t('calendar.notConfigured', '設定されていません'))}</span>`}
                    </div>
                </div>`).join('');
            document.querySelectorAll('[data-disconnect]').forEach(btn =>
                btn.addEventListener('click', () =>
                    SES.api.delete('/api/profile/calendar-connections/' + btn.dataset.disconnect)
                        .then(loadConnections).catch(report)));
        }).catch(e => { showFailed('calendar-connections'); report(e); });
    }
    // 管理者だけに出る欄。番号・状態だけを受け取り、URL・token・メールは扱わない。
    function loadOverview() {
        if (!document.getElementById('calendar-admin-overview')) return;
        Promise.all([SES.api.get('/api/profile/calendar-connections/admin-overview'),
            SES.api.get('/api/autocomplete/assignable-users')]).then(([rows, users]) => {
            const names = {};
            (users || []).forEach(u => { names[u.id] = u.realName || u.username; });
            document.getElementById('calendar-admin-overview').innerHTML = (rows || []).map(r => `<tr>
                <td>${esc(names[r.userId] || '#' + r.userId)}</td>
                <td>${esc(PROVIDER_NAMES[r.provider] || r.provider)}</td>
                <td>${esc(t('calendar.status.' + r.status))}</td>
                <td>${r.lastErrorKind ? esc(t('calendar.hasError')) : ''}</td>
            </tr>`).join('') || `<tr><td colspan="4" class="text-center text-muted">${esc(t('common.msg.noData'))}</td></tr>`;
        }).catch(e => {
            document.getElementById('calendar-admin-overview').innerHTML =
                `<tr><td colspan="4" class="text-danger">${esc(t('calendar.loadFailed'))}</td></tr>`;
            report(e);
        });
    }
    loadConnections();
    loadOverview();
});
