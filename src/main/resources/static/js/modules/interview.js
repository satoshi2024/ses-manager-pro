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

    // 参加者は番号の手入力にせず、種別と氏名を選ぶ。
    const PARTICIPANT_TYPES = [
        {value: 'USER', label: 'interview.participantType.USER', url: '/api/autocomplete/assignable-users'},
        {value: 'ENGINEER', label: 'interview.participantType.ENGINEER', url: '/api/autocomplete/engineer-options'},
        {value: 'CANDIDATE', label: 'interview.participantType.CANDIDATE', url: '/api/autocomplete/candidate-options'},
        {value: 'CUSTOMER_CONTACT', label: 'interview.participantType.CUSTOMER_CONTACT', url: '/api/autocomplete/customer-contact-options'},
        {value: 'OTHER', label: 'interview.participantType.OTHER', url: null}
    ];
    const participantOptions = {};

    function loadParticipantOptions() {
        PARTICIPANT_TYPES.forEach(type => {
            if (!type.url) return;
            SES.api.get(type.url).then(rows => {
                participantOptions[type.value] = (rows || []).map(r => ({
                    id: r.id, name: r.name || r.realName || r.username || String(r.id)
                }));
                document.querySelectorAll('.iv-participant-row').forEach(fillPersonOptions);
            }).catch(() => { participantOptions[type.value] = []; });
        });
    }

    function fillPersonOptions(row) {
        const type = row.querySelector('.iv-participant-type').value;
        const select = row.querySelector('.iv-participant-person');
        const current = select.value;
        const currentLabel = select.dataset.currentLabel || '';
        select.innerHTML = '<option value=""></option>' + (participantOptions[type] || [])
            .map(o => `<option value="${o.id}">${SES.escapeHtml(o.name)}</option>`).join('');
        if (current && !(participantOptions[type] || []).some(o => String(o.id) === current)) {
            const option = document.createElement('option');
            option.value = current;
            option.textContent = currentLabel || current;
            select.appendChild(option);
        }
        select.value = current;
        const other = type === 'OTHER';
        select.classList.toggle('d-none', other);
        row.querySelector('.iv-participant-name').classList.toggle('d-none', !other);
        row.querySelector('.iv-participant-email').classList.toggle('d-none', !other);
    }

    function participantRow(p) {
        p = p || {};
        const row = document.createElement('div');
        row.className = 'row g-2 mb-2 iv-participant-row';
        const typeOptions = PARTICIPANT_TYPES.map(type =>
            `<option value="${type.value}"${type.value === p.participantType ? ' selected' : ''}>`
            + SES.escapeHtml(SES.i18n.t(type.label, type.value)) + '</option>').join('');
        row.innerHTML = `<div class="col-md-3"><select class="form-select bg-dark border-secondary text-light iv-participant-type">${typeOptions}</select></div>`
            + '<div class="col-md-5"><select class="form-select bg-dark border-secondary text-light iv-participant-person"></select>'
            + `<input class="form-control bg-dark border-secondary text-light iv-participant-name d-none" value="${SES.escapeHtml(p.participantType === 'OTHER' ? (p.displayName || '') : '')}"></div>`
            + `<div class="col-md-3"><input type="email" class="form-control bg-dark border-secondary text-light iv-participant-email d-none" value="${SES.escapeHtml(p.email || '')}"></div>`
            + '<div class="col-md-1"><button type="button" class="btn btn-sm btn-outline-danger iv-participant-remove">'
            + SES.escapeHtml(SES.i18n.t('common.delete', '削除')) + '</button></div>';
        const person = row.querySelector('.iv-participant-person');
        if (p.participantId != null) {
            person.dataset.currentLabel = p.displayName || '';
            const option = document.createElement('option');
            option.value = p.participantId;
            option.textContent = p.displayName || p.participantId;
            person.appendChild(option);
            person.value = p.participantId;
        }
        row.querySelector('.iv-participant-type').addEventListener('change', () => {
            person.value = '';
            person.dataset.currentLabel = '';
            fillPersonOptions(row);
        });
        row.querySelector('.iv-participant-remove')
            .addEventListener('click', () => row.remove());
        fillPersonOptions(row);
        return row;
    }

    function renderParticipants(participants) {
        const container = document.getElementById('iv-participants');
        container.innerHTML = '';
        (participants || []).forEach(p => container.appendChild(participantRow(p)));
    }

    function parseParticipants() {
        return Array.from(document.querySelectorAll('.iv-participant-row')).map(row => {
            const type = row.querySelector('.iv-participant-type').value;
            if (type === 'OTHER') {
                return {
                    participantType: 'OTHER', participantId: null,
                    displayName: row.querySelector('.iv-participant-name').value.trim(),
                    email: row.querySelector('.iv-participant-email').value.trim() || null
                };
            }
            return {
                participantType: type,
                participantId: Number(row.querySelector('.iv-participant-person').value) || null,
                displayName: null, email: null
            };
        }).filter(p => p.participantType === 'OTHER' ? p.displayName : p.participantId);
    }

    function payload() {
        const value = id => document.getElementById(id).value || null;
        return {
            subjectType: value('iv-subject-type'),
            subjectId: Number(value('iv-subject-id')) || null,
            kind: value('iv-kind'),
            roundNo: current && current.roundNo ? current.roundNo : 1,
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
        renderParticipants(r.participants || []);
        document.getElementById('interview-detail-actions').classList.remove('d-none');
        showWarnings(r.warnings);
        loadSlots();
    }

    // 新規登録では前の面談の入力（参加者・社内メモ等）を残さない
    function resetForm() {
        current = null;
        const set = (id, v) => { document.getElementById(id).value = v; };
        set('iv-subject-type', 'PROPOSAL'); set('iv-subject-id', '');
        set('iv-kind', 'CLIENT_MEETING'); set('iv-contract-form', 'UNDECIDED');
        document.getElementById('iv-worker-requested').checked = false;
        set('iv-worker-requested-date', ''); set('iv-start', ''); set('iv-end', '');
        set('iv-location-type', 'ONSITE'); set('iv-location', ''); set('iv-meeting-url', '');
        renderParticipants([]); set('iv-internal-memo', ''); set('iv-slot-start', '');
        document.getElementById('iv-mail-show-name').checked = false;
        document.getElementById('interview-slots').innerHTML = '';
        const preview = document.getElementById('interview-mail-preview');
        preview.textContent = '';
        preview.classList.add('d-none');
        showWarnings([]);
        document.getElementById('interview-detail-actions').classList.add('d-none');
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
        loadParticipantOptions();
        renderParticipants([]);
        document.getElementById('btn-add-participant').addEventListener('click', () => {
            document.getElementById('iv-participants').appendChild(participantRow(null));
        });
        document.getElementById('btn-new-interview').addEventListener('click', () => {
            resetForm();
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

    // 現在の段階が目標より前のときだけ確認して進める（後ろへ戻さない）。失敗は画面に出す。
    function maybeAdvanceStage(r) {
        const proposalStages = ['書類選考中', '一次面接', '二次面接', '結果待ち', '成約'];
        const candidateStages = ['応募受付', '書類選考', '一次面談', '最終面談', '内定', '入社'];
        if (r.subjectType === 'PROPOSAL' && r.kind === 'CLIENT_MEETING') {
            SES.api.get(`/api/proposals/${r.subjectId}/detail`).then(p => {
                const proposalIndex = proposalStages.indexOf(p.status);
                if (proposalIndex >= 0 && proposalIndex < proposalStages.indexOf('一次面接')
                        && confirm(SES.i18n.t('interview.stagePrompt', '段階も進めますか？'))) {
                    return SES.api.put(`/api/proposals/${r.subjectId}/status`, { status: '一次面接' });
                }
            }).catch(e => alert(e.message || e));
        }
        if (r.subjectType === 'CANDIDATE' && r.kind === 'RECRUIT_INTERVIEW') {
            SES.api.get(`/api/candidates/${r.subjectId}`).then(c => {
                const candidateIndex = candidateStages.indexOf(c.currentStage);
                if (candidateIndex >= 0 && candidateIndex < candidateStages.indexOf('一次面談')
                        && confirm(SES.i18n.t('interview.stagePrompt', '段階も進めますか？'))) {
                    return SES.api.post(`/api/candidates/${r.subjectId}/activities`,
                        { stage: '一次面談', reason: null, remarks: null });
                }
            }).catch(e => alert(e.message || e));
        }
    }
})();
