// 休暇管理画面（attendance-leave-overtime-compliance / T071）
(() => {
    const month = document.getElementById('leaveMonth');
    if (!month) return;
    // 承認詳細からの遷移（#746）: month は対象の開始月、leaveId は対象行の強調。
    const urlParams = new URLSearchParams(window.location.search);
    const paramMonth = urlParams.get('month');
    const highlightLeaveId = urlParams.get('leaveId');
    const now = new Date();
    month.value = paramMonth && /^\d{4}-(0[1-9]|1[0-2])$/.test(paramMonth)
        ? paramMonth
        : `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`;
    month.addEventListener('change', load);
    document.getElementById('leaveBalanceLoad').addEventListener('click', loadBalance);
    const grantSubmit = document.getElementById('leaveGrantSubmit');
    if (grantSubmit) {
        grantSubmit.addEventListener('click', submitGrant);
        const grantDate = document.getElementById('leaveGrantDate');
        const today = new Date();
        grantDate.value = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`;
    }
    const proxySubmit = document.getElementById('leaveProxySubmit');
    if (proxySubmit) proxySubmit.addEventListener('click', submitProxy);
    const proxyNew = document.getElementById('leaveProxyNew');
    if (proxyNew) proxyNew.addEventListener('click', startNewProxy);
    loadEngineerOptions();
    load();
    loadProxyReturned();

    // 代行申請（#1757）。対象者を指定して申請し、代行者は履歴に残る。
    // 再レビュー中2: 自分が代行した差戻し中の一覧から開くと、対象要員を固定した
    // まま内容を直し（PUT /api/leave/{id}/proxy）、再提出できる。
    let editingProxyLeaveId = null;
    let editingProxyEngineerId = null;
    // 再レビュー3回目低1: 修正保存（PUT）の待機中に別の申請を開くと、保存後に
    // 読み直したidでそちらが再提出されてしまう。処理中は再開・再提出・
    // 「新しく作る」等の関連ボタンを無効にし、完了・失敗で戻す。
    let proxyBusy = false;
    let proxyEditButtons = [];
    function setProxyBusy(busy) {
        proxyBusy = busy;
        [proxyField('leaveProxySubmit'), proxyField('leaveProxyNew')].concat(proxyEditButtons)
            .forEach(btn => { if (btn) btn.disabled = busy; });
    }

    function proxyField(id) { return document.getElementById(id); }
    function setProxyEditing(leaveId, engineerId) {
        editingProxyLeaveId = leaveId;
        editingProxyEngineerId = engineerId != null ? Number(engineerId) : null;
        const select = proxyField('leaveProxyEngineer');
        if (select) select.disabled = Boolean(leaveId);
        const newBtn = proxyField('leaveProxyNew');
        if (newBtn) newBtn.classList.toggle('d-none', !leaveId);
        const btn = proxyField('leaveProxySubmit');
        if (btn) btn.textContent = leaveId
            ? t('leave.proxy.editReturned', '直して再提出')
            : t('proxy.submit', '代行申請する');
    }
    function clearProxyInputs() {
        ['leaveProxyEngineer', 'leaveProxyStart', 'leaveProxyEnd',
            'leaveProxyStartTime', 'leaveProxyEndTime', 'leaveProxyReason'].forEach(id => {
            const el = proxyField(id);
            if (el) el.value = '';
        });
    }
    function startNewProxy() {
        if (proxyBusy) return;
        setProxyEditing(null, null);
        clearProxyInputs();
        loadProxyReturned();
    }
    function proxyBody(engineerId) {
        return {
            engineerId: Number(engineerId),
            leaveType: proxyField('leaveProxyType').value,
            startDate: proxyField('leaveProxyStart').value,
            endDate: proxyField('leaveProxyEnd').value || null,
            startTime: proxyField('leaveProxyStartTime').value || null,
            endTime: proxyField('leaveProxyEndTime').value || null,
            reason: proxyField('leaveProxyReason').value || null
        };
    }
    function submitProxy() {
        if (proxyBusy) return;
        // 低1: id・要員を最初に変数へ取り、保存後に読み直さない。
        const leaveId = editingProxyLeaveId;
        const editingEngineerId = editingProxyEngineerId;
        const engineerId = proxyField('leaveProxyEngineer').value;
        const startDate = proxyField('leaveProxyStart').value;
        if (!engineerId) {
            SES.toast.error(t('leave.selectEngineerRequired', '要員を選択してください'));
            return;
        }
        if (!startDate) {
            // 低1: 足りない項目（開始日）を伝える。
            SES.toast.error(t('error.leave.startDateRequired', '休暇の開始日を入力してください'));
            return;
        }
        // 開いている差戻しの要員と選択が食い違う状態では修正も再提出もしない。
        if (leaveId && String(engineerId) !== String(editingEngineerId)) {
            SES.toast.error(t('error.proxy.engineerMismatch',
                '対象要員が申請の要員と一致しません。要員を変える場合は「新しく作る」から始めてください'));
            return;
        }
        setProxyBusy(true);
        const headers = Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header());
        const request = leaveId
            ? fetch('/api/leave/' + encodeURIComponent(leaveId) + '/proxy', {
                method: 'PUT', headers: headers,
                body: JSON.stringify(proxyBody(editingEngineerId))
            }).then(read).then(() => fetch(
                '/api/leave/' + encodeURIComponent(leaveId) + '/proxy-resubmit',
                { method: 'POST', headers: headers, body: '{}' })).then(read)
            : fetch('/api/leave/proxy', {
                method: 'POST', headers: headers,
                body: JSON.stringify(proxyBody(engineerId))
            }).then(read);
        request.then(() => {
            clearError();
            SES.toast.success(t('proxy.success', '代行申請を受け付けました'));
            // 別の申請が開かれていたら、その入力・編集状態は消さない。
            if (leaveId && editingProxyLeaveId === leaveId) {
                setProxyEditing(null, null);
                clearProxyInputs();
            }
            load();
            loadProxyReturned();
        }).catch(showError).finally(() => { setProxyBusy(false); });
    }
    function loadProxyReturned() {
        const box = proxyField('leaveProxyReturned');
        if (!box) return;
        fetch('/api/leave/proxy/returned').then(read).then(data => {
            box.innerHTML = '';
            proxyEditButtons = [];
            (data.data || []).forEach(row => {
                const item = document.createElement('div');
                item.className = 'd-flex flex-wrap align-items-center gap-2 small mt-2';
                const label = document.createElement('span');
                label.textContent = (row.engineerName || row.engineerId || '-')
                    + ' / ' + leaveTypeLabel(row.leaveType)
                    + ' / ' + (row.startDate || '-')
                    + (row.endDate && row.endDate !== row.startDate ? '〜' + row.endDate : '')
                    + (row.reason ? ' / ' + row.reason : '')
                    + (row.approvalComment ? ' / ' + row.approvalComment : '');
                const edit = document.createElement('button');
                edit.type = 'button';
                edit.className = 'btn btn-sm btn-outline-success text-nowrap';
                edit.textContent = t('leave.proxy.editReturned', '直して再提出');
                // 低1: 処理中に作り直された一覧のボタンも無効のまま出す。
                edit.disabled = proxyBusy;
                proxyEditButtons.push(edit);
                edit.addEventListener('click', () => {
                    if (proxyBusy) return;
                    setProxyEditing(row.id, row.engineerId);
                    if (row.engineerId != null) proxyField('leaveProxyEngineer').value = String(row.engineerId);
                    proxyField('leaveProxyType').value = row.leaveType || '有給';
                    proxyField('leaveProxyStart').value = row.startDate || '';
                    proxyField('leaveProxyEnd').value = row.endDate || '';
                    proxyField('leaveProxyStartTime').value = row.startTime ? String(row.startTime).substring(0, 5) : '';
                    proxyField('leaveProxyEndTime').value = row.endTime ? String(row.endTime).substring(0, 5) : '';
                    proxyField('leaveProxyReason').value = row.reason || '';
                    SES.toast.success(t('leave.proxy.returnedResumed',
                        '差戻し中の休暇を再開しました。内容を直して再提出してください。'));
                });
                item.appendChild(label);
                item.appendChild(edit);
                box.appendChild(item);
            });
        }).catch(() => { /* 代行対象でない画面では一覧を出さないだけにする */ });
    }

    function loadEngineerOptions() {
        const selects = ['leaveBalanceEngineer', 'leaveGrantEngineer', 'leaveProxyEngineer']
            .map(id => document.getElementById(id)).filter(Boolean);
        if (!selects.length) return;
        // 中2: 休職中の要員も代行対象に選べるよう含める（残数・付与の候補も同じ一覧）。
        fetch('/api/engineers/options?includeOnLeave=true&includeInternal=true').then(read).then(data => {
            if (data.code !== 200) return;
            selects.forEach(sel => {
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
            });
            // 候補の読み込み前に差戻しを開いていた場合は固定した要員を戻す。
            if (editingProxyLeaveId && editingProxyEngineerId != null) {
                const proxySelect = proxyField('leaveProxyEngineer');
                if (proxySelect) {
                    proxySelect.value = String(editingProxyEngineerId);
                    proxySelect.disabled = true;
                }
            }
        }).catch(error => {
            console.error(error);
            showError(error);
        });
    }

    function load() {
        fetch(`/api/leave?month=${encodeURIComponent(month.value)}`).then(read).then(data => {
            if (data.code !== 200) return showError(data.message);
            clearError();
            render(data.data || []);
        }).catch(showError);
    }

    // 休暇の付与（#1065）。1日=480分で台帳へ登録し、残数を再表示する。
    function submitGrant() {
        const engineerId = document.getElementById('leaveGrantEngineer').value;
        const days = Number(document.getElementById('leaveGrantDays').value);
        const entryDate = document.getElementById('leaveGrantDate').value;
        if (!engineerId) {
            SES.toast.error(t('leave.selectEngineerRequired', '要員を選択してください'));
            return;
        }
        if (!days || days <= 0 || !entryDate) {
            SES.toast.error(t('leave.grant.invalid', '付与日数と付与日を入力してください'));
            return;
        }
        const btn = document.getElementById('leaveGrantSubmit');
        btn.disabled = true;
        fetch('/api/leave/ledger/grants', {
            method: 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify({
                engineerId: Number(engineerId),
                leaveType: document.getElementById('leaveGrantType').value,
                amountMinutes: Math.round(days * 480),
                entryDate: entryDate,
                remarks: document.getElementById('leaveGrantRemarks').value || null
            })
        }).then(read).then(() => {
            clearError();
            SES.toast.success(t('leave.grant.success', '休暇を付与しました'));
            document.getElementById('leaveBalanceEngineer').value = engineerId;
            loadBalance();
        }).catch(showError).finally(() => { btn.disabled = false; });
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
            const rows = (data.data || []).map(b => `<span class="badge bg-secondary me-2">${esc(leaveTypeLabel(b.leaveType))}: ${b.mode === 'internal' ? esc(formatBalance(b.balanceMinutes) + pendingText(b)) : t('leave.balanceExternal','外部参照')}</span>`).join('');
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

    // 残数は分で返るため、8時間=1日換算の日数と時間を併記する（#228。例: 8640分 → 18日（144.0h））
    function formatBalance(balanceMinutes) {
        const mins = Number(balanceMinutes != null ? balanceMinutes : 0);
        const days = String(Math.round((mins / 480) * 100) / 100);
        return t('leave.balance.format', [days, (mins / 60).toFixed(1)], '{0}日（{1}h）');
    }

    // 英語等の単位（Days / min）は数字との間に空白を入れる（#610。日本語の「日」「分」は詰める）。
    function formatWithUnit(value, unit) {
        return /^[A-Za-z]/.test(unit) ? `${value} ${unit}` : `${value}${unit}`;
    }

    // 休暇種別の内部値（日本語）を表示言語へ変換する。未知の値はそのまま表示する（#610）。
    function leaveTypeLabel(leaveType) {
        const keys = {
            '有給': 'leave.type.paid', '半休': 'leave.type.half', '時間休': 'leave.type.hourly',
            '代休': 'leave.type.substitute', '欠勤': 'leave.type.absence', '特別休暇': 'leave.type.special'
        };
        return leaveType && keys[leaveType] ? t(keys[leaveType], leaveType) : (leaveType || '');
    }

    // 承認状態の内部コードを表示言語へ変換する。未知の値はそのまま表示する。
    function approvalStatusLabel(status) {
        const keys = {
            requested: 'approval.status.requested', in_review: 'approval.status.inReview',
            returned: 'approval.status.returned', approved: 'approval.status.approved',
            rejected: 'approval.status.rejected', withdrawn: 'approval.status.withdrawn',
            conflict: 'approval.status.conflict'
        };
        return status && keys[status] ? t(keys[status], status) : (status || '—');

    }

    // #644: 申請中の分と、それを引いた利用可能分を残数に併記する。
    function pendingText(balance) {
        const pending = Number(balance.pendingMinutes || 0);
        if (pending <= 0) return '';
        const available = Number(balance.balanceMinutes || 0) - pending;
        return ' ' + t('leave.balance.pending', [formatBalance(pending), formatBalance(available)]);
    }

    // #646: 生きている取消申請がある承認済は「取消申請中」と出す。
    // #1707: 却下・差戻し・競合・取下げは休暇の保存状態が「申請中」のままのため、
    // 本人画面（leave-my.js）と同じく承認状態から導出して出す。
    function displayStatus(row) {
        if (row.status === '申請中') {
            if (row.approvalStatus === 'rejected') return '却下';
            if (row.approvalStatus === 'returned') return '差戻し';
            if (row.approvalStatus === 'conflict') return '競合';
            if (row.approvalStatus === 'withdrawn') return '取下げ';
        }
        return row.status === '承認済'
                && ['requested', 'in_review', 'returned', 'conflict'].includes(row.cancelApprovalStatus)
            ? t('leave.status.cancelRequested', '取消申請中') : row.status;
    }

    function leaveStatusBadge(status) {
        const map = {
            '申請中': ['status-info', 'leave.status.applied'],
            '承認済': ['status-success', 'leave.status.approved'],
            '差戻し': ['status-warning', 'leave.status.returned'],
            '取消済': ['status-secondary', 'leave.status.cancelled'],
            '取下げ': ['status-secondary', 'leave.status.withdrawn'],
            '却下': ['status-danger', 'leave.status.rejected'],
            '競合': ['status-danger', 'approval.status.conflict']
        };
        const entry = map[status];
        const cls = entry ? entry[0] : 'status-secondary';
        const label = entry ? t(entry[1], status) : (status || '-');
        return `<span class="status-badge ${cls} text-nowrap">${esc(label)}</span>`;
    }

    function render(rows) {
        if (!rows.length) {
            document.getElementById('leaveManagementBody').innerHTML =
                `<tr><td colspan="8" class="text-center text-muted py-4">${esc(t('leave.empty', '該当する休暇申請はありません'))}</td></tr>`;
            return;
        }
        document.getElementById('leaveManagementBody').innerHTML = rows.map(row => {
            const mins = Number(row.requestedMinutes != null ? row.requestedMinutes : 0);
            const minsText = `${(mins / 60).toFixed(1)}h <span class="text-muted small">(${formatWithUnit(mins.toLocaleString(), t('leave.minutesUnit', '分'))})</span>`;
            const highlighted = highlightLeaveId && String(row.id) === highlightLeaveId;
            return `<tr data-leave-id="${esc(row.id)}"${highlighted ? ' class="table-warning"' : ''}><td class="text-nowrap">${esc(row.engineerName || row.engineerId)}</td><td class="text-nowrap">${esc(leaveTypeLabel(row.leaveType))}</td><td class="text-nowrap">${esc(row.startDate)}</td><td class="text-nowrap">${esc(row.endDate || '—')}</td><td class="text-end text-nowrap">${minsText}</td><td class="text-nowrap">${leaveStatusBadge(displayStatus(row))}${row.attendanceConflict ? ' <span class="status-badge status-danger text-nowrap">' + esc(t('leave.attendanceConflict', '勤怠と競合')) + '</span>' : ''}</td><td class="text-nowrap">${esc(approvalStatusLabel(row.approvalStatus))}</td><td class="text-nowrap">${row.proxyUserId ? '<span class="status-badge status-warning text-nowrap">' + esc(t('proxy.badge', '代行')) + '</span> ' + esc(row.proxyUserName || row.proxyUserId) : '—'}</td></tr>`;
        }).join('');
        const highlightedRow = document.querySelector('#leaveManagementBody tr.table-warning');
        if (highlightedRow) highlightedRow.scrollIntoView({ behavior: 'smooth', block: 'center' });
    }

    function read(response) {
        return response.json().then(data => {
            if (!response.ok || data.code !== 200) {
                throw new Error(data.message || t('leave.error', '休暇の処理に失敗しました'));
            }
            return data;
        }, () => {
            // JSONでない応答（プロキシのエラー画面等）は汎用文言にする
            throw new Error(t('leave.error', '休暇の処理に失敗しました'));
        });
    }
    function t(key, ...args) { return (typeof SES !== 'undefined' && SES.i18n) ? SES.i18n.t(key, ...args) : (typeof args[args.length - 1] === 'string' ? args[args.length - 1] : key); }
    function esc(value) { return (typeof SES !== 'undefined' && SES.escapeHtml) ? SES.escapeHtml(String(value ?? '')) : String(value ?? ''); }
    function clearError() { document.getElementById('leaveError').classList.add('d-none'); }
    function showError(error) {
        const el = document.getElementById('leaveError');
        // read() が投げる Error にはサーバーの理由が入っているため、そのまま表示する（#227）
        const text = SES.errorText(error, t('leave.error', '休暇の処理に失敗しました'));
        el.textContent = text;
        el.classList.remove('d-none');
    }
})();
