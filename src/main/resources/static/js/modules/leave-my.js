// 休暇申請本人画面（attendance-leave-overtime-compliance / T071）
(() => {
    const form = document.getElementById('leaveApplyForm');
    if (!form) return;
    let focusDone = false;
    let loadSeq = 0;
    form.addEventListener('submit', applyLeave);
    document.getElementById('leaveBody').addEventListener('click', event => {
        const button = event.target.closest('[data-action="cancel"]');
        if (button) {
            Swal.fire({
                title: t('leave.cancel', '取消申請'),
                input: 'text',
                inputLabel: t('leave.cancelPrompt', '取消理由を入力してください'),
                inputAttributes: { maxlength: 500 },
                showCancelButton: true,
                confirmButtonText: t('common.ok', 'OK'),
                cancelButtonText: t('common.cancel', 'キャンセル'),
                inputValidator: value => !value || !value.trim()
                    ? t('leave.cancelPrompt', '取消理由を入力してください') : undefined
            }).then(result => {
                if (!result.isConfirmed) return;
                fetch(`/api/my/leave/${encodeURIComponent(button.dataset.id)}/cancel`, {
                    method: 'POST', headers: Object.assign({'Content-Type': 'application/json'}, SES.csrf.header()),
                    body: JSON.stringify({ reason: result.value.trim() })
                }).then(read).then(data => handle(data, t('leave.done.cancelRequested', '取消を申請しました'))).catch(showSubmitError);
            });
            return;
        }
        const withdraw = event.target.closest('[data-action="withdraw"]');
        if (withdraw) {
            Swal.fire({
                title: t('leave.withdraw', '取下げ'),
                text: t('leave.withdrawConfirm', 'この休暇申請を取り下げますか？'),
                icon: 'question',
                showCancelButton: true,
                confirmButtonText: t('common.ok', 'OK'),
                cancelButtonText: t('common.cancel', 'キャンセル')
            }).then(result => {
                if (!result.isConfirmed) return;
                fetch(`/api/my/leave/${encodeURIComponent(withdraw.dataset.id)}/withdraw`, {
                    method: 'POST', headers: Object.assign({'Content-Type': 'application/json'}, SES.csrf.header()),
                    body: JSON.stringify({})
                }).then(read).then(data => handle(data, t('leave.done.withdrawn', '休暇申請を取り下げました'))).catch(showSubmitError);
            });
            return;
        }
        const resubmit = event.target.closest('[data-action="resubmit"]');
        if (resubmit) {
            fetch(`/api/my/leave/${encodeURIComponent(resubmit.dataset.id)}/resubmit`, {
                method: 'POST', headers: SES.csrf.header()
            }).then(read).then(data => handle(data, t('leave.done.resubmitted', '休暇を再提出しました'))).catch(showSubmitError);
        }
    });
    load();
    loadBalance();

    function loadBalance() {
        fetch('/api/my/leave/balance').then(read).then(data => {
            const el = document.getElementById('leaveBalance');
            if (!el) return;
            if (data.code !== 200) { el.textContent = ''; return; }
            const rows = (data.data || []).map(b => `<span class="badge bg-secondary me-2 text-wrap text-start">${esc(leaveTypeLabel(b.leaveType))}: ${b.mode === 'internal' ? esc(formatBalance(b.balanceMinutes) + pendingText(b)) : esc(t('leave.balanceExternal', '外部参照'))}</span>`).join('');
            el.innerHTML = `<span class="text-muted small me-2">${esc(t('leave.balance', '残数照会'))}</span>` + rows;
        }).catch(() => { /* 残数が取れなくても申請一覧は表示する */ });
    }

    function formatBalance(balanceMinutes) {
        const mins = Number(balanceMinutes != null ? balanceMinutes : 0);
        const days = String(Math.round((mins / 480) * 100) / 100);
        return t('leave.balance.format', [days, (mins / 60).toFixed(1)], '{0}日（{1}h）');
    }

    // #644: 申請中の分と、それを引いた利用可能分を残数に併記する。
    function pendingText(balance) {
        const pending = Number(balance.pendingMinutes || 0);
        if (pending <= 0) return '';
        return ' ' + t('leave.balance.pending',
            [formatBalance(pending), formatBalance(Number(balance.balanceMinutes || 0) - pending)]);
    }

    function formatMinutes(minutes) {
        const mins = Number(minutes != null ? minutes : 0);
        return `${(mins / 60).toFixed(1)}h (${mins}${t('leave.minutesUnit', '分')})`;
    }

    function leaveTypeLabel(leaveType) {
        const keys = {
            '有給': 'leave.type.paid', '半休': 'leave.type.half', '時間休': 'leave.type.hourly',
            '代休': 'leave.type.substitute', '欠勤': 'leave.type.absence', '特別休暇': 'leave.type.special'
        };
        return leaveType && keys[leaveType] ? t(keys[leaveType], leaveType) : (leaveType || '');
    }

    function load() {
        const seq = ++loadSeq;
        fetch('/api/my/leave', { cache: 'no-store' }).then(read).then(data => {
            if (seq !== loadSeq) return;
            if (data.code !== 200) return showError(data.message);
            const rows = data.data || [];
            render(rows);
            // 通知から開いた時（?openId=）は対象の行を示す（#991）。
            if (!focusDone && new URLSearchParams(window.location.search).has('openId')) {
                focusDone = true;
                const index = rows.findIndex(row => String(row.id) === SES.focusTarget.id('openId'));
                SES.focusTarget.row(index < 0 ? null : document.querySelectorAll('#leaveBody tr')[index]);
            }
        }).catch(showError);
    }

    function render(rows) {
        const state = document.getElementById('leaveState');
        state.textContent = `${t('leave.my.title', '休暇申請')}: ${t('leave.count', [rows.length])}`;
        if (rows.length === 0) {
            document.getElementById('leaveBody').innerHTML =
                `<tr><td colspan="8" class="text-center text-muted py-3">${esc(t('leave.empty', '該当する休暇申請はありません'))}</td></tr>`;
            return;
        }
        document.getElementById('leaveBody').innerHTML = rows.map(row => {
            const status = approvalLabel(row);
            const actions = [];
            if (row.status === '承認済' && row.approvalStatus !== 'rejected' && row.approvalStatus !== 'withdrawn'
                    && !cancelRequested(row)) {
                actions.push(`<button type="button" class="btn btn-sm btn-outline-danger text-nowrap" data-action="cancel" data-id="${esc(row.id)}">${esc(t('leave.cancel','取消申請'))}</button>`);
            }
            if ((row.status === '申請中' || row.status === '差戻し')
                    && row.approvalStatus !== 'rejected' && row.approvalStatus !== 'withdrawn'
                    && row.approvalStatus !== 'approved' && row.approvalStatus !== 'conflict') {
                actions.push(`<button type="button" class="btn btn-sm btn-outline-secondary text-nowrap" data-action="withdraw" data-id="${esc(row.id)}">${esc(t('leave.withdraw','取下げ'))}</button>`);
            }
            if (row.approvalStatus === 'returned' && row.status !== '承認済' && row.status !== '取消済') {
                actions.push(`<button type="button" class="btn btn-sm btn-outline-primary text-nowrap" data-action="resubmit" data-id="${esc(row.id)}">${esc(t('leave.resubmit','再提出'))}</button>`);
            }
            return `<tr><td class="text-nowrap">${esc(leaveTypeLabel(row.leaveType))}</td><td class="text-nowrap">${esc(row.startDate)}</td><td class="text-nowrap">${esc(row.endDate || '')}</td><td class="text-nowrap">${esc(row.startTime || '')}${row.startTime ? '〜' + esc(row.endTime || '') : ''}</td><td class="text-nowrap">${esc(formatMinutes(row.requestedMinutes))}</td><td style="min-width: 10rem;">${esc(row.reason || '')}</td><td><span class="text-nowrap">${esc(status)}</span>${row.attendanceConflict ? ' <span class="status-badge status-danger text-nowrap">' + esc(t('leave.attendanceConflict', '勤怠と競合')) + '</span>' : ''}${approvalCommentHtml(row)}</td><td class="text-nowrap">${actions.join(' ')}</td></tr>`;
        }).join('');
    }

    // #646: 生きている取消申請がある間は「取消申請中」と出し、取消申請ボタンを出さない。
    function cancelRequested(row) {
        return ['requested', 'in_review', 'returned', 'conflict'].includes(row.cancelApprovalStatus);
    }

    // #734: 却下・差戻しの理由を本人画面で読めるようにする（承認画面は要員が開けない）。
    function approvalCommentHtml(row) {
        const comment = row.approvalComment || row.cancelApprovalComment;
        if (!comment) return '';
        return `<div class="small text-muted mt-1">${esc(t('leave.approvalComment', '却下・差戻しの理由'))}: ${esc(comment)}</div>`;
    }

    function approvalLabel(row) {
        if (row.status === '承認済' && cancelRequested(row)) return t('leave.status.cancelRequested', '取消申請中');
        if (row.status === '承認済') return t('leave.status.approved', '承認済');
        if (row.status === '取消済') return t('leave.status.cancelled', '取消済');
        if (row.approvalStatus === 'rejected') return t('leave.status.rejected', '却下');
        if (row.approvalStatus === 'withdrawn') return t('leave.status.withdrawn', '取下げ');
        if (row.approvalStatus === 'returned' || row.status === '差戻し') return t('leave.status.returned', '差戻し');
        if (row.approvalStatus === 'conflict') return t('approval.status.conflict', '競合');
        return t('leave.status.applied', '申請中');
    }

    function applyLeave(event) {
        event.preventDefault();
        const body = {
            leaveType: value('leaveType'),
            startDate: value('leaveStartDate'),
            endDate: value('leaveEndDate') || value('leaveStartDate') || null,
            startTime: value('leaveStartTime') || null,
            endTime: value('leaveEndTime') || null,
            reason: value('leaveReason') || null
        };
        // 送る前に分かる誤りは、その場で理由を示す（#1839）
        if (!body.startDate) return showError(t('error.leave.startDateRequired', '休暇の開始日を入力してください'));
        if (body.endDate < body.startDate) return showError(t('error.leave.endBeforeStart', '開始日は終了日以前を指定してください'));
        // 過ぎた日の休暇も事後の申請として出せるため、止めずに確かめる
        SES.pastDate.confirm([{ label: t('leave.dateFrom', '開始日'), value: body.startDate }], () => sendLeave(body));
    }

    let applying = false;
    function sendLeave(body) {
        if (applying) return;
        applying = true;
        fetch('/api/my/leave', { method: 'POST', headers: Object.assign({'Content-Type': 'application/json'}, SES.csrf.header()), body: JSON.stringify(body) })
            .then(read).then(data => handle(data, t('leave.done.applied', '休暇を申請しました'))).catch(showSubmitError)
            .finally(() => { applying = false; });
    }

    function handle(data, doneMessage) {
        if (data.code !== 200) return showError(data.message);
        clearError();
        form.reset();
        if (doneMessage) SES.toast.success(doneMessage);
        load();
        loadBalance();
    }
    function read(response) { return response.json(); }
    function value(id) { return document.getElementById(id).value; }
    function t(key, ...args) { return SES.i18n.t(key, ...args); }
    function esc(value) { return SES.escapeHtml(String(value ?? '')); }
    function clearError() { document.getElementById('leaveError').classList.add('d-none'); }
    // 申請等の通信失敗は、応答が失われただけでも起きるため未送信とは断定せず、
    // 送信できたか確認できないことと一覧での確認を画面の言語で知らせる（#1673）。
    function showSubmitError(error) {
        showError(error, t('leave.networkError',
            '通信できませんでした。送信できたか確認できません。一覧を確認してください。'));
    }
    function showError(error, networkMessage) {
        const el = document.getElementById('leaveError');
        const message = SES.errorText(error, t('leave.error', '休暇の処理に失敗しました'), networkMessage);
        // #1192: 未紐付けは共通案内（入力無効化付き）だけにし、短い文言を重ねない。
        if (SES.myNotLinked.isMessage(message)) { SES.myNotLinked.show(); el.classList.add('d-none'); return; }
        el.textContent = message;
        el.classList.remove('d-none');
        // 入力欄は一覧の下にあり、上の枠だけでは気づけない（#1839）
        SES.toast.error(message);
        if (el.scrollIntoView) el.scrollIntoView({ block: 'nearest' });
    }
})();
