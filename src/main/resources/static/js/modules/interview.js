// 面談の予定（#1254/#1255）
(function () {
    let range = 'upcoming';
    let current = null;
    let page = 1;
    const PAGE_SIZE = 20;
    // 一覧から開いた対象は、候補の読み込みより先に選ぶ値が決まる。
    let subjectSelection = { id: '', name: '' };

    const esc = v => SES.escapeHtml(v == null ? '' : String(v));
    const t = (key, fallback) => SES.i18n.t(key, fallback);
    const byId = id => document.getElementById(id);
    // SES.api が失敗をトーストで出すので、ここでは記録だけする。
    const report = e => console.error(e);
    const localIso = d => { const p = n => String(n).padStart(2, '0'); return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`; };

    function fmt(value) {
        return value ? String(value).replace('T', ' ').substring(0, 16) : '—';
    }

    function rangeParams() {
        const now = new Date();
        const startOfDay = new Date(now.getFullYear(), now.getMonth(), now.getDate());
        const iso = localIso;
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

    function filterParams() {
        const params = {};
        const add = (key, id) => { if (byId(id).value) params[key] = byId(id).value; };
        add('subjectType', 'iv-filter-subject-type');
        add('kind', 'iv-filter-kind');
        add('status', 'iv-filter-status');
        add('subjectName', 'iv-filter-subject-name');
        add('organizerUserId', 'iv-filter-organizer');
        if (pendingOrganizer) params.organizerUserId = pendingOrganizer;
        const from = byId('iv-filter-from').value;
        const to = byId('iv-filter-to').value;
        // 期間を指定したときは、上のボタンより指定した期間を使う。
        if (!from && !to) return Object.assign(params, rangeParams());
        if (from) params.from = from + 'T00:00:00';
        if (to) params.to = to + 'T23:59:59';
        return params;
    }

    // 検索条件をURLに残し、再読込や「戻る」で消えないようにする（#1820）。
    // 対象の名前は個人情報なので、URL（履歴・アクセスログ）には載せない。
    const URL_FILTERS = { subjectType: 'iv-filter-subject-type', kind: 'iv-filter-kind', status: 'iv-filter-status',
        organizer: 'iv-filter-organizer', from: 'iv-filter-from', to: 'iv-filter-to' };
    let pendingOrganizer = '';

    function saveFiltersToUrl() {
        const params = new URLSearchParams(window.location.search);
        const put = (key, value) => value ? params.set(key, value) : params.delete(key);
        Object.keys(URL_FILTERS).forEach(key => put('f.' + key, byId(URL_FILTERS[key]).value
            || (key === 'organizer' ? pendingOrganizer : '')));
        put('f.range', range === 'upcoming' ? '' : range);
        const query = params.toString();
        window.history.replaceState(window.history.state, '', window.location.pathname + (query ? '?' + query : ''));
    }

    function restoreFiltersFromUrl(params) {
        Object.keys(URL_FILTERS).forEach(key => {
            const value = params.get('f.' + key);
            if (!value) return;
            if (key === 'organizer') pendingOrganizer = /^\d+$/.test(value) ? value : '';
            else byId(URL_FILTERS[key]).value = value;
        });
        const button = Array.from(document.querySelectorAll('#interview-range [data-range]'))
            .find(b => b.dataset.range === params.get('f.range'));
        if (button) selectRange(button);
    }

    function selectRange(button) {
        range = button.dataset.range;
        document.querySelectorAll('#interview-range [data-range]')
            .forEach(b => b.classList.toggle('active', b === button));
    }

    /** 利用者の検索。期間が逆なら、0件と見せずに理由を出す。 */
    function search() {
        const from = byId('iv-filter-from').value;
        const to = byId('iv-filter-to').value;
        if (from && to && to < from) { Toast.error(t('validation.dateRange')); return; }
        page = 1;
        saveFiltersToUrl();
        load();
    }

    function load() {
        const params = Object.assign({ current: page, size: PAGE_SIZE }, filterParams());
        SES.api.get('/api/interviews', params).then(result => {
            render(result.records || []);
            renderPager(result.total || 0);
        }).catch(e => {
            byId('interview-body').innerHTML = '<tr><td colspan="8" class="text-center py-4 text-danger">'
                + esc(t('interview.loadFailed')) + '</td></tr>';
            byId('interview-pagination').innerHTML = '';
            report(e);
        });
    }

    function renderPager(total) {
        const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));
        const box = byId('interview-pagination');
        box.innerHTML = `<span>${esc(t('interview.total'))}: ${Number(total)}</span>
            <span class="d-flex gap-2 align-items-center">
                <button type="button" class="btn btn-sm btn-outline-secondary" data-page="${page - 1}"${page <= 1 ? ' disabled' : ''}>${esc(t('interview.prevPage'))}</button>
                <span>${page} / ${pages}</span>
                <button type="button" class="btn btn-sm btn-outline-secondary" data-page="${page + 1}"${page >= pages ? ' disabled' : ''}>${esc(t('interview.nextPage'))}</button>
            </span>`;
        box.querySelectorAll('[data-page]').forEach(btn =>
            btn.addEventListener('click', () => { page = Number(btn.dataset.page); load(); }));
    }

    // 退社済みの印（#1510）。サーバーが、退職日より後の面談にだけ退職日を返す。
    function resignedBadge(resignedAt) {
        return resignedAt ? ' <span class="badge bg-secondary">'
            + esc(t('engineer.resigned.badge', [resignedAt])) + '</span>' : '';
    }

    function render(rows) {
        const body = document.getElementById('interview-body');
        if (!rows.length) {
            body.innerHTML = '<tr><td colspan="8" class="text-center py-4 text-muted">'
                + esc(t('interview.empty')) + '</td></tr>';
            return;
        }
        body.innerHTML = rows.map(r => `<tr>
            <td class="text-nowrap">${SES.escapeHtml(fmt(r.startAt))}</td>
            <td class="text-nowrap">${SES.escapeHtml(SES.i18n.t('interview.kind.' + r.kind, r.kind))}</td>
            <td>${esc(r.subjectName)}${resignedBadge(r.subjectResignedAt)}<div class="text-muted">${esc(t('interview.subjectType.' + r.subjectType, r.subjectType))}</div></td>
            <td>${(r.participants || []).map(p => esc(p.displayName) + resignedBadge(p.resignedAt)).join('、')}</td>
            <td>${esc(r.organizerName || '')}</td>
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
    // 候補者を見られない人（マネージャー等）には候補者の選択肢が403で返る（#1435）。
    // 画面を開いただけで403を出さないよう、候補者メニューを持たない人では
    // 読みに行かず、その種別は新しい行の選択肢から外す（#1467）。
    // 判定はサーバーが画面へ出した目印（allowedMenus の candidate）で行う。
    const canViewCandidates =
        document.getElementById('interviewRoot')?.dataset.canViewCandidates === 'true';
    const unavailableParticipantTypes = new Set(canViewCandidates ? [] : ['CANDIDATE']);

    function loadParticipantOptions() {
        PARTICIPANT_TYPES.forEach(type => {
            if (!type.url || unavailableParticipantTypes.has(type.value)) return;
            SES.api.get(type.url, {}, {suppressForbiddenToast: true}).then(rows => {
                participantOptions[type.value] = (rows || []).map(r => ({
                    id: r.id, name: r.name || r.realName || r.username || String(r.id)
                }));
                document.querySelectorAll('.iv-participant-row').forEach(fillPersonOptions);
            }).catch(e => {
                participantOptions[type.value] = [];
                if (e && e.status === 403) {
                    unavailableParticipantTypes.add(type.value);
                    removeUnavailableParticipantTypes();
                }
            });
        });
    }

    // 403が返る前に作られた行からも、使えない種別を外す。既にその種別の人が
    // 入っている行（既存の面談の編集）では、参加者を消さないよう選択肢を残す。
    function removeUnavailableParticipantTypes() {
        document.querySelectorAll('.iv-participant-row').forEach(row => {
            const typeSelect = row.querySelector('.iv-participant-type');
            const personSelect = row.querySelector('.iv-participant-person');
            unavailableParticipantTypes.forEach(value => {
                if (typeSelect.value === value && personSelect.value) return;
                const option = Array.from(typeSelect.options)
                    .find(o => o.value === value);
                if (option) option.remove();
                if (typeSelect.value === value) {
                    const first = PARTICIPANT_TYPES.find(type =>
                        !unavailableParticipantTypes.has(type.value));
                    typeSelect.value = first ? first.value : 'OTHER';
                    personSelect.value = '';
                    personSelect.dataset.currentLabel = '';
                    fillPersonOptions(row);
                }
            });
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
        const emailCol = row.querySelector('.iv-participant-email-col');
        if (emailCol) emailCol.classList.toggle('d-none', !other);
    }

    function participantRow(p) {
        p = p || {};
        const row = document.createElement('div');
        row.className = 'row g-2 mb-2 iv-participant-row';
        // 使えない種別は新しい行に出さない。既存の参加者の種別だけは残す。
        const typeOptions = PARTICIPANT_TYPES
            .filter(type => !unavailableParticipantTypes.has(type.value)
                || type.value === p.participantType)
            .map(type =>
                `<option value="${type.value}"${type.value === p.participantType ? ' selected' : ''}>`
                + SES.escapeHtml(SES.i18n.t(type.label, type.value)) + '</option>').join('');
        // 欄ごとに見出しと読み上げ用の名前を付ける（#1451）。
        const heading = text => `<div class="form-label text-muted small mb-1" aria-hidden="true">${esc(text)}</div>`;
        const typeName = t('interview.participantTypeLabel');
        const personName = t('interview.participantNameLabel');
        const emailName = t('interview.participantEmailLabel');
        row.innerHTML = `<div class="col-md-3">${heading(typeName)}<select aria-label="${esc(typeName)}" class="form-select bg-dark border-secondary text-light iv-participant-type">${typeOptions}</select></div>`
            + `<div class="col-md">${heading(personName)}<select aria-label="${esc(personName)}" class="form-select bg-dark border-secondary text-light iv-participant-person"></select>`
            + `<input maxlength="200" aria-label="${esc(personName)}" class="form-control bg-dark border-secondary text-light iv-participant-name d-none" value="${SES.escapeHtml(p.participantType === 'OTHER' ? (p.displayName || '') : '')}"></div>`
            + `<div class="col-md-3 iv-participant-email-col d-none">${heading(emailName)}<input type="email" maxlength="320" aria-label="${esc(emailName)}" class="form-control bg-dark border-secondary text-light iv-participant-email d-none" value="${SES.escapeHtml(p.email || '')}"></div>`
            + '<div class="col-md-auto align-self-end"><button type="button" class="btn btn-sm btn-outline-danger text-nowrap iv-participant-remove">'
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
        });
    }

    // 氏名の無い「その他」や人を選んでいない行を黙って捨てず、保存前に知らせる（#1329）。
    function validateParticipants() {
        for (const p of parseParticipants()) {
            if (p.participantType === 'OTHER' && !p.displayName) {
                Toast.error(t('error.interview.participantNameRequired'));
                return false;
            }
            if (p.participantType !== 'OTHER' && !p.participantId) {
                Toast.error(t('error.interview.participantPersonRequired'));
                return false;
            }
        }
        return true;
    }

    // サーバーの対象候補の上限（直近の件数）
    const SUBJECT_LIMIT = 500;

    function loadSubjects() {
        const select = byId('iv-subject-id');
        const type = byId('iv-subject-type').value;
        const apply = rows => {
            const list = rows.slice();
            if (subjectSelection.id && !list.some(o => String(o.id) === subjectSelection.id)) {
                list.unshift({ id: subjectSelection.id, name: subjectSelection.name || '#' + subjectSelection.id });
            }
            select.innerHTML = '<option value=""></option>' + list
                .map(o => `<option value="${esc(o.id)}">${esc(o.name)}</option>`).join('');
            select.value = subjectSelection.id;
            byId('iv-subject-capped').classList.toggle('d-none', rows.length < SUBJECT_LIMIT);
        };
        apply([]);
        SES.api.get('/api/interviews/subjects', { subjectType: type }).then(rows => {
            if (byId('iv-subject-type').value === type) apply(rows || []);
        }).catch(report);
    }

    function selectSubject(id, name) {
        subjectSelection = { id: id == null ? '' : String(id), name: name || '' };
        loadSubjects();
    }

    function loadOrganizers() {
        SES.api.get('/api/autocomplete/assignable-users').then(rows => {
            const options = '<option value=""></option>' + (rows || [])
                .map(o => `<option value="${esc(o.id)}">${esc(o.realName || o.username)}</option>`).join('');
            const select = byId('iv-organizer');
            const keep = select.value;
            select.innerHTML = options;
            setOrganizer(keep);
            const filter = byId('iv-filter-organizer');
            const keepFilter = filter.value;
            filter.innerHTML = options.replace('></option>', '>' + esc(SES.i18n.t('common.all', 'すべて')) + '</option>');
            filter.value = pendingOrganizer || keepFilter;
            pendingOrganizer = '';
        }).catch(report);
    }

    function setOrganizer(id) {
        const select = byId('iv-organizer');
        const value = id == null ? '' : String(id);
        if (value && !Array.from(select.options).some(o => o.value === value)) {
            const option = document.createElement('option');
            option.value = value;
            option.textContent = '#' + value;
            select.appendChild(option);
        }
        select.value = value;
    }

    function payload() {
        const value = id => document.getElementById(id).value || null;
        return {
            subjectType: value('iv-subject-type'),
            subjectId: Number(value('iv-subject-id')) || null,
            kind: value('iv-kind'),
            roundNo: Number(value('iv-round-no')) || 1,
            expectedContractForm: value('iv-contract-form'),
            workerRequested: document.getElementById('iv-worker-requested').checked,
            workerRequestedDate: value('iv-worker-requested-date'),
            startAt: value('iv-start'),
            endAt: value('iv-end'),
            locationType: value('iv-location-type'),
            locationText: value('iv-location'),
            meetingUrl: value('iv-meeting-url'),
            organizerUserId: Number(value('iv-organizer')) || null,
            internalMemo: value('iv-internal-memo'),
            resultMemo: value('iv-result-memo'),
            version: current ? current.version : null,
            participants: parseParticipants()
        };
    }

    // 対象か参加者が退社済みの面談では、誰がいつ退社したかを窓の上に出す（#1510）。null なら隠す。
    function showResigned(r) {
        const box = byId('iv-resigned');
        const people = ((r && r.participants) || []).filter(p => p.resignedAt)
            .map(p => p.displayName + '（' + p.resignedAt + '）');
        if (r && r.subjectResignedAt && !people.length) {
            people.push((r.subjectName || '') + '（' + r.subjectResignedAt + '）');
        }
        box.textContent = people.length ? t('interview.resigned.notice', [people.join('、')]) : '';
        box.classList.toggle('d-none', !people.length);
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

    // 保存していない変更を状態操作で黙って消さないための控え（#1347）。
    let formSnapshot = null;
    function snapshotForm() {
        formSnapshot = JSON.stringify(payload());
    }
    function isDirty(excludeKeys) {
        if (formSnapshot == null) return false;
        const before = JSON.parse(formSnapshot);
        const now = payload();
        (excludeKeys || []).forEach(k => { delete before[k]; delete now[k]; });
        return JSON.stringify(before) !== JSON.stringify(now);
    }
    function confirmDiscardIfDirty(excludeKeys) {
        if (!isDirty(excludeKeys)) return Promise.resolve(true);
        return Swal.fire({
            icon: 'warning', text: t('interview.unsavedChanges'), showCancelButton: true,
            confirmButtonText: t('common.ok'), cancelButtonText: t('common.btn.cancel')
        }).then(result => result.isConfirmed);
    }

    // 取消は元に戻せないので、実行の前に確かめる（#1592）。ほかの操作はそのまま進める。
    function confirmCancel(action) {
        if (action !== 'cancel') return Promise.resolve(true);
        return Swal.fire({
            icon: 'warning', title: t('interview.cancelConfirmTitle'), text: t('interview.cancelConfirmText'),
            showCancelButton: true, confirmButtonColor: '#dc3545',
            confirmButtonText: t('interview.cancelConfirmButton'), cancelButtonText: t('interview.cancelConfirmBack')
        }).then(result => result.isConfirmed);
    }

    // 過去の日時は実績の記録として登録できるが、日付の間違いと区別するため確かめる（#1794）。
    function confirmPast(start) {
        if (!start || new Date(start) >= new Date()) return Promise.resolve(true);
        return Swal.fire({
            icon: 'warning', title: t('interview.pastConfirmTitle'),
            text: SES.i18n.t('interview.pastConfirmText', [fmt(start)]), showCancelButton: true,
            confirmButtonText: t('interview.pastConfirmButton'), cancelButtonText: t('common.btn.cancel')
        }).then(result => result.isConfirmed);
    }

    /** 取り消した面談を一覧から削除する（#1753）。 */
    function deleteInterview() {
        if (!current) return;
        const target = current;
        Swal.fire({
            icon: 'warning', title: t('common.deleteConfirmTitle'), text: t('interview.deleteConfirm'),
            showCancelButton: true, confirmButtonColor: '#dc3545',
            confirmButtonText: t('common.delete'), cancelButtonText: t('common.btn.cancel')
        }).then(result => {
            if (!result.isConfirmed) return;
            withBusy(byId('btn-delete-interview'), () =>
                SES.api.delete(`/api/interviews/${target.id}?version=${encodeURIComponent(target.version)}`).then(() => {
                    Toast.success(t('common.deleted'));
                    bootstrap.Modal.getOrCreateInstance(byId('interviewModal')).hide();
                    load();
                }).catch(report));
        });
    }

    // 通信中はボタンを止めて二重登録を防ぐ（#1332・#1474）。
    // 送信は関数で受け取り、ボタンを止めた後にだけ始める。Promiseを先に作ると
    // 止める前に送信が始まり、二度押しの2通目を止められない。
    function withBusy(buttons, start) {
        const list = (Array.isArray(buttons) ? buttons : [buttons]).filter(Boolean);
        // 規則で無効化されたボタン（開始前の実施済・不参加 #1557 や非表示の操作）が
        // 混ざっていても止めない。止めるのは通信中（busy印）の二度押しだけ（#1671）。
        if (list.some(b => b.dataset && b.dataset.busy)) return null;
        const enabled = list.filter(b => !b.disabled);
        enabled.forEach(b => { b.disabled = true; if (b.dataset) b.dataset.busy = '1'; });
        const release = () => {
            enabled.forEach(b => { b.disabled = false; if (b.dataset) delete b.dataset.busy; });
            // 開始前の実施済・不参加の無効化は、通信後の再有効化で戻さない（#1557）。
            applyNotStarted();
            applyMailSendable(current);
        };
        let promise;
        try {
            promise = start();
        } catch (e) {
            release();
            throw e;
        }
        return promise.finally(release);
    }

    // 開始前は実施済・不参加にできない（#1557。サーバでも断る）。
    function applyNotStarted() {
        const notStarted = current && current.startAt
            && new Date(current.startAt) > new Date();
        document.querySelectorAll(
            '#interview-detail-actions [data-action="complete"],'
            + ' #interview-detail-actions [data-action="no-show"]')
            .forEach(btn => {
                btn.disabled = !!notStarted;
                btn.title = notStarted ? t('error.interview.notStartedYet') : '';
            });
    }

    function fill(r) {
        current = r;
        const set = (id, v) => { document.getElementById(id).value = v == null ? '' : v; };
        set('iv-subject-type', r.subjectType); selectSubject(r.subjectId, r.subjectName);
        set('iv-round-no', r.roundNo || 1); setOrganizer(r.organizerUserId);
        set('iv-result-memo', r.resultMemo);
        set('iv-kind', r.kind); set('iv-contract-form', r.expectedContractForm || 'UNDECIDED');
        document.getElementById('iv-worker-requested').checked = !!r.workerRequested;
        set('iv-worker-requested-date', r.workerRequestedDate);
        set('iv-start', r.startAt ? String(r.startAt).substring(0, 16) : '');
        set('iv-end', r.endAt ? String(r.endAt).substring(0, 16) : '');
        set('iv-location-type', r.locationType); set('iv-location', r.locationText);
        set('iv-meeting-url', r.meetingUrl); set('iv-internal-memo', r.internalMemo);
        renderParticipants(r.participants || []);
        document.getElementById('interview-detail-actions').classList.remove('d-none');
        // 題と今の状態を窓の中で分かるようにする（#1349）。
        byId('iv-modal-title').textContent = t('interview.detail');
        const badge = byId('iv-status-badge');
        badge.textContent = t('interview.status.' + r.status, r.status);
        badge.classList.remove('d-none');
        // 登録した後は対象を変えられない（#1348）。
        byId('iv-subject-type').disabled = true;
        byId('iv-subject-id').disabled = true;
        // 実施済・取消・不参加はメモ以外を書き換えられない（#1318）。
        const terminal = ['DONE', 'CANCELLED', 'NO_SHOW'].includes(r.status);
        ['iv-kind', 'iv-contract-form', 'iv-round-no', 'iv-organizer', 'iv-worker-requested',
            'iv-worker-requested-date', 'iv-start', 'iv-end', 'iv-location-type', 'iv-location',
            'iv-meeting-url', 'btn-add-participant'].forEach(id => { byId(id).disabled = terminal; });
        document.querySelectorAll('#iv-participants select, #iv-participants input,'
            + ' #iv-participants button').forEach(el => { el.disabled = terminal; });
        applyNotStarted();
        // 候補日は調整中だけ追加・確定できる（#1354）。
        byId('iv-slot-controls').classList.toggle('d-none', r.status !== 'ADJUSTING');
        // 押せる操作だけを出す（#1563）。サーバーの遷移可否と同じ対応表。
        const allowedActions = {
            ADJUSTING: ['confirm', 'reschedule', 'cancel'],
            CONFIRMED: ['reschedule', 'complete', 'no-show', 'cancel']
        }[r.status] || [];
        document.querySelectorAll('#interview-detail-actions [data-action]').forEach(btn =>
            btn.classList.toggle('d-none', !allowedActions.includes(btn.dataset.action)));
        // 削除は取り消した面談だけ（#1753）。
        byId('btn-delete-interview').classList.toggle('d-none', r.status !== 'CANCELLED');
        showResigned(r);
        showWarnings(r.warnings);
        showMailNotice(r);
        showMailKinds(r);
        loadSlots();
        loadMailHistory();
        snapshotForm();
        // 保存・状態操作の後は窓を開いたままサーバーの値を出す。控えも今の値へ
        // 取り直さないと、保存済みなのに未保存の確認が出る（#1561）。
        const modal = document.getElementById('interviewModal');
        if (modal && modal.classList.contains('show') && SES.unsavedGuard) {
            SES.unsavedGuard.markSaved(modal);
        }
    }

    // 新規登録では前の面談の入力（参加者・社内メモ等）を残さない
    function resetForm() {
        current = null;
        showResigned(null);
        const set = (id, v) => { document.getElementById(id).value = v; };
        set('iv-subject-type', 'PROPOSAL'); set('iv-subject-id', '');
        set('iv-round-no', '1'); set('iv-organizer', ''); set('iv-result-memo', '');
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
        document.getElementById('interview-mail-history').innerHTML = '';
        showWarnings([]);
        showMailNotice(null);
        document.getElementById('interview-detail-actions').classList.add('d-none');
        byId('iv-modal-title').textContent = t('interview.register');
        byId('iv-status-badge').classList.add('d-none');
        byId('btn-delete-interview').classList.add('d-none');
        ['iv-subject-type', 'iv-subject-id', 'iv-kind', 'iv-contract-form', 'iv-round-no',
            'iv-organizer', 'iv-worker-requested', 'iv-worker-requested-date', 'iv-start',
            'iv-end', 'iv-location-type', 'iv-location', 'iv-meeting-url',
            'btn-add-participant'].forEach(id => { byId(id).disabled = false; });
        snapshotForm();
    }

    function openDetail(id) {
        SES.api.get('/api/interviews/' + id).then(r => {
            fill(r);
            bootstrap.Modal.getOrCreateInstance(document.getElementById('interviewModal')).show();
        }).catch(report);
    }

    // 送信は非同期なので、状態は「更新」で読み直す。
    function loadMailHistory() {
        if (!current) return;
        const id = current.id;
        SES.api.get(`/api/interviews/${id}/mail`).then(rows => {
            if (!current || current.id !== id) return;
            const names = {};
            (current.participants || []).forEach(p => { names[p.id] = p.displayName; });
            byId('interview-mail-history').innerHTML = (rows || []).map((m, index) =>
                `<div class="d-flex flex-wrap gap-2 align-items-center mb-1">
                    <span>${esc(fmt(m.sentAt))}</span>
                    <span>${esc(t(MAIL_KIND_KEYS[m.mailKind], m.mailKind))}</span>
                    <span>${esc(m.participantName || names[m.participantId] || '')} ${esc(m.recipient)}</span>
                    <span class="badge ${m.status === 'FAILED' ? 'bg-danger' : 'bg-secondary'}">${esc(t('interview.mailStatus.' + m.status, m.status))}</span>
                    ${m.status === 'FAILED' && names[m.participantId] != null ? `<button type="button" class="btn btn-sm btn-outline-warning" data-resend="${index}">${esc(t('interview.mailResend'))}</button>` : ''}
                </div>`).join('') || esc(t('common.msg.noData'));
            byId('interview-mail-history').querySelectorAll('[data-resend]').forEach(btn =>
                btn.addEventListener('click', () => {
                    const m = rows[Number(btn.dataset.resend)];
                    sendMail(m.mailKind, [m.participantId], btn);
                }));
        }).catch(report);
    }

    const MAIL_KIND_KEYS = {
        INVITE: 'emailTemplate.type.interviewInvite',
        CHANGE: 'emailTemplate.type.interviewChange',
        CANCEL: 'emailTemplate.type.interviewCancel'
    };

    // サーバーが送れる種類だけを出す。取消済みは取消の案内だけ、実施済・不参加は何も送れない（#1772）。
    const MAIL_KINDS_BY_STATUS = { ADJUSTING: ['INVITE', 'CHANGE'], CONFIRMED: ['INVITE', 'CHANGE'], CANCELLED: ['CANCEL'] };

    function showMailKinds(r) {
        const kinds = MAIL_KINDS_BY_STATUS[r.status] || [];
        const select = byId('iv-mail-kind');
        const previous = select.value;
        select.innerHTML = kinds.map(kind =>
            `<option value="${kind}">${esc(t(MAIL_KIND_KEYS[kind]))}</option>`).join('');
        if (kinds.includes(previous)) select.value = previous;
        byId('iv-mail-compose').classList.toggle('d-none', !kinds.length);
        byId('iv-mail-unavailable').classList.toggle('d-none', kinds.length > 0);
        byId('btn-mail-send').textContent = t(r.status === 'CANCELLED' ? 'interview.mailSendCancel' : 'interview.mailSend');
        byId('interview-mail-preview').classList.add('d-none');
    }

    // 参加者・場所が未入力のことは、送信内容の確認や送信より前に知らせる（#1592）。
    // 文面に使うのは保存済みの内容なので、保存済みの値で判定する。
    function showMailNotice(r) {
        const box = byId('iv-mail-notice');
        const lines = [];
        if (r) {
            const participants = r.participants || [];
            if (!participants.length) lines.push(t('interview.mailNotice.noParticipants'));
            else if (!participants.some(p => p.email && p.email.includes('@'))) lines.push(t('interview.mailNotice.noEmail'));
            if (!(r.locationText || '').trim() && !(r.meetingUrl || '').trim()) lines.push(t('interview.mailNotice.noLocation'));
        }
        box.innerHTML = lines.map(line => `<div>${esc(line)}</div>`).join('');
        box.classList.toggle('d-none', !lines.length);
        applyMailSendable(r);
    }

    // 宛先が1件も無い時は押しても送れないため、送信を止める（#1849）。通信後の再有効化でも戻さない。
    function applyMailSendable(r) {
        const button = byId('btn-mail-send');
        if (!button || (button.dataset && button.dataset.busy)) return;
        button.disabled = !!r && !(r.participants || []).some(p => p.email && p.email.includes('@'));
    }

    function mailBody(kind, participantIds) {
        return {
            mailKind: kind, participantIds: participantIds || null,
            showEngineerName: byId('iv-mail-show-name').checked,
            subject: null, body: null
        };
    }

    function sendMail(kind, participantIds, sourceButton) {
        // 「送信する」と押された「もう一度送る」の両方を止める（#1474）。
        const buttons = [byId('btn-mail-send'), sourceButton].filter(Boolean);
        withBusy(buttons, () =>
            SES.api.post(`/api/interviews/${current.id}/mail`, mailBody(kind, participantIds))
                .then(() => { Toast.success(t('interview.mailQueued')); loadMailHistory(); })
                .catch(report));
    }

    function loadSlots() {
        if (!current) return;
        const id = current.id;
        // 外部カレンダーの確認に時間がかかっても空白にしない（#1410）。
        document.getElementById('interview-slots').innerHTML =
            '<span class="text-muted small">' + esc(t('interview.slotsLoading')) + '</span>';
        SES.api.get(`/api/interviews/${id}/slots`).then(slots => {
            if (!current || current.id !== id) return;
            document.getElementById('interview-slots').innerHTML = (slots || []).map(s =>
                `<div class="d-flex flex-wrap gap-2 align-items-center mb-1">
                    <span>${SES.escapeHtml(fmt(s.startAt))}〜${SES.escapeHtml(fmt(s.endAt).substring(11))}</span>
                    <span class="badge bg-secondary">${esc(t('interview.slotStatus.' + s.status, s.status))}</span>
                    ${s.busy ? `<span class="badge bg-warning text-dark">${SES.escapeHtml(SES.i18n.t('interview.slotBusy', '予定あり'))}</span>` : ''}
                    ${s.busyReason === 'UNKNOWN' ? `<span class="badge bg-secondary">${SES.escapeHtml(SES.i18n.t('interview.slotUnknown', '確認できない'))}</span>` : ''}
                    ${s.status === 'CANDIDATE' && current.status === 'ADJUSTING' ? `<button type="button" class="btn btn-sm btn-outline-success" data-slot="${s.id}">${SES.escapeHtml(SES.i18n.t('interview.confirm', '確定'))}</button>` : ''}
                </div>`).join('') || esc(t('interview.slotsEmpty'));
            document.querySelectorAll('[data-slot]').forEach(btn =>
                btn.addEventListener('click', () =>
                    confirmDiscardIfDirty([]).then(ok => {
                        if (!ok) return;
                        withBusy(btn, () => SES.api.post(
                            `/api/interviews/${current.id}/slots/${btn.dataset.slot}/confirm`,
                            { version: current.version })
                            .then(r => { fill(r); load(); }).catch(report));
                    })));
        }).catch(e => {
            if (!current || current.id !== id) return;
            document.getElementById('interview-slots').innerHTML =
                '<span class="text-danger small">' + esc(t('interview.slotsLoadFailed')) + '</span>';
            report(e);
        });
    }

    document.addEventListener('DOMContentLoaded', () => {
        const params = new URLSearchParams(window.location.search);
        document.querySelectorAll('#interview-range [data-range]').forEach(btn =>
            btn.addEventListener('click', () => {
                selectRange(btn);
                search();
            }));
        restoreFiltersFromUrl(params);
        loadParticipantOptions();
        loadOrganizers();
        byId('iv-subject-type').addEventListener('change', () => selectSubject('', ''));
        byId('interview-filter').addEventListener('submit', e => { e.preventDefault(); search(); });
        byId('interview-filter').addEventListener('reset', () => { pendingOrganizer = ''; setTimeout(search, 0); });
        byId('btn-mail-refresh').addEventListener('click', loadMailHistory);
        byId('btn-delete-interview').addEventListener('click', deleteInterview);
        renderParticipants([]);
        document.getElementById('btn-add-participant').addEventListener('click', () => {
            document.getElementById('iv-participants').appendChild(participantRow(null));
        });
        document.getElementById('btn-new-interview').addEventListener('click', () => {
            resetForm();
            if (params.get('subjectType')) document.getElementById('iv-subject-type').value = params.get('subjectType');
            selectSubject(params.get('subjectId'), '');
            bootstrap.Modal.getOrCreateInstance(document.getElementById('interviewModal')).show();
        });
        // 提案/候補者画面からの遷移では登録モーダルをすぐ開く
        if (params.get('subjectType') && params.get('subjectId')) {
            document.getElementById('btn-new-interview').click();
        }
        document.getElementById('btn-save-interview').addEventListener('click', event => {
            if (event.currentTarget.disabled) return;
            if (!byId('iv-subject-id').value) {
                Toast.error(t('error.interview.subjectRequired'));
                return;
            }
            if (!validateParticipants()) return;
            const body = payload();
            const wasNew = !current;
            const interviewId = current ? current.id : null;
            const saveButton = event.currentTarget;
            const startChanged = wasNew
                || String(body.startAt || '').substring(0, 16) !== String(current.startAt || '').substring(0, 16);
            const save = () => withBusy(saveButton, () => (interviewId
                ? SES.api.put('/api/interviews/' + interviewId, body)
                : SES.api.post('/api/interviews', body)).then(r => {
                fill(r); load();
                // 段階は自動で変えない。新規登録時のみ確認し、押したときだけ既存APIで進める。
                Toast.success(t('common.msg.saved'));
                if (wasNew) maybeAdvanceStage(r);
            }).catch(report));
            if (!startChanged || !body.startAt || new Date(body.startAt) >= new Date()) { save(); return; }
            confirmPast(body.startAt).then(ok => { if (ok) save(); });
        });
        document.querySelectorAll('#interview-detail-actions [data-action]').forEach(btn =>
            btn.addEventListener('click', () => {
                if (!current) return;
                const action = btn.dataset.action;
                // 日時変更は開始・終了、実施済は結果メモが操作の入力なので控えとの差から除く。
                // 確定・不参加・取消は結果メモを受け付けないため、書いた結果メモも
                // 未保存の変更として確かめる（黙って消さない。#1347）。
                const exclude = action === 'reschedule' ? ['startAt', 'endAt']
                    : action === 'complete' ? ['resultMemo'] : [];
                if (action === 'reschedule') {
                    // 日時を変えていないのに「変更しました」と出さない（#1809）
                    const same = (id, v) => byId(id).value === (v ? String(v).substring(0, 16) : '');
                    if (same('iv-start', current.startAt) && same('iv-end', current.endAt)) {
                        Toast.info(t('interview.rescheduleUnchanged'));
                        return;
                    }
                }
                confirmDiscardIfDirty(exclude).then(ok => ok && confirmCancel(action))
                    .then(ok => ok && (action === 'reschedule' ? confirmPast(byId('iv-start').value) : true)).then(ok => {
                    if (!ok) return;
                    const body = action === 'reschedule'
                        ? { startAt: document.getElementById('iv-start').value,
                            endAt: document.getElementById('iv-end').value || null, version: current.version }
                        : { version: current.version, resultMemo: document.getElementById('iv-result-memo').value || null };
                    const buttons = Array.from(
                        document.querySelectorAll('#interview-detail-actions [data-action]'));
                    withBusy(buttons, () => SES.api.post(`/api/interviews/${current.id}/${action}`, body)
                        .then(r => { fill(r); load(); Toast.success(t('interview.done.' + action)); }).catch(report));
                });
            }));
        document.getElementById('btn-add-slot').addEventListener('click', () => {
            const start = document.getElementById('iv-slot-start').value;
            if (!current || !start) return;
            const end = localIso(new Date(new Date(start).getTime()
                + Number(document.getElementById('iv-slot-minutes').value) * 60000));
            confirmPast(start).then(ok => ok && withBusy(byId('btn-add-slot'), () =>
                SES.api.post(`/api/interviews/${current.id}/slots`, { slots: [{ startAt: start, endAt: end }] })
                    .then(loadSlots).catch(report)));
        });
        const copySlots = language => {
            if (!current) return;
            SES.api.get(`/api/interviews/${current.id}/slots/copy-text`, { language })
                .then(r => navigator.clipboard.writeText(r.text))
                .then(() => Toast.success(t('interview.copied')))
                .catch(e => { Toast.error(t('interview.copyFailed')); report(e); });
        };
        document.getElementById('btn-copy-slots').addEventListener('click', () => copySlots('ja'));
        document.getElementById('btn-copy-slots-en').addEventListener('click', () => copySlots('en'));
        document.getElementById('btn-mail-preview').addEventListener('click', () => {
            if (!current) return;
            SES.api.post(`/api/interviews/${current.id}/mail-preview`, mailBody(document.getElementById('iv-mail-kind').value)).then(r => {
                const box = document.getElementById('interview-mail-preview');
                box.textContent = r.subject + '\n\n' + r.body + '\n\n' + (r.recipients || []).join(', ');
                box.style.whiteSpace = 'pre-wrap';
                box.classList.remove('d-none');
            }).catch(report);
        });
        document.getElementById('btn-mail-send').addEventListener('click', () => {
            if (!current) return;
            sendMail(document.getElementById('iv-mail-kind').value, null);
        });
        load();
    });

    function askStage(stageLabel, advance) {
        Swal.fire({
            icon: 'question', text: SES.i18n.t('interview.stagePrompt', [stageLabel]), showCancelButton: true,
            confirmButtonText: t('common.ok'), cancelButtonText: t('common.btn.cancel')
        }).then(result => { if (result.isConfirmed) advance().catch(report); });
    }

    // 現在の段階が目標より前のときだけ確認して進める（後ろへ戻さない）。失敗は画面に出す。
    function maybeAdvanceStage(r) {
        const proposalStages = ['書類選考中', '一次面接', '二次面接', '結果待ち', '成約'];
        const candidateStages = ['応募受付', '書類選考', '一次面談', '最終面談', '内定', '入社'];
        if (r.subjectType === 'PROPOSAL' && r.kind === 'CLIENT_MEETING'
                && (SES.action?.can('proposal.update') ?? true)) {
            SES.api.get(`/api/proposals/${r.subjectId}/detail`).then(p => {
                const proposalIndex = proposalStages.indexOf(p.status);
                if (proposalIndex >= 0 && proposalIndex < proposalStages.indexOf('一次面接')) {
                    askStage(SES.i18n.e('proposalStatus', '一次面接'),
                        () => SES.api.put(`/api/proposals/${r.subjectId}/status`, { status: '一次面接' }));
                }
            }).catch(report);
        }
        if (r.subjectType === 'CANDIDATE' && r.kind === 'RECRUIT_INTERVIEW') {
            SES.api.get(`/api/candidates/${r.subjectId}`).then(c => {
                const candidateIndex = candidateStages.indexOf(c.currentStage);
                if (candidateIndex >= 0 && candidateIndex < candidateStages.indexOf('一次面談')) {
                    askStage(t('candidate.stage.firstInterview'),
                        () => SES.api.post(`/api/candidates/${r.subjectId}/activities`,
                        { stage: '一次面談', reason: null, remarks: null,
                            expectedVersion: c.version }));
                }
            }).catch(report);
        }
    }
})();
