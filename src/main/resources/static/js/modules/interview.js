// 面談の予定（#1254/#1255）
(function () {
    let range = 'upcoming';
    let current = null;

    function fmt(value) {
        return value ? String(value).replace('T', ' ').substring(0, 16) : '—';
    }

    function rangeParams() {
        const now = new Date();
        const startOfDay = new Date(now.getFullYear(), now.getMonth(), now.getDate());
        const iso = d => { const p = n => String(n).padStart(2, '0'); return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`; };
        if (range === 'today') {
            const end = new Date(startOfDay); end.setDate(end.getDate() + 1);
            return { from: iso(startOfDay), to: iso(end) };
        }
        if (range === 'week') {
            const end = new Date(startOfDay); end.setDate(end.getDate() + 7);
            return { from: iso(startOfDay), to: iso(end) };
        }
        if (range === 'past') return { to: iso(now) };
        return { from: iso(startOfDay) };
    }

    function load() {
        const params = Object.assign({ current: 1, size: 50 }, rangeParams());
        SES.api.get('/api/interviews', params).then(page => render(page.records || []))
            .catch(e => console.error(e));
    }

    function render(rows) {
        const body = document.getElementById('interview-body');
        if (!rows.length) {
            body.innerHTML = '<tr><td colspan="6" class="text-center py-4 text-muted">—</td></tr>';
            return;
        }
        body.innerHTML = rows.map(r => `<tr>
            <td class="text-nowrap">${SES.escapeHtml(fmt(r.startAt))}</td>
            <td class="text-nowrap">${SES.escapeHtml(SES.i18n.t('interview.kind.' + r.kind, r.kind))}</td>
            <td>${SES.escapeHtml((r.participants || []).map(p => p.displayName).join('、'))}</td>
            <td>${SES.escapeHtml(r.locationText || r.meetingUrl || '')}</td>
            <td class="text-nowrap">${SES.escapeHtml(SES.i18n.t('interview.status.' + r.status, r.status))}</td>
            <td class="text-end text-nowrap"><button type="button" class="btn btn-sm btn-outline-primary" data-open="${r.id}">${SES.escapeHtml(SES.i18n.t('common.detail', '詳細'))}</button></td>
        </tr>`).join('');
        body.querySelectorAll('[data-open]').forEach(btn =>
            btn.addEventListener('click', () => openDetail(Number(btn.dataset.open))));
    }

    function parseParticipants() {
        const text = document.getElementById('iv-participants').value.trim();
        if (!text) return [];
        return text.split(/\n|,/).map(line => line.trim()).filter(Boolean).map(line => {
            const parts = line.split(':');
            if (parts[0] === 'OTHER') {
                return { participantType: 'OTHER', participantId: null, displayName: parts[1] || '', email: parts[2] || null };
            }
            return { participantType: parts[0], participantId: Number(parts[1]) || null, displayName: null, email: null };
        });
    }

    function payload() {
        const value = id => document.getElementById(id).value || null;
        return {
            subjectType: value('iv-subject-type'),
            subjectId: Number(value('iv-subject-id')) || null,
            kind: value('iv-kind'),
            roundNo: 1,
            expectedContractForm: value('iv-contract-form'),
            workerRequested: document.getElementById('iv-worker-requested').checked,
            workerRequestedDate: value('iv-worker-requested-date'),
            startAt: value('iv-start'),
            endAt: value('iv-end'),
            locationType: value('iv-location-type'),
            locationText: value('iv-location'),
            meetingUrl: value('iv-meeting-url'),
            organizerUserId: null,
            internalMemo: value('iv-internal-memo'),
            resultMemo: current ? current.resultMemo : null,
            version: current ? current.version : null,
            participants: parseParticipants()
        };
    }

    function showWarnings(warnings) {
        const box = document.getElementById('interview-warnings');
        if (warnings && warnings.length) {
            box.textContent = warnings.map(w => SES.i18n.t(w, w)).join('\n');
            box.classList.remove('d-none');
        } else {
            box.classList.add('d-none');
        }
    }

    function fill(r) {
        current = r;
        const set = (id, v) => { document.getElementById(id).value = v == null ? '' : v; };
        set('iv-subject-type', r.subjectType); set('iv-subject-id', r.subjectId);
        set('iv-kind', r.kind); set('iv-contract-form', r.expectedContractForm || 'UNDECIDED');
        document.getElementById('iv-worker-requested').checked = !!r.workerRequested;
        set('iv-worker-requested-date', r.workerRequestedDate);
        set('iv-start', r.startAt ? String(r.startAt).substring(0, 16) : '');
        set('iv-end', r.endAt ? String(r.endAt).substring(0, 16) : '');
        set('iv-location-type', r.locationType); set('iv-location', r.locationText);
        set('iv-meeting-url', r.meetingUrl); set('iv-internal-memo', r.internalMemo);
        set('iv-participants', (r.participants || []).map(p =>
            p.participantType === 'OTHER' ? `OTHER:${p.displayName}:${p.email || ''}` : `${p.participantType}:${p.participantId}`).join('\n'));
        document.getElementById('interview-detail-actions').classList.remove('d-none');
        showWarnings(r.warnings);
        loadSlots();
    }

    function openDetail(id) {
        SES.api.get('/api/interviews/' + id).then(r => {
            fill(r);
            bootstrap.Modal.getOrCreateInstance(document.getElementById('interviewModal')).show();
        }).catch(e => alert(e.message || e));
    }

    function loadSlots() {
        if (!current) return;
        SES.api.get(`/api/interviews/${current.id}/slots`).then(slots => {
            document.getElementById('interview-slots').innerHTML = (slots || []).map(s =>
                `<div class="d-flex flex-wrap gap-2 align-items-center mb-1">
                    <span>${SES.escapeHtml(fmt(s.startAt))}〜${SES.escapeHtml(fmt(s.endAt).substring(11))}</span>
                    <span class="badge bg-secondary">${SES.escapeHtml(s.status)}</span>
                    ${s.busy ? `<span class="badge bg-warning text-dark">${SES.escapeHtml(SES.i18n.t('interview.slotBusy', '予定あり'))}</span>` : ''}
                    ${s.busyReason === 'UNKNOWN' ? `<span class="badge bg-secondary">${SES.escapeHtml(SES.i18n.t('interview.slotUnknown', '確認できない'))}</span>` : ''}
                    ${s.status === 'CANDIDATE' ? `<button type="button" class="btn btn-sm btn-outline-success" data-slot="${s.id}">${SES.escapeHtml(SES.i18n.t('interview.confirm', '確定'))}</button>` : ''}
                </div>`).join('') || '—';
            document.querySelectorAll('[data-slot]').forEach(btn =>
                btn.addEventListener('click', () =>
                    SES.api.post(`/api/interviews/${current.id}/slots/${btn.dataset.slot}/confirm`,
                        { version: current.version }).then(r => { fill(r); load(); })));
        });
    }

    document.addEventListener('DOMContentLoaded', () => {
        const params = new URLSearchParams(window.location.search);
        document.querySelectorAll('#interview-range [data-range]').forEach(btn =>
            btn.addEventListener('click', () => {
                range = btn.dataset.range;
                document.querySelectorAll('#interview-range [data-range]')
                    .forEach(b => b.classList.toggle('active', b === btn));
                load();
            }));
        document.getElementById('btn-new-interview').addEventListener('click', () => {
            current = null;
            document.getElementById('interview-detail-actions').classList.add('d-none');
            if (params.get('subjectType')) document.getElementById('iv-subject-type').value = params.get('subjectType');
            if (params.get('subjectId')) document.getElementById('iv-subject-id').value = params.get('subjectId');
            bootstrap.Modal.getOrCreateInstance(document.getElementById('interviewModal')).show();
        });
        // 提案/候補者画面からの遷移では登録モーダルをすぐ開く
        if (params.get('subjectType') && params.get('subjectId')) {
            document.getElementById('btn-new-interview').click();
        }
        document.getElementById('btn-save-interview').addEventListener('click', () => {
            const body = payload();
            const request = current
                ? SES.api.put('/api/interviews/' + current.id, body)
                : SES.api.post('/api/interviews', body);
            const wasNew = !current;
            request.then(r => {
                fill(r); load();
                // 段階は自動で変えない。新規登録時のみ確認し、押したときだけ既存APIで進める。
                if (wasNew) maybeAdvanceStage(r);
            }).catch(e => alert(e.message || e));
        });
        document.querySelectorAll('#interview-detail-actions [data-action]').forEach(btn =>
            btn.addEventListener('click', () => {
                if (!current) return;
                const action = btn.dataset.action;
                const body = action === 'reschedule'
                    ? { startAt: document.getElementById('iv-start').value,
                        endAt: document.getElementById('iv-end').value || null, version: current.version }
                    : { version: current.version, resultMemo: current.resultMemo };
                SES.api.post(`/api/interviews/${current.id}/${action}`, body)
                    .then(r => { fill(r); load(); }).catch(e => alert(e.message || e));
            }));
        document.getElementById('btn-add-slot').addEventListener('click', () => {
            const start = document.getElementById('iv-slot-start').value;
            if (!current || !start) return;
            SES.api.post(`/api/interviews/${current.id}/slots`, { slots: [{ startAt: start, endAt: null }] })
                .then(loadSlots).catch(e => alert(e.message || e));
        });
        document.getElementById('btn-copy-slots').addEventListener('click', () => {
            if (!current) return;
            SES.api.get(`/api/interviews/${current.id}/slots/copy-text`, { language: 'ja' })
                .then(r => navigator.clipboard && navigator.clipboard.writeText(r.text));
        });
        const mailBody = kind => ({
            mailKind: kind, participantIds: null,
            showEngineerName: document.getElementById('iv-mail-show-name').checked,
            subject: null, body: null
        });
        document.getElementById('btn-mail-preview').addEventListener('click', () => {
            if (!current) return;
            SES.api.post(`/api/interviews/${current.id}/mail-preview`, mailBody(document.getElementById('iv-mail-kind').value)).then(r => {
                const box = document.getElementById('interview-mail-preview');
                box.textContent = r.subject + '\n\n' + r.body + '\n\n' + (r.recipients || []).join(', ');
                box.style.whiteSpace = 'pre-wrap';
                box.classList.remove('d-none');
            }).catch(e => alert(e.message || e));
        });
        document.getElementById('btn-mail-send').addEventListener('click', () => {
            if (!current) return;
            SES.api.post(`/api/interviews/${current.id}/mail`, mailBody(document.getElementById('iv-mail-kind').value))
                .then(() => alert(SES.i18n.t('interview.mailSend', '送信する')))
                .catch(e => alert(e.message || e));
        });
        load();
    });

    function maybeAdvanceStage(r) {
        if (r.subjectType === 'PROPOSAL' && r.kind === 'CLIENT_MEETING'
                && confirm(SES.i18n.t('interview.stagePrompt', '段階も進めますか？'))) {
            SES.api.put(`/api/proposals/${r.subjectId}/status`, { status: '一次面接' }).catch(() => {});
        }
        if (r.subjectType === 'CANDIDATE' && r.kind === 'RECRUIT_INTERVIEW'
                && confirm(SES.i18n.t('interview.stagePrompt', '段階も進めますか？'))) {
            SES.api.post(`/api/candidates/${r.subjectId}/activities`,
                { stage: '一次面談', reason: null, remarks: null }).catch(() => {});
        }
    }
})();
