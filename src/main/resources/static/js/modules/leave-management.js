// 休暇管理画面（attendance-leave-overtime-compliance / T071）
(() => {
    const month = document.getElementById('leaveMonth');
    if (!month) return;
    const now = new Date();
    month.value = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`;
    month.addEventListener('change', load);
    document.getElementById('leaveBalanceLoad').addEventListener('click', loadBalance);
    loadEngineerOptions();
    load();

    function loadEngineerOptions() {
        const sel = document.getElementById('leaveBalanceEngineer');
        if (!sel) return;
        fetch('/api/engineers/options').then(read).then(data => {
            if (data.code !== 200) return;
            const placeholder = sel.querySelector('option[value=""]');
            sel.innerHTML = '';
            if (placeholder) sel.appendChild(placeholder);
            else {
                const opt = document.createElement('option');
                opt.value = '';
                opt.textContent = t('leave.selectEngineer', '要員を選択...');
                sel.appendChild(opt);
            }
            (data.data || []).forEach(e => {
                const opt = document.createElement('option');
                opt.value = e.id;
                opt.textContent = e.name || '';
                sel.appendChild(opt);
            });
        }).catch(error => {
            console.error(error);
            showError(error);
        });
    }

    function load() {
        fetch(`/api/leave?month=${encodeURIComponent(month.value)}`).then(read).then(data => {
            if (data.code !== 200) return showError(data.message);
            render(data.data || []);
        }).catch(showError);
    }

    function loadBalance() {
        const engineerId = document.getElementById('leaveBalanceEngineer').value;
        if (!engineerId) {
            SES.toast.error(t('leave.selectEngineerRequired', '要員を選択してください'));
            return;
        }

        const btn = document.getElementById('leaveBalanceLoad');
        const originalText = btn.innerHTML;
        btn.innerHTML = '<span class="spinner-border spinner-border-sm me-1" role="status" aria-hidden="true"></span>' + t('common.msg.loading', '読み込み中');
        btn.disabled = true;
        btn.setAttribute('aria-busy', 'true');

        fetch(`/api/leave/ledger/balance?engineerId=${encodeURIComponent(engineerId)}`).then(read).then(data => {
            if (data.code !== 200) return showError(data.message);
            const rows = (data.data || []).map(b => `<span class="badge bg-secondary me-2">${esc(b.leaveType)}: ${b.mode === 'internal' ? (b.balanceMinutes != null ? b.balanceMinutes : 0) : t('leave.balanceExternal','外部参照')}</span>`).join('');
            document.getElementById('leaveBalanceResult').innerHTML = rows || '';
            clearError();
        }).catch(err => {
            showError(err);
        }).finally(() => {
            btn.innerHTML = originalText;
            btn.disabled = false;
            btn.removeAttribute('aria-busy');
        });
    }

    function leaveStatusBadge(status) {
        const map = {
            '申請中': 'status-info',
            '承認済': 'status-success',
            '差戻し': 'status-warning',
            '取消済': 'status-secondary',
            '却下': 'status-danger'
        };
        const cls = map[status] || 'status-secondary';
        return `<span class="status-badge ${cls} text-nowrap">${esc(status || '-')}</span>`;
    }

    function render(rows) {
        document.getElementById('leaveManagementBody').innerHTML = rows.map(row => {
            const mins = Number(row.requestedMinutes != null ? row.requestedMinutes : 0);
            const minsText = `${(mins / 60).toFixed(1)}h <span class="text-muted small">(${mins.toLocaleString()}分)</span>`;
            return `<tr><td class="text-nowrap">${esc(row.engineerName || row.engineerId)}</td><td class="text-nowrap">${esc(row.leaveType)}</td><td class="text-nowrap">${esc(row.startDate)}</td><td class="text-nowrap">${esc(row.endDate || '—')}</td><td class="text-end text-nowrap">${minsText}</td><td class="text-nowrap">${leaveStatusBadge(row.status)}</td><td class="text-nowrap">${esc(row.approvalStatus || '—')}</td></tr>`;
        }).join('');
    }

    function read(response) {
        return response.json().then(data => {
            if (!response.ok || data.code !== 200) {
                throw new Error(data.message || t('leave.error', '休暇の処理に失敗しました'));
            }
            return data;
        });
    }
    function t(key, fallback) { return (typeof SES !== 'undefined' && SES.i18n) ? SES.i18n.t(key, fallback) : fallback; }
    function esc(value) { return (typeof SES !== 'undefined' && SES.escapeHtml) ? SES.escapeHtml(String(value ?? '')) : String(value ?? ''); }
    function clearError() { document.getElementById('leaveError').classList.add('d-none'); }
    function showError(error) {
        const el = document.getElementById('leaveError');
        const text = typeof error === 'string' && error.trim()
            ? error
            : t('leave.error', '休暇の処理に失敗しました');
        el.textContent = text;
        el.classList.remove('d-none');
    }
})();
