// 自分のカレンダー接続（#1256）。設定が無いproviderのボタンは出さない。
document.addEventListener('DOMContentLoaded', () => {
    const options = () => ({
        includeCustomerName: document.getElementById('cal-include-customer').checked,
        includeEngineerName: document.getElementById('cal-include-engineer').checked,
        includeMeetingUrl: document.getElementById('cal-include-url').checked
    });
    SES.api.get('/api/profile/calendar-connections/subscription').then(sub => {
        document.getElementById('cal-include-customer').checked = !!sub.includeCustomerName;
        document.getElementById('cal-include-engineer').checked = !!sub.includeEngineerName;
        document.getElementById('cal-include-url').checked = !!sub.includeMeetingUrl;
    }).catch(() => {});
    document.getElementById('btn-issue-subscription').addEventListener('click', () => {
        SES.api.post('/api/profile/calendar-connections/subscription', options()).then(r => {
            const box = document.getElementById('subscription-url');
            box.textContent = r.url;
            box.classList.remove('d-none');
        }).catch(e => alert(e.message || e));
    });
    document.getElementById('btn-disable-subscription').addEventListener('click', () => {
        SES.api.delete('/api/profile/calendar-connections/subscription').then(() => {
            document.getElementById('subscription-url').classList.add('d-none');
        }).catch(e => alert(e.message || e));
    });
    function loadConnections() {
        SES.api.get('/api/profile/calendar-connections').then(rows => {
            document.getElementById('calendar-connections').innerHTML = (rows || []).map(r => `
                <div class="d-flex flex-wrap justify-content-between align-items-center gap-2 py-2 border-bottom border-secondary">
                    <div><strong>${SES.escapeHtml(r.provider)}</strong>
                        <span class="badge bg-secondary ms-2">${SES.escapeHtml(SES.i18n.t('calendar.status.' + r.status, r.status))}</span>
                        ${r.lastErrorKind ? `<span class="text-warning small ms-2">${SES.escapeHtml(r.lastErrorKind)}</span>` : ''}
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
                        .then(loadConnections)));
        }).catch(e => console.error(e));
    }
    loadConnections();
});
