/**
 * ライフサイクル管理モジュール (JavaScript)
 */
SES.lifecycle = {
    currentCaseId: null,
    // 証跡書類・版候補の非同期競合対策の連番。新しい要求やモーダル開き直し（reset）で進め、
    // 古い応答が別のタスク・書類の候補を描かないようにする。
    evidenceDocumentsRequestSeq: 0,
    evidenceVersionsRequestSeq: 0,

    /** 画面文言（#564）。HTMLへ埋め込む文言は必ずこれを通し、言語切替に追従させる。 */
    msg: function(key, fallback) {
        return SES.escapeHtml(SES.i18n.t(key, fallback));
    },

    /** 案件ステータスのバッジ（#564。表示名は lifecycle.caseStatus.*）。 */
    caseStatusMeta: function(status) {
        const metaMap = {
            'ACTIVE': { key: 'lifecycle.caseStatus.ACTIVE', class: 'bg-primary' },
            'ON_HOLD': { key: 'lifecycle.caseStatus.ON_HOLD', class: 'bg-warning text-dark' },
            'COMPLETED': { key: 'lifecycle.caseStatus.COMPLETED', class: 'bg-success' },
            'CANCELLED': { key: 'lifecycle.caseStatus.CANCELLED', class: 'bg-danger' }
        };
        const meta = Object.prototype.hasOwnProperty.call(metaMap, status) ? metaMap[status] : null;
        if (!meta) return { label: status || '-', class: 'bg-secondary' };
        return { label: SES.i18n.t(meta.key), class: meta.class };
    },

    init: function() {
        const container = document.querySelector('[data-case-id]');
        if (container) {
            this.currentCaseId = container.getAttribute('data-case-id');
            if (SES.lifecycleDual) {
                // 二者確認の提出・確認・差戻しの後にタスク一覧（状態・後続の昇格）を読み直す
                SES.lifecycleDual.onChanged = () => this.loadDetail(this.currentCaseId);
            }
            this.loadDetail(this.currentCaseId);
        } else if (document.getElementById('casesTableBody')) {
            this.loadCases();
            this.loadMyTasks();
        } else if (document.getElementById('templatesTableBody')) {
            this.loadTemplates();
            const templateType = document.getElementById('templateType');
            if (templateType) {
                templateType.addEventListener('change', () => this.onTemplateTypeChange());
            }
        }
    },

    // ==========================================
    // 案件一覧
    // ==========================================
    loadCases: async function() {
        const type = document.getElementById('filterType') ? document.getElementById('filterType').value : '';
        const status = document.getElementById('filterStatus') ? document.getElementById('filterStatus').value : '';
        const fromDate = document.getElementById('filterFromDate') ? document.getElementById('filterFromDate').value : '';
        const toDate = document.getElementById('filterToDate') ? document.getElementById('filterToDate').value : '';

        if (fromDate && toDate && toDate < fromDate) {
            SES.toast.error(SES.i18n.t('validation.dateRange', '終了日は開始日以降を指定してください'));
            return;
        }

        const params = {};
        if (type) params.lifecycleType = type;
        if (status) params.status = status;
        if (fromDate) params.fromDate = fromDate;
        if (toDate) params.toDate = toDate;

        try {
            const cases = await SES.api.get('/api/lifecycle/cases', params);
            this.renderCases(cases || []);
        } catch (e) {
            console.error(e);
            console.error(e.message || '案件一覧の取得に失敗しました');
        }
    },

    renderCases: function(cases) {
        const tbody = document.getElementById('casesTableBody');
        if (!tbody) return;
        if (cases.length === 0) {
            tbody.innerHTML = '<tr><td colspan="7" class="text-center py-4 text-muted">' + this.msg('lifecycle.list.emptyCases', '該当する案件はありません') + '</td></tr>';
            return;
        }

        // 種別の表示名は templateTypeLabel（lifecycle.templateType.*）で引く（#563。ONBOARDING 等もコードのまま出さない）
        const typeClassMap = {
            'JOIN': 'bg-primary',
            'ONBOARDING': 'bg-primary',
            'ASSIGNMENT': 'bg-info text-dark',
            'PROJECT_ASSIGN': 'bg-info text-dark',
            'TRANSFER': 'bg-secondary',
            'LEAVE': 'bg-warning text-dark',
            'REINSTATEMENT': 'bg-success',
            'RESIGNATION': 'bg-danger'
        };

        let html = '';
        cases.forEach(c => {
            const t = { label: SES.lifecycle.templateTypeLabel(c.lifecycleType) || '-', class: typeClassMap[c.lifecycleType] || 'bg-secondary' };
            const s = SES.lifecycle.caseStatusMeta(c.status);
            const progress = SES.lifecycle.caseProgress(c);
            const total = progress.total;
            const completed = progress.completed;
            const pct = total > 0 ? Math.round((completed / total) * 100) : 0;

            html += `
                <tr>
                    <td class="ps-4 fw-bold font-monospace text-theme">${SES.escapeHtml(c.caseNo)}</td>
                    <td><span class="badge ${t.class}">${SES.escapeHtml(t.label)}</span></td>
                    <td class="text-theme name-cell">${SES.escapeHtml(c.engineerName || '-')}</td>
                    <td class="text-muted small">${SES.escapeHtml(c.anchorDate || '-')}</td>
                    <td><span class="badge ${s.class}">${SES.escapeHtml(s.label)}</span></td>
                    <td style="min-width: 160px;">
                        <div class="d-flex align-items-center gap-2">
                            <div class="progress flex-grow-1 bg-tertiary" style="height: 6px;">
                                <div class="progress-bar bg-success" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${pct}" aria-label="${SES.escapeHtml(SES.i18n.t('lifecycle.progress', '進捗'))}" style="width: ${pct}%"></div>
                            </div>
                            <span class="small text-muted">${completed}/${total}</span>
                        </div>
                    </td>
                    <td class="text-end pe-4">
                        <a href="/lifecycle/${encodeURIComponent(c.id)}" class="btn btn-sm btn-outline-secondary">
                            <i class="bi bi-eye me-1"></i>${SES.lifecycle.msg('common.detail', '詳細')}
                        </a>
                    </td>
                </tr>
            `;
        });
        tbody.innerHTML = html;
    },

    /**
     * 一覧の進捗（完了数/総数）。一覧のAPIはタスクを載せず件数（totalTasks・completedTasks）だけを返す
     * （RB-POSTLAUNCH B-3。以前は tasks から数えていたため全件 0/0 になっていた）。tasks があればそれを数える。
     */
    caseProgress: function(c) {
        if (c && Array.isArray(c.tasks)) {
            return {
                total: c.tasks.length,
                completed: c.tasks.filter(tk => tk.status === 'COMPLETED' || tk.status === 'WAIVED').length
            };
        }
        return { total: Number((c && c.totalTasks) || 0), completed: Number((c && c.completedTasks) || 0) };
    },

    /** 証跡種別の表示名（RB-POSTLAUNCH B-1。codeをそのまま出さない。未知のcodeはcodeへfallbackする）。 */
    evidenceTypeLabel: function(evidenceType) {
        const code = evidenceType || 'NONE';
        return SES.i18n.t('lifecycle.evidenceType.' + code, code);
    },

    // ==========================================
    // 自担当タスク一覧
    // ==========================================
    loadMyTasks: async function() {
        try {
            const tasks = (await SES.api.get('/api/lifecycle/tasks/my-pending')) || [];
            const countBadge = document.getElementById('myTasksCount');
            if (countBadge) {
                if (tasks.length > 0) {
                    countBadge.textContent = tasks.length;
                    countBadge.style.display = 'inline-block';
                } else {
                    countBadge.style.display = 'none';
                }
            }
            this.renderMyTasks(tasks);
        } catch (e) {
            console.error(e);
            console.error(e.message || '自担当タスクの取得に失敗しました');
        }
    },

    renderMyTasks: function(tasks) {
        const tbody = document.getElementById('myTasksTableBody');
        if (!tbody) return;
        if (tasks.length === 0) {
            tbody.innerHTML = '<tr><td colspan="8" class="text-center py-4 text-muted">' + this.msg('lifecycle.list.emptyMyTasks', '現在自担当の未完了タスクはありません') + '</td></tr>';
            return;
        }

        let html = '';
        tasks.forEach(tk => {
            const isBlocking = tk.isBlocking === 1
                ? `<span class="badge bg-danger">${SES.lifecycle.msg('lifecycle.task.blocking', '阻害')}</span>`
                : `<span class="badge bg-secondary">${SES.lifecycle.msg('lifecycle.task.optional', '任意')}</span>`;
            const statusBadge = tk.status === 'IN_PROGRESS'
                ? `<span class="badge bg-primary">${SES.lifecycle.msg('lifecycle.task.ready', '着手可能')}</span>`
                : `<span class="badge bg-secondary">${SES.lifecycle.msg('lifecycle.task.waiting', '待機中')}</span>`;

            html += `
                <tr>
                    <td class="ps-4 font-monospace text-theme">${SES.escapeHtml(tk.caseNo || '-')}</td>
                    <td class="text-theme name-cell">${SES.escapeHtml(tk.engineerName || '-')}</td>
                    <td class="font-monospace text-theme">${SES.escapeHtml(tk.taskCode)}</td>
                    <td class="text-theme fw-bold name-cell">${SES.escapeHtml(tk.taskName)}</td>
                    <td class="text-muted small">${SES.escapeHtml(tk.dueDate || '-')}</td>
                    <td>${isBlocking}</td>
                    <td>${statusBadge}</td>
                    <td class="text-end pe-4">
                        <a href="/lifecycle/${encodeURIComponent(tk.caseId)}" class="btn btn-sm btn-primary">
                            <i class="bi bi-box-arrow-up-right me-1"></i>${SES.lifecycle.msg('lifecycle.task.openCase', '案件へ')}
                        </a>
                    </td>
                </tr>
            `;
        });
        tbody.innerHTML = html;
    },

    // ==========================================
    // 案件起票
    // ==========================================
    openCreateModal: async function() {
        const engSelect = document.getElementById('createEngineerId');
        if (engSelect && engSelect.children.length <= 1) {
            try {
                // 退社済みの要員も候補に出す（退社・復職等の手続を後から起票できるようにするため）。
                // 名前だけでは在籍中と区別できないので、退社済みには退社日付きの表示を付ける。
                const page = await SES.api.get('/api/engineers', { size: 500, includeResigned: true });
                if (page && page.records) {
                    let opts = '<option value="">' + this.msg('lifecycle.create.engineerPlaceholder', '要員を選択してください') + '</option>';
                    page.records.forEach(e => {
                        const resigned = e.resignedAt
                            ? ' [' + SES.escapeHtml(SES.i18n.t('engineer.resigned.badge', [e.resignedAt])) + ']'
                            : '';
                        opts += `<option value="${e.id}">${SES.escapeHtml(e.fullName)} (${SES.escapeHtml(e.employmentType || '-')})${resigned}</option>`;
                    });
                    engSelect.innerHTML = opts;
                }
            } catch (e) {
                console.error(e);
                console.error(e.message || '要員一覧の取得に失敗しました');
            }
        }
        const today = SES.util.getLocalDateString();
        if (document.getElementById('createAnchorDate')) {
            document.getElementById('createAnchorDate').value = today;
        }
        const modal = new bootstrap.Modal(document.getElementById('createCaseModal'));
        modal.show();
        this.checkCreateTemplate();
    },

    // 有効なテンプレートが無い種別は、入力し終える前に知らせて起票を止める（#1597）。
    // 取得できない時は止めない（起票時にサーバーが同じ条件で判定する）。
    checkCreateTemplate: async function() {
        const type = document.getElementById('createLifecycleType');
        const date = document.getElementById('createAnchorDate');
        const notice = document.getElementById('createNoTemplateNotice');
        if (!type || !date || !notice) return;
        if (!type.dataset.templateCheck) {
            type.dataset.templateCheck = 'true';
            [type, date].forEach(el => el.addEventListener('change', () => this.checkCreateTemplate()));
        }
        const sequence = this._templateCheckSequence = (this._templateCheckSequence || 0) + 1;
        let missing = false;
        try {
            const templates = await SES.api.get('/api/lifecycle/templates', { templateType: type.value, status: 'ACTIVE' });
            const anchor = date.value;
            const usable = (templates || []).filter(item => !anchor
                || (item.validFrom <= anchor && (!item.validTo || item.validTo >= anchor)));
            missing = !usable.length;
            if (sequence === this._templateCheckSequence) this.renderCreateTemplates(usable);
        } catch (e) {
            console.error(e);
            if (sequence === this._templateCheckSequence) this.renderCreateTemplates([]);
        }
        if (sequence !== this._templateCheckSequence) return;
        notice.classList.toggle('d-none', !missing);
        const submit = document.querySelector('#createCaseForm button[type="submit"]');
        if (submit) submit.disabled = missing;
    },

    // 使うテンプレートを選べるようにし、作られる課題を起票の前に見せる（#1763）。
    // 一覧は版の新しい順で、先頭は選ばない時にサーバーが使う版と同じ。
    renderCreateTemplates: function(templates) {
        const select = document.getElementById('createTemplateId');
        if (!select) return;
        if (!select.dataset.bound) {
            select.dataset.bound = 'true';
            select.addEventListener('change', () => this.showCreateTemplateTasks());
        }
        const previous = select.value;
        select.innerHTML = templates.map(item =>
            `<option value="${SES.escapeHtml(item.id)}">${SES.escapeHtml(item.name || '')}（v${SES.escapeHtml(item.versionNo)}）</option>`).join('');
        if (templates.some(item => String(item.id) === previous)) select.value = previous;
        select.disabled = !templates.length;
        this.showCreateTemplateTasks();
    },

    showCreateTemplateTasks: async function() {
        const select = document.getElementById('createTemplateId');
        const box = document.getElementById('createTemplateTasks');
        if (!select || !box) return;
        box.textContent = '';
        const id = select.value;
        if (!id) return;
        try {
            const detail = await SES.api.get(`/api/lifecycle/templates/${encodeURIComponent(id)}`);
            if (select.value !== id) return;
            box.textContent = SES.i18n.t('lifecycle.create.templateTasks',
                [(detail.tasks || []).map(task => task.taskName).join('、') || '-']);
        } catch (e) {
            console.error(e);
        }
    },

    submitCreateCase: async function() {
        const engineerId = document.getElementById('createEngineerId').value;
        const lifecycleType = document.getElementById('createLifecycleType').value;
        const anchorDate = document.getElementById('createAnchorDate').value;
        const title = document.getElementById('createTitle').value;
        const remarks = document.getElementById('createRemarks').value;

        if (!engineerId || !lifecycleType || !anchorDate) {
            SES.toast.warning(SES.i18n.t('lifecycle.create.requiredFields', '必須項目を入力してください'));
            return;
        }

        const payload = {
            engineerId: parseInt(engineerId, 10),
            lifecycleType: lifecycleType,
            templateId: Number((document.getElementById('createTemplateId') || {}).value) || undefined,
            anchorDate: anchorDate,
            title: title || undefined,
            remarks: remarks || undefined
        };

        try {
            const created = await SES.api.post('/api/lifecycle/cases', payload);
            SES.toast.success(SES.i18n.t('lifecycle.create.done', '案件を起票しました'));
            bootstrap.Modal.getInstance(document.getElementById('createCaseModal')).hide();
            window.location.href = '/lifecycle/' + encodeURIComponent(created.id);
        } catch (e) {
            console.error(e);
            console.error(e.message || '案件起票に失敗しました');
        }
    },

    // ==========================================
    // 案件詳細
    // ==========================================
    loadDetail: async function(caseId) {
        try {
            const caseDto = await SES.api.get(`/api/lifecycle/cases/${encodeURIComponent(caseId)}`);
            this.renderDetail(caseDto);
        } catch (e) {
            console.error(e);
            this.renderDetailError();
        }
    },

    /** #562: 存在しない・参照権限の無い案件で「読み込み中...」のまま固まらせず、案内と一覧への導線を出す。 */
    renderDetailError: function() {
        const title = SES.i18n.t('lifecycle.detail.caseNotFoundTitle', '案件が見つかりません');
        const setText = (id, text) => {
            const el = document.getElementById(id);
            if (el) el.textContent = text;
        };
        setText('breadcrumbCaseNo', title);
        setText('caseTitleHeader', title);
        setText('caseTypeBadge', '-');
        setText('caseStatusBadge', '-');
        setText('engineerNameHeader', '-');
        setText('anchorDateHeader', '-');
        setText('templateVersionHeader', '-');
        setText('createdAtHeader', '-');
        setText('progressSummary', SES.i18n.t('lifecycle.my.progressSummary', [0, 0]));
        setText('progressPercentage', '0%');
        const bar = document.getElementById('progressBar');
        if (bar) bar.style.width = '0%';
        ['btnHoldCase', 'btnResumeCase', 'btnCancelCase', 'btnCompleteCase'].forEach(id => {
            const btn = document.getElementById(id);
            if (btn) btn.style.display = 'none';
        });
        const gateCard = document.getElementById('resignationGateCard');
        if (gateCard) gateCard.style.display = 'none';
        const tbody = document.getElementById('tasksTableBody');
        if (tbody) {
            tbody.innerHTML = '<tr><td colspan="8" class="text-center py-4">'
                + '<div class="text-muted mb-3">'
                + SES.escapeHtml(SES.i18n.t('lifecycle.my.caseNotFoundGuide',
                    '案件が存在しないか、参照する権限がありません。一覧から開き直してください。'))
                + '</div>'
                + '<a href="/lifecycle" class="btn btn-sm btn-outline-secondary">'
                + SES.escapeHtml(SES.i18n.t('lifecycle.detail.backToList', 'ライフサイクル管理の一覧へ戻る'))
                + '</a></td></tr>';
        }
    },

    renderDetail: function(caseDto) {
        document.getElementById('breadcrumbCaseNo').textContent = caseDto.caseNo;
        document.getElementById('caseTitleHeader').textContent = caseDto.title || caseDto.caseNo;
        document.getElementById('engineerNameHeader').textContent = caseDto.engineerName || '-';
        document.getElementById('anchorDateHeader').textContent = caseDto.anchorDate || '-';
        document.getElementById('templateVersionHeader').textContent = caseDto.templateVersion ? `v${caseDto.templateVersion}` : '-';
        document.getElementById('createdAtHeader').textContent = caseDto.createdAt ? caseDto.createdAt.replace('T', ' ').substring(0, 16) : '-';


        document.getElementById('caseTypeBadge').textContent = this.templateTypeLabel(caseDto.lifecycleType) || '-';
        const s = this.caseStatusMeta(caseDto.status);
        const statusBadge = document.getElementById('caseStatusBadge');
        statusBadge.textContent = s.label;
        statusBadge.className = `badge ${s.class}`;

        // アクションボタン制御
        const btnHold = document.getElementById('btnHoldCase');
        const btnResume = document.getElementById('btnResumeCase');
        const btnCancel = document.getElementById('btnCancelCase');
        const btnComplete = document.getElementById('btnCompleteCase');

        if (caseDto.status === 'ACTIVE') {
            btnHold.style.display = 'inline-block';
            btnResume.style.display = 'none';
            btnCancel.style.display = 'inline-block';
            btnComplete.style.display = 'inline-block';
        } else if (caseDto.status === 'ON_HOLD') {
            btnHold.style.display = 'none';
            btnResume.style.display = 'inline-block';
            btnCancel.style.display = 'inline-block';
            btnComplete.style.display = 'none';
        } else {
            btnHold.style.display = 'none';
            btnResume.style.display = 'none';
            btnCancel.style.display = 'none';
            btnComplete.style.display = 'none';
        }

        // 進捗バー
        const tasks = caseDto.tasks || [];
        const total = tasks.length;
        const done = tasks.filter(t => t.status === 'COMPLETED' || t.status === 'WAIVED').length;
        const pct = total > 0 ? Math.round((done / total) * 100) : 0;
        document.getElementById('progressSummary').textContent = SES.i18n.t('lifecycle.my.progressSummary', [done, total]);
        document.getElementById('progressPercentage').textContent = `${pct}%`;
        const progressBarEl = document.getElementById('progressBar');
        progressBarEl.style.width = `${pct}%`;
        progressBarEl.setAttribute('aria-valuenow', String(pct));

        // 退社ゲート
        if (caseDto.lifecycleType === 'RESIGNATION') {
            document.getElementById('resignationGateCard').style.display = 'block';
            this.checkGate();
        } else {
            document.getElementById('resignationGateCard').style.display = 'none';
        }

        // タスク一覧描画
        this.renderTasks(tasks, caseDto.status);

        // イベントログ描画
        this.renderEvents(caseDto.events || []);
    },

    renderTasks: function(tasks, caseStatus) {
        // 担当変更の候補の絞り込み（本人公開か）に使うため、描画したタスクをIDで引けるようにしておく
        this.tasksById = {};
        (tasks || []).forEach(t => { if (t && t.id != null) this.tasksById[String(t.id)] = t; });
        const tbody = document.getElementById('tasksTableBody');
        if (!tbody) return;
        if (tasks.length === 0) {
            tbody.innerHTML = '<tr><td colspan="8" class="text-center py-4 text-muted">' + this.msg('lifecycle.detail.noTasks', 'タスクはありません') + '</td></tr>';
            return;
        }

        // 順序（#563）: テンプレート定義から並び順を引けない既存案件（全タスクが null）は表示順の連番で示す
        const noStepOrder = tasks.every(task => task.stepOrder == null);
        let html = '';
        tasks.forEach((t, index) => {
            const stepOrder = t.stepOrder != null ? t.stepOrder : (noStepOrder ? index + 1 : '-');
            const isBlocking = t.isBlocking === 1
                ? `<span class="badge bg-danger">${this.msg('lifecycle.task.blocking', '阻害')}</span>`
                : `<span class="badge bg-secondary">${this.msg('lifecycle.task.optional', '任意')}</span>`;

            const statusClassMap = {
                'PENDING': 'bg-secondary',
                'IN_PROGRESS': 'bg-primary',
                'COMPLETED': 'bg-success',
                'WAIVED': 'bg-warning text-dark',
                'CANCELLED': 'bg-secondary'
            };
            // 案件中止で未完了タスクは CANCELLED になる（免除ではない。#355）。表示名で出す。
            const statusLabelMap = {
                'PENDING': SES.i18n.t('lifecycle.taskStatus.PENDING'),
                'IN_PROGRESS': SES.i18n.t('lifecycle.taskStatus.IN_PROGRESS'),
                'COMPLETED': SES.i18n.t('lifecycle.taskStatus.COMPLETED'),
                'WAIVED': SES.i18n.t('lifecycle.taskStatus.WAIVED'),
                'CANCELLED': SES.i18n.t('lifecycle.taskStatus.CANCELLED')
            };

            const sClass = statusClassMap[t.status] || 'bg-secondary';
            const sLabel = statusLabelMap[t.status] || t.status;

            let actionBtns = '';
            const isDual = this.isDualConfirmationTask(t);
            if (caseStatus === 'ACTIVE') {
                if (t.status === 'PENDING') {
                    actionBtns += `<button type="button" class="btn btn-sm btn-outline-primary" onclick="SES.lifecycle.startTask(${t.id})">${this.msg('lifecycle.task.start', '着手')}</button>`;
                }
                if (t.status === 'IN_PROGRESS' && isDual) {
                    // 二者確認タスクは通常の完了APIでは完了できない（409）。提出・確認・差戻しの画面を開く
                    actionBtns += this.dualConfirmationAction(t);
                } else if (t.status === 'IN_PROGRESS') {
                    actionBtns += `<button type="button" class="btn btn-sm btn-success" onclick="SES.lifecycle.openCompleteModal(this)" data-task-id="${t.id}" data-evidence-type="${SES.escapeHtml(t.evidenceType || 'NONE')}" title="${this.msg('lifecycle.my.completeTask', 'タスクを完了')}" aria-label="${this.msg('lifecycle.my.completeTask', 'タスクを完了')}"><i class="bi bi-check-lg me-1"></i>${this.msg('lifecycle.task.complete', '完了')}</button>`;
                }
                if (t.status === 'PENDING' || t.status === 'IN_PROGRESS') {
                    actionBtns += `<button type="button" class="btn btn-sm btn-outline-warning" onclick="SES.lifecycle.openWaiveModal(${t.id})">${this.msg('lifecycle.task.waive', '免除')}</button>`;
                    actionBtns += `<button type="button" class="btn btn-sm btn-outline-info" onclick="SES.lifecycle.openReassignModal(${t.id})">${this.msg('lifecycle.task.reassign', '担当変更')}</button>`;
                }
            }
            if (isDual && t.status === 'COMPLETED') {
                actionBtns += this.dualConfirmationAction(t);
            }

            const assignee = t.assigneeNameSnapshot
                ? `${SES.escapeHtml(t.assigneeNameSnapshot)} <span class="text-muted small">(${SES.escapeHtml(t.assigneeRole || '-')})</span>`
                : (t.assigneeRole ? `<span class="text-info">${SES.escapeHtml(SES.i18n.t('lifecycle.task.roleAssignee', [t.assigneeRole]))}</span>` : '-');

            const deps = t.predecessorTaskCodes && t.predecessorTaskCodes.length > 0
                ? t.predecessorTaskCodes.map(c => `<span class="badge bg-tertiary border border-theme text-theme">${SES.escapeHtml(c)}</span>`).join(' ')
                : '<span class="text-muted">-</span>';

            html += `
                <tr>
                    <td class="ps-4 text-muted">${SES.escapeHtml(String(stepOrder))}</td>
                    <td>
                        <div class="fw-bold text-theme">${SES.escapeHtml(t.taskName)}</div>
                        <div class="font-monospace text-muted small">${SES.escapeHtml(t.taskCode)}</div>
                    </td>
                    <td>${assignee}</td>
                    <td class="text-muted small">${SES.escapeHtml(t.dueDate || '-')}</td>
                    <td>${deps}</td>
                    <td><span class="badge bg-tertiary border border-theme text-theme" title="${SES.escapeHtml(t.evidenceType || 'NONE')}">${SES.escapeHtml(this.evidenceTypeLabel(t.evidenceType))}</span></td>
                    <td>
                        <span class="badge ${sClass}">${sLabel}</span>
                        ${isBlocking}
                    </td>
                    <td class="text-end pe-4"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">${actionBtns}</div></td>
                </tr>
            `;
        });
        tbody.innerHTML = html;
    },

    isDualConfirmationTask: function(task) {
        return Boolean(task) && task.evidenceType === 'DUAL_CONFIRMATION';
    },

    /**
     * 二者確認タスクの操作（進行中は「二者確認」、完了後は「確認記録」）。子スイッチOFFでモーダルが無ければ無効の表示だけ。
     * 確認・差戻しボタンの表示はモーダルがA1の canDecide（管理者・HRかつ提出者以外）で決める。
     */
    dualConfirmationAction: function(task) {
        if (!SES.lifecycleDual || !SES.lifecycleDual.available()) {
            return task.status === 'IN_PROGRESS'
                ? `<span class="text-muted small">${SES.escapeHtml(SES.i18n.t('lifecycle.dual.disabled'))}</span>`
                : '';
        }
        const label = SES.i18n.t(task.status === 'IN_PROGRESS' ? 'lifecycle.dual.button.open' : 'lifecycle.dual.button.history');
        return `<button type="button" class="btn btn-sm ${task.status === 'IN_PROGRESS' ? 'btn-success' : 'btn-outline-secondary'}" onclick="SES.lifecycleDual.open(this)" data-task-id="${SES.escapeHtml(String(task.id))}" data-task-name="${SES.escapeHtml(task.taskName || '')}"><i class="bi bi-people me-1"></i>${SES.escapeHtml(label)}</button>`;
    },

    /** イベント台帳の表示名（#349。内部コード・内部IDをそのまま出さない。未知のcodeはcodeへfallback）。 */
    eventLabel: function(prefix, code) {
        if (!code || code === 'null' || code === '-') return '-';
        return SES.i18n.t(prefix + code, code);
    },

    /** イベント詳細JSONを項目名付きの読める形にする（内部IDだけの項目は出さない）。 */
    eventDetailsLabel: function(detailsJson) {
        if (!detailsJson) return '-';
        let details;
        try {
            details = JSON.parse(detailsJson);
        } catch (e) {
            // 壊れたJSON（legacy行）を生のまま出すと、隠蔽項目（内部ID等）まで漏れるため出さない
            return '-';
        }
        if (!details || typeof details !== 'object' || Array.isArray(details)) return '-';
        const hiddenKeys = ['approvalRequestId', 'submissionId', 'confirmationId'];
        const parts = [];
        Object.keys(details).forEach(key => {
            if (hiddenKeys.includes(key)) return;
            const label = SES.i18n.t('lifecycle.event.detail.' + key, key);
            const value = details[key];
            if (value === true) {
                parts.push(label);
            } else if (typeof value === 'string' || typeof value === 'number') {
                if (value !== '') parts.push(label + ': ' + value);
            }
        });
        return parts.length > 0 ? parts.join(' / ') : '-';
    },

    renderEvents: function(events) {
        const tbody = document.getElementById('eventsTableBody');
        if (!tbody) return;
        if (events.length === 0) {
            tbody.innerHTML = '<tr><td colspan="5" class="text-center py-3 text-muted">' + this.msg('lifecycle.detail.noEvents', '履歴はありません') + '</td></tr>';
            return;
        }

        let html = '';
        events.forEach(e => {
            const time = e.occurredAt ? e.occurredAt.replace('T', ' ').substring(0, 19) : '-';
            const actorName = e.actorName
                ? e.actorName + (e.actorRoleSnapshot ? '（' + e.actorRoleSnapshot + '）' : '')
                : this.eventLabel('lifecycle.event.actorType.', e.actorType || 'LEGACY_UNRESOLVED');
            const actor = SES.escapeHtml(actorName) + ' / '
                + SES.escapeHtml(this.eventLabel('lifecycle.event.source.', e.confirmationSource || 'LEGACY_UNRESOLVED'));
            // 担当変更の前後値は内部IDのため、labelが無ければ生ID・"null"を出さず「-」にする
            const reassigned = e.eventType === 'TASK_REASSIGNED';
            const before = e.beforeStateLabel || (reassigned ? '-' : this.eventLabel('lifecycle.event.state.', e.beforeState));
            const after = e.afterStateLabel || (reassigned ? '-' : this.eventLabel('lifecycle.event.state.', e.afterState));
            const transition = (e.beforeState || e.afterState || e.beforeStateLabel || e.afterStateLabel)
                ? SES.escapeHtml(before) + ' → <strong class="text-theme">' + SES.escapeHtml(after) + '</strong>'
                : '-';
            const taskName = e.taskName
                ? '<div class="text-muted small">' + SES.escapeHtml(e.taskName) + '</div>' : '';

            html += `
                <tr>
                    <td class="ps-4 text-muted font-monospace small">${time}</td>
                    <td><span class="badge bg-tertiary border border-theme text-theme">${SES.escapeHtml(this.eventLabel('lifecycle.event.type.', e.eventType))}</span>${taskName}</td>
                    <td class="text-theme small">${actor}</td>
                    <td class="small">${transition}</td>
                    <td class="pe-4 text-muted small">${SES.escapeHtml(this.eventDetailsLabel(e.detailsJson))}</td>
                </tr>
            `;
        });
        tbody.innerHTML = html;
    },

    // ==========================================
    // 退社ゲート検証
    // ==========================================
    // 退職日より後に残っている面談を知らせる文（#1510）。残っていなければ空。
    remainingInterviewsText: function(gate) {
        const count = Number((gate && gate.remainingInterviewCount) || 0);
        return count > 0 ? SES.i18n.t('lifecycle.gate.remainingInterviews', [gate.resignationDate, count]) : '';
    },

    // 知らせるだけで、完了は止めない。面談の画面を開けない人には件数だけを出す。
    showRemainingInterviews: function(gate) {
        this.lastGate = gate;
        const box = document.getElementById('gateRemainingInterviews');
        if (!box) return;
        const text = this.remainingInterviewsText(gate);
        box.innerHTML = text ? SES.escapeHtml(text) + (SES.menu.can('interview')
            ? ` <a href="/interview" class="alert-link">${this.msg('lifecycle.gate.openInterviews', '面談・予定を開く')}</a>` : '') : '';
        box.classList.toggle('d-none', !text);
    },

    checkGate: async function() {
        if (!this.currentCaseId) return;
        try {
            const data = await SES.api.get(`/api/lifecycle/cases/${encodeURIComponent(this.currentCaseId)}/gate`);
            const badge = document.getElementById('gateStatusBadge');
            if (data.passed) {
                badge.innerHTML = '<span class="badge bg-success px-3 py-2 fs-6"><i class="bi bi-shield-check me-1"></i>' + this.msg('lifecycle.gate.passed', 'ゲート通過') + '</span>';
            } else {
                badge.innerHTML = '<span class="badge bg-danger px-3 py-2 fs-6"><i class="bi bi-shield-x me-1"></i>' + this.msg('lifecycle.gate.blocked', 'ゲート未通過') + '</span>';
            }
            document.getElementById('gateSummaryText').textContent = data.summary || '';
            this.showRemainingInterviews(data);

            // ゲート項目はAPIの items（code/name/passed/message/pendingConfirmation）で返る。
            // 「要確認」（自動処理の対象外で人の確認が要る項目。例: 紐付けの無いポータルユーザー）は通過扱いのまま警告色で示す。
            const list = document.getElementById('gateCriteriaList');
            const criteria = data.items || data.criteria;
            if (list && Array.isArray(criteria)) {
                let html = '';
                criteria.forEach(c => {
                    const pending = c.passed && c.pendingConfirmation;
                    let icon = '<i class="bi bi-x-circle-fill text-danger fs-5"></i>';
                    let border = 'border-danger';
                    if (pending) {
                        icon = '<i class="bi bi-exclamation-triangle-fill text-warning fs-5"></i>';
                        border = 'border-warning';
                    } else if (c.passed) {
                        icon = '<i class="bi bi-check-circle-fill text-success fs-5"></i>';
                        border = 'border-success';
                    }
                    const pendingIds = pending && Array.isArray(c.pendingPortalUserIds) && c.pendingPortalUserIds.length > 0
                        ? `<div class="text-warning small">${SES.escapeHtml(SES.i18n.t('lifecycle.gate.pendingPortalUsers', [c.pendingPortalUserIds.join(', ')]))}</div>`
                        : '';
                    html += `
                        <div class="col-md-6">
                            <div class="p-2 border ${border} rounded bg-card d-flex align-items-center gap-3">
                                <div>${icon}</div>
                                <div>
                                    <div class="text-theme small fw-bold">${SES.escapeHtml(c.name || c.criterionName || c.code || '')}</div>
                                    <div class="text-muted small">${SES.escapeHtml(c.message || c.detail || '')}</div>
                                    ${pendingIds}
                                </div>
                            </div>
                        </div>
                    `;
                });
                list.innerHTML = html;
            }
        } catch (e) {
            console.error(e);
            console.error(e.message || 'ゲート情報の取得に失敗しました');
        }
    },

    // ==========================================
    // タスク操作
    // ==========================================
    startTask: async function(taskId) {
        try {
            await SES.api.post(`/api/lifecycle/tasks/${encodeURIComponent(taskId)}/start`, {});
            SES.toast.success(SES.i18n.t('lifecycle.taskStart.done', 'タスクを開始しました'));
            await this.loadDetail(this.currentCaseId);
        } catch (e) {
            console.error(e);
            console.error(e.message || 'タスク開始に失敗しました');
        }
    },

    openCompleteModal: function(buttonOrTaskId, evidenceType) {
        const taskId = buttonOrTaskId && buttonOrTaskId.dataset
            ? buttonOrTaskId.dataset.taskId
            : buttonOrTaskId;
        if (buttonOrTaskId && buttonOrTaskId.dataset) {
            evidenceType = buttonOrTaskId.dataset.evidenceType;
        }
        document.getElementById('completeTaskId').value = taskId;
        document.getElementById('completeEvidenceType').value = evidenceType || 'NONE';
        document.getElementById('completeComment').value = '';
        this.resetEvidenceDocuments();
        this.resetEvidenceVersions();
        const evSection = document.getElementById('evidenceSection');
        if (evidenceType === 'DOCUMENT_LINK') {
            evSection.style.display = 'block';
            this.loadEvidenceDocuments(taskId);
        } else {
            evSection.style.display = 'none';
        }
        new bootstrap.Modal(document.getElementById('completeTaskModal')).show();
    },

    // ==========================================
    // 証跡書類・版の選択
    // #562: 数値の文書ID手入力ではなく、案件の要員に紐付いた登録済み書類を名称から選ばせる。
    // 版を固定しない証跡はサーバーが400で拒否するため、ウイルス検査済み（CLEAN）の版から選ばせて版IDを送る。
    // ==========================================
    resetEvidenceDocuments: function() {
        this.evidenceDocumentsRequestSeq++;
        const select = document.getElementById('completeDocumentId');
        if (!select) return;
        select.innerHTML = '<option value="">'
            + SES.escapeHtml(SES.i18n.t('lifecycle.my.documentPlaceholder', '書類を選択してください')) + '</option>';
        select.disabled = true;
    },

    loadEvidenceDocuments: async function(taskId) {
        const select = document.getElementById('completeDocumentId');
        if (!select) return;
        const seq = ++this.evidenceDocumentsRequestSeq;
        const isCurrent = () => {
            if (seq !== this.evidenceDocumentsRequestSeq) return false;
            const taskEl = document.getElementById('completeTaskId');
            return !taskEl || !taskEl.value || String(taskEl.value) === String(taskId);
        };
        try {
            const documents = (await SES.api.get(
                `/api/lifecycle/tasks/${encodeURIComponent(taskId)}/evidence-documents`)) || [];
            if (!isCurrent()) return;
            this.renderEvidenceDocuments(select, documents);
        } catch (e) {
            console.error(e);
            if (!isCurrent()) return;
            this.renderEvidenceDocuments(select, []);
        }
    },

    renderEvidenceDocuments: function(select, documents) {
        if (!select) return;
        if (!documents || documents.length === 0) {
            select.innerHTML = '<option value="">'
                + SES.escapeHtml(SES.i18n.t('lifecycle.detail.evidenceDocumentNone',
                    '選択できる書類がありません（文書管理で対象要員に書類を登録してください）')) + '</option>';
            select.disabled = true;
            return;
        }
        select.innerHTML = '<option value="">'
            + SES.escapeHtml(SES.i18n.t('lifecycle.my.documentPlaceholder', '書類を選択してください')) + '</option>'
            + documents.map(d => {
                const label = d.documentNo ? `${d.title || ''}（${d.documentNo}）` : (d.title || '');
                return `<option value="${SES.escapeHtml(String(d.id))}">${SES.escapeHtml(label)}</option>`;
            }).join('');
        select.disabled = false;
    },

    resetEvidenceVersions: function() {
        this.evidenceVersionsRequestSeq++;
        const select = document.getElementById('completeDocumentVersionId');
        if (!select) return;
        select.innerHTML = '<option value="">'
            + SES.escapeHtml(SES.i18n.t('lifecycle.my.versionPlaceholder', '書類を選んで版を読み込んでください')) + '</option>';
        select.disabled = true;
    },

    loadEvidenceVersions: async function() {
        const taskId = document.getElementById('completeTaskId').value;
        const docId = document.getElementById('completeDocumentId').value;
        const select = document.getElementById('completeDocumentVersionId');
        if (!docId) {
            SES.lifecycle.resetEvidenceVersions();
            return;
        }
        const seq = ++SES.lifecycle.evidenceVersionsRequestSeq;
        const isCurrent = () => {
            if (seq !== SES.lifecycle.evidenceVersionsRequestSeq) return false;
            const taskEl = document.getElementById('completeTaskId');
            const docEl = document.getElementById('completeDocumentId');
            return !!taskEl && !!docEl
                && String(taskEl.value) === String(taskId)
                && String(docEl.value) === String(docId);
        };
        try {
            const versions = (await SES.api.get(
                `/api/lifecycle/tasks/${encodeURIComponent(taskId)}/evidence-versions`,
                { documentId: parseInt(docId, 10) })) || [];
            if (!isCurrent()) return;
            SES.lifecycle.renderEvidenceVersions(select, versions);
        } catch (e) {
            console.error(e);
            if (!isCurrent()) return;
            SES.lifecycle.resetEvidenceVersions();
        }
    },

    renderEvidenceVersions: function(select, versions) {
        if (!select) return;
        if (versions.length === 0) {
            select.innerHTML = '<option value="">'
                + SES.escapeHtml(SES.i18n.t('lifecycle.my.versionNone', '選択できる版がありません（ウイルス検査済みの版がありません）'))
                + '</option>';
            select.disabled = true;
            return;
        }
        select.innerHTML = versions.map(v => {
            const registered = v.createdAt ? String(v.createdAt).replace('T', ' ').substring(0, 16) : '-';
            return `<option value="${SES.escapeHtml(String(v.id))}">${SES.escapeHtml(SES.i18n.t('lifecycle.my.versionOption', [String(v.versionNo), registered]))}</option>`;
        }).join('');
        select.disabled = false;
    },

    submitCompleteTask: async function() {
        const taskId = document.getElementById('completeTaskId').value;
        const comment = document.getElementById('completeComment').value;
        const docId = document.getElementById('completeDocumentId').value;
        const versionSelect = document.getElementById('completeDocumentVersionId');
        const versionId = versionSelect && !versionSelect.disabled ? versionSelect.value : '';

        if (document.getElementById('completeEvidenceType').value === 'COMMENT' && !comment.trim()) {
            SES.toast.warning(SES.i18n.t('lifecycle.complete.commentRequired'));
            return;
        }
        if (document.getElementById('completeEvidenceType').value === 'DOCUMENT_LINK' && !docId) {
            SES.toast.warning(SES.i18n.t('lifecycle.detail.evidenceDocumentRequired', '証跡にする書類を選択してください'));
            return;
        }
        if (docId && !versionId) {
            SES.toast.warning(SES.i18n.t('lifecycle.detail.evidenceVersionRequired', '証跡にする版を選択してください'));
            return;
        }

        const payload = {
            completionComment: comment || undefined,
            documentId: docId ? parseInt(docId, 10) : undefined,
            documentVersionId: docId && versionId ? parseInt(versionId, 10) : undefined
        };

        try {
            await SES.api.post(`/api/lifecycle/tasks/${encodeURIComponent(taskId)}/complete`, payload);
            SES.toast.success(SES.i18n.t('lifecycle.complete.done', 'タスクを完了しました'));
            bootstrap.Modal.getInstance(document.getElementById('completeTaskModal')).hide();
            await this.loadDetail(this.currentCaseId);
        } catch (e) {
            console.error(e);
            console.error(e.message || 'タスク完了に失敗しました');
        }
    },

    openWaiveModal: function(taskId) {
        document.getElementById('waiveTaskId').value = taskId;
        document.getElementById('waiveReason').value = '';
        document.getElementById('waiveRiskOwner').value = '';
        document.getElementById('waiveRemedyDeadline').value = '';
        const approvalSelect = document.getElementById('waiveApprovalId');
        approvalSelect.value = '';
        // 承認済みの例外申請は申請番号で選ばせる（#1746。数値IDの手入力をやめる）。
        // 先頭の案内optionだけを残して、このタスク宛ての承認済み申請を並べる。
        while (approvalSelect.options.length > 1) approvalSelect.remove(1);
        SES.api.get('/api/lifecycle/tasks/' + encodeURIComponent(taskId) + '/waive-approvals')
            .then(function(options) {
                // 応答を待つ間に別タスクで開き直していたら、前のタスクの申請を混ぜない。
                if (document.getElementById('waiveTaskId').value !== String(taskId)) return;
                (options || []).forEach(function(option) {
                    const el = document.createElement('option');
                    el.value = option.id;
                    el.textContent = option.name || '';
                    approvalSelect.appendChild(el);
                });
            })
            .catch(function(e) {
                console.error(e);
                if (document.getElementById('waiveTaskId').value !== String(taskId)) return;
                // 取得できなかったことを黙って空の選択肢にしない。共通APIが既に出した
                // 同じ文言のトーストは SES.toast 側で重複が抑えられる。
                SES.toast.error(SES.errorText(e, SES.i18n.t('error.getDataFailed')));
            });
        new bootstrap.Modal(document.getElementById('waiveTaskModal')).show();
    },

    /** 例外申請の作成（#350。対象タスクを指定して申請し、承認後に免除が適用される）。 */
    submitWaiveExceptionRequest: async function() {
        const taskId = document.getElementById('waiveTaskId').value;
        const reason = document.getElementById('waiveReason').value.trim();
        const riskOwner = document.getElementById('waiveRiskOwner').value.trim();
        const remedyDeadline = document.getElementById('waiveRemedyDeadline').value;
        if (!reason || !riskOwner || !remedyDeadline) {
            SES.toast.warning(SES.i18n.t('lifecycle.waive.requestInputRequired'));
            return;
        }
        try {
            const created = await SES.api.post(
                `/api/lifecycle/tasks/${encodeURIComponent(taskId)}/waive-exception-request`,
                { reason: reason, riskOwner: riskOwner, remedyDeadline: remedyDeadline });
            SES.toast.success(SES.i18n.t('lifecycle.waive.requestCreated')
                + (created && created.requestNo ? '（' + created.requestNo + '）' : ''));
            bootstrap.Modal.getInstance(document.getElementById('waiveTaskModal')).hide();
            await this.loadDetail(this.currentCaseId);
        } catch (e) {
            console.error(e);
            console.error(e.message || '例外申請の作成に失敗しました');
        }
    },

    submitWaiveTask: async function() {
        const taskId = document.getElementById('waiveTaskId').value;
        const reason = document.getElementById('waiveReason').value;
        const approvalId = document.getElementById('waiveApprovalId').value;

        if (!reason) {
            SES.toast.warning(SES.i18n.t('lifecycle.waive.reasonRequired', '免除理由を入力してください'));
            return;
        }

        const payload = {
            reason: reason,
            approvalRequestId: approvalId ? parseInt(approvalId, 10) : undefined
        };

        try {
            await SES.api.post(`/api/lifecycle/tasks/${encodeURIComponent(taskId)}/waive`, payload);
            SES.toast.success(SES.i18n.t('lifecycle.waive.done', 'タスクを免除しました'));
            bootstrap.Modal.getInstance(document.getElementById('waiveTaskModal')).hide();
            await this.loadDetail(this.currentCaseId);
        } catch (e) {
            console.error(e);
            console.error(e.message || 'タスク免除に失敗しました');
        }
    },

    openReassignModal: function(taskId) {
        document.getElementById('reassignTaskId').value = taskId;
        document.getElementById('reassignReason').value = '';
        this.loadReassignCandidates(this.engineerAssignable((this.tasksById || {})[String(taskId)]));
        new bootstrap.Modal(document.getElementById('reassignTaskModal')).show();
    },

    /**
     * 担当変更の候補（RB-POSTLAUNCH B-2。以前は利用者IDの数値を直接入力させていた）。
     * 候補は組織管理の所属登録と同じ /api/autocomplete/assignable-users（自tenantの有効な利用者を照会者の組織scopeで
     * 絞ったもの。氏名・username・roleだけを返す）。受付の可否はサーバーが判定する。
     * 社内専用（本人非公開）のタスクには要員を候補に出さない（サーバーも同じ規則で拒否する。RB-POSTLAUNCH review P3-8）。
     */
    loadReassignCandidates: async function(engineerAllowed) {
        const select = document.getElementById('reassignUserId');
        select.disabled = true;
        select.innerHTML = `<option value="">${SES.escapeHtml(SES.i18n.t('common.loading'))}</option>`;
        let users = [];
        try {
            users = (await SES.api.get('/api/autocomplete/assignable-users')) || [];
        } catch (e) {
            console.error(e);
            select.innerHTML = `<option value="">${SES.escapeHtml(SES.i18n.t('lifecycle.reassign.loadFailed'))}</option>`;
            return;
        }
        this.renderReassignCandidates(select, users, engineerAllowed);
    },

    /**
     * 要員ロールの利用者へ割り当ててよいタスクか（本人公開のタスクだけ）。社内専用のタスクを要員へ割り当てると、期日の通知等で
     * タスク名・案件titleが本人側へ渡る。タスクが分からなければ割り当てない側に倒す。
     */
    engineerAssignable: function(task) {
        return Boolean(task) && Number(task.isEngineerVisible) === 1;
    },

    renderReassignCandidates: function(select, users, engineerAllowed) {
        const usable = (users || []).filter(u => u && u.id && (engineerAllowed === true || u.role !== '要員'));
        if (usable.length === 0) {
            select.innerHTML = `<option value="">${SES.escapeHtml(SES.i18n.t('lifecycle.reassign.empty'))}</option>`;
            select.disabled = true;
            return;
        }
        let html = `<option value="">${SES.escapeHtml(SES.i18n.t('lifecycle.reassign.placeholder'))}</option>`;
        usable.forEach(u => {
            const name = u.realName || u.username || String(u.id);
            // 氏名があれば username も添えて同姓同名を見分ける。氏名が無ければ名前の位置に username を出す
            const detail = [u.realName ? u.username : null, u.role].filter(Boolean).join(' / ');
            const label = detail ? `${name} (${detail})` : name;
            html += `<option value="${SES.escapeHtml(String(u.id))}">${SES.escapeHtml(label)}</option>`;
        });
        select.innerHTML = html;
        select.disabled = false;
    },

    submitReassignTask: async function() {
        const taskId = document.getElementById('reassignTaskId').value;
        const userId = document.getElementById('reassignUserId').value;
        const reason = document.getElementById('reassignReason').value;

        if (!userId) {
            SES.toast.warning(SES.i18n.t('lifecycle.reassign.placeholder'));
            return;
        }

        const payload = {
            newAssigneeUserId: parseInt(userId, 10),
            reason: reason || undefined
        };

        try {
            await SES.api.post(`/api/lifecycle/tasks/${encodeURIComponent(taskId)}/reassign`, payload);
            SES.toast.success(SES.i18n.t('lifecycle.reassign.done', 'タスク担当者を変更しました'));
            bootstrap.Modal.getInstance(document.getElementById('reassignTaskModal')).hide();
            await this.loadDetail(this.currentCaseId);
        } catch (e) {
            console.error(e);
            console.error(e.message || '担当者変更に失敗しました');
        }
    },

    // ==========================================
    // 案件状態遷移 (保留 / 再開 / 完了 / 中止)
    // ==========================================
    promptHoldCase: function() {
        Swal.fire({
            title: SES.i18n.t('lifecycle.hold.title', '案件を保留にしますか？'),
            input: 'text',
            inputPlaceholder: SES.i18n.t('lifecycle.hold.reasonPlaceholder', '保留理由を入力してください'),
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('lifecycle.hold.confirm', '保留にする'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
            customClass: { popup: 'bg-card text-theme' }
        }).then(async (result) => {
            if (result.isConfirmed) {
                try {
                    await SES.api.post(`/api/lifecycle/cases/${encodeURIComponent(this.currentCaseId)}/hold`, { reason: result.value || '' });
                    SES.toast.success(SES.i18n.t('lifecycle.hold.done', '案件を保留にしました'));
                    await this.loadDetail(this.currentCaseId);
                } catch (e) {
                    console.error(e);
                    console.error(e.message || '案件の保留に失敗しました');
                }
            }
        });
    },

    resumeCase: async function() {
        try {
            await SES.api.post(`/api/lifecycle/cases/${encodeURIComponent(this.currentCaseId)}/resume`, {});
            SES.toast.success(SES.i18n.t('lifecycle.resume.done', '案件を再開しました'));
            await this.loadDetail(this.currentCaseId);
        } catch (e) {
            console.error(e);
            console.error(e.message || '案件の再開に失敗しました');
        }
    },

    completeCase: async function() {
        const card = document.getElementById('resignationGateCard');
        const isResignation = !!card && card.style.display !== 'none';
        // 画面を開いてから面談が増減していることがあるため、確認を出す直前に数え直す。
        if (isResignation) await this.checkGate();
        const remaining = isResignation ? this.remainingInterviewsText(this.lastGate) : '';
        const text = SES.i18n.t('lifecycle.completeCase.text', 'すべての阻害タスクおよび退社ゲート条件が満たされている必要があります。');
        Swal.fire({
            title: SES.i18n.t('lifecycle.completeCase.title', '案件を完了確定しますか？'),
            text: remaining ? remaining + ' ' + text : text,
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('lifecycle.completeCase.confirm', '完了確定'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
            customClass: { popup: 'bg-card text-theme' }
        }).then(async (result) => {
            if (result.isConfirmed) {
                try {
                    await SES.api.post(`/api/lifecycle/cases/${encodeURIComponent(this.currentCaseId)}/complete`, {});
                    SES.toast.success(SES.i18n.t('lifecycle.completeCase.done', '案件を正常に完了しました'));
                    await this.loadDetail(this.currentCaseId);
                } catch (e) {
                    console.error(e);
                    console.error(e.message || '案件の完了に失敗しました');
                }
            }
        });
    },

    promptCancelCase: function() {
        Swal.fire({
            title: SES.i18n.t('lifecycle.cancel.title'),
            text: SES.i18n.t('lifecycle.cancel.text'),
            input: 'text',
            inputPlaceholder: SES.i18n.t('lifecycle.cancel.reasonPlaceholder'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('lifecycle.cancel.confirm'),
            cancelButtonText: SES.i18n.t('common.cancel'),
            confirmButtonColor: '#dc3545',
            customClass: { popup: 'bg-card text-theme' }
        }).then(async (result) => {
            if (result.isConfirmed) {
                try {
                    await SES.api.post(`/api/lifecycle/cases/${encodeURIComponent(this.currentCaseId)}/cancel`, { reason: result.value || '' });
                    SES.toast.success(SES.i18n.t('lifecycle.cancel.done'));
                    await this.loadDetail(this.currentCaseId);
                } catch (e) {
                    console.error(e);
                    console.error(e.message || '案件の中止に失敗しました');
                }
            }
        });
    },

    // ==========================================
    // テンプレート管理
    // ==========================================
    loadTemplates: async function() {
        try {
            const templates = (await SES.api.get('/api/lifecycle/templates')) || [];
            this.renderTemplates(templates);
        } catch (e) {
            console.error(e);
            console.error(e.message || 'テンプレート一覧の取得に失敗しました');
        }
    },

    /** テンプレート種別の表示名（#348。内部コードをそのまま出さない。未知のcodeはcodeへfallbackする）。 */
    templateTypeLabel: function(templateType) {
        const code = templateType || '';
        return code ? SES.i18n.t('lifecycle.templateType.' + code, code) : '';
    },

    renderTemplates: function(templates) {
        // テンプレートの改定・無効化は管理者・HRのみ（#1194）。
        const canWriteTemplate = document.getElementById('lifecycle-template-write-permission') !== null;
        const tbody = document.getElementById('templatesTableBody');
        if (!tbody) return;
        if (templates.length === 0) {
            tbody.innerHTML = '<tr><td colspan="7" class="text-center py-4 text-muted">' + this.msg('lifecycle.templates.empty', 'テンプレートはありません') + '</td></tr>';
            return;
        }

        let html = '';
        templates.forEach(tpl => {
            const statusBadge = tpl.status === 'ACTIVE'
                ? `<span class="badge bg-success">${this.msg('lifecycle.templates.status.ACTIVE', '有効')}</span>`
                : `<span class="badge bg-secondary">${this.msg('lifecycle.templates.status.INACTIVE', '無効')}</span>`;

            html += `
                <tr>
                    <td class="ps-4 fw-bold text-theme">${SES.escapeHtml(tpl.name || '')}</td>
                    <td><span class="badge bg-info text-dark">${SES.escapeHtml(this.templateTypeLabel(tpl.templateType))}</span></td>
                    <td class="font-monospace text-theme">v${tpl.versionNo}</td>
                    <td class="text-muted small">${SES.escapeHtml(tpl.validFrom || '-')}</td>
                    <td class="text-theme text-end tabular-nums text-nowrap">${SES.escapeHtml(SES.i18n.t('lifecycle.templates.taskCountValue', [tpl.taskCount !== undefined ? tpl.taskCount : (tpl.tasks ? tpl.tasks.length : 0)]))}</td>
                    <td>${statusBadge}</td>
                    <td class="text-end pe-4">
                        <div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                            ${canWriteTemplate ? `<button type="button" class="btn btn-sm btn-outline-primary" onclick="SES.lifecycle.openTemplateModal(${tpl.id})" title="${this.msg('lifecycle.templates.reviseTitle', 'テンプレートを改定')}" aria-label="${this.msg('lifecycle.templates.reviseTitle', 'テンプレートを改定')}">
                                <i class="bi bi-pencil me-1"></i>${this.msg('lifecycle.templates.revise', '改定')}
                            </button>
                            <button type="button" class="btn btn-sm btn-outline-secondary" onclick="SES.lifecycle.toggleTemplateStatus(${tpl.id}, '${tpl.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'}')">
                                ${tpl.status === 'ACTIVE' ? this.msg('lifecycle.templates.deactivate', '無効化') : this.msg('lifecycle.templates.activate', '有効化')}
                            </button>` : ''}
                        </div>
                    </td>
                </tr>
            `;
        });
        tbody.innerHTML = html;
    },

    toggleTemplateStatus: async function(templateId, newStatus) {
        try {
            await SES.api.post(`/api/lifecycle/templates/${encodeURIComponent(templateId)}/toggle-status`, { status: newStatus });
            SES.toast.success(SES.i18n.t('lifecycle.templates.statusUpdated', 'ステータスを更新しました'));
            await this.loadTemplates();
        } catch (e) {
            console.error(e);
            console.error(e.message || 'ステータスの更新に失敗しました');
        }
    },

    openTemplateModal: async function(id) {
        const form = document.getElementById('templateForm');
        if (!form) return;

        form.reset();
        document.getElementById('templateId').value = id || '';
        document.getElementById('templateModalTitle').textContent = id
            ? SES.i18n.t('lifecycle.templates.modal.revise', 'テンプレート改定')
            : SES.i18n.t('lifecycle.templates.modal.new', 'テンプレート新規作成');
        document.getElementById('templateSaveButton').textContent = id
            ? SES.i18n.t('lifecycle.templates.saveRevision', '改定して保存')
            : SES.i18n.t('lifecycle.templates.create', '作成');
        document.getElementById('templateType').disabled = Boolean(id);
        document.getElementById('templateTasks').replaceChildren();
        this.onTemplateTypeChange();

        if (id) {
            try {
                const template = await SES.api.get(`/api/lifecycle/templates/${encodeURIComponent(id)}`);
                this.fillTemplateForm(template);
            } catch (e) {
                console.error(e);
                console.error(e.message || 'テンプレート詳細の取得に失敗しました');
                return;
            }
        } else {
            document.getElementById('templateValidFrom').value = SES.util.getLocalDateString();
            this.addTemplateTask();
        }

        bootstrap.Modal.getOrCreateInstance(document.getElementById('templateModal')).show();
    },

    /**
     * 退社を選んだら必須タスクを最初から入れる（#1072）。RESIGN_ASSET_RETURN と
     * RESIGN_DOC_RETENTION が無い退社テンプレートは退社ゲートで必ず止まるため、
     * 保存の前に画面でも分かるようにし、推奨の RESIGN_EXPENSE_SETTLE も一緒に入れる。
     * 既に入っているコードは重ねて入れない。空の行は必須タスクで埋める。
     */
    onTemplateTypeChange: function() {
        const type = document.getElementById('templateType');
        const help = document.getElementById('resignationRequiredTasksHelp');
        const isResignation = type && type.value === 'RESIGNATION';
        if (help) help.classList.toggle('d-none', !isResignation);
        if (!isResignation) return;
        const required = [
            { taskCode: 'RESIGN_ASSET_RETURN', nameKey: 'lifecycle.templates.task.resignAssetReturn', fallback: '貸与資産の返却', sortOrder: 10 },
            { taskCode: 'RESIGN_EXPENSE_SETTLE', nameKey: 'lifecycle.templates.task.resignExpenseSettle', fallback: '未精算経費の精算', sortOrder: 20 },
            { taskCode: 'RESIGN_DOC_RETENTION', nameKey: 'lifecycle.templates.task.resignDocRetention', fallback: '退社関連文書の保管', sortOrder: 30 }
        ];
        const existingCodes = Array.from(document.querySelectorAll('.template-task-row .task-code'))
            .map(input => input.value.trim());
        required.filter(task => !existingCodes.includes(task.taskCode)).forEach(task => {
            const blankRow = Array.from(document.querySelectorAll('.template-task-row'))
                .find(row => !row.querySelector('.task-code').value.trim()
                    && !row.querySelector('.task-name').value.trim());
            if (blankRow) blankRow.remove();
            this.addTemplateTask({
                taskCode: task.taskCode,
                taskName: SES.i18n.t(task.nameKey, task.fallback),
                assigneeRule: 'ROLE',
                assigneeRuleValue: 'HR',
                isMandatory: 1,
                isBlocking: 1,
                sortOrder: task.sortOrder
            });
        });
    },

    fillTemplateForm: function(template) {
        document.getElementById('templateType').value = template.templateType || '';
        document.getElementById('templateName').value = template.name || '';
        document.getElementById('templateDescription').value = template.description || '';
        document.getElementById('templateValidFrom').value = template.validFrom || '';
        document.getElementById('templateValidTo').value = template.validTo || '';
        (template.tasks || []).forEach(task => this.addTemplateTask(task));
        if (!template.tasks || template.tasks.length === 0) this.addTemplateTask();
        // 改定でも退社の必須タスクの案内を出し、欠けていれば補って保存できるようにする（#1072）。
        this.onTemplateTypeChange();
    },

    addTemplateTask: function(task = {}) {
        const row = document.createElement('div');
        row.className = 'template-task-row border-theme rounded p-3 mb-2';
        const m = (key, fallback) => this.msg(key, fallback);
        const blankTitle = m('lifecycle.templates.task.blankTitle', '空白だけでは入力できません');
        row.innerHTML = `
            <div class="d-flex justify-content-between align-items-center mb-2">
                <span class="fw-bold">${m('lifecycle.templates.task.heading', 'タスク')}</span>
                <button type="button" class="btn btn-sm btn-outline-danger remove-template-task" title="${m('lifecycle.templates.task.remove', 'タスクを削除')}" aria-label="${m('lifecycle.templates.task.remove', 'タスクを削除')}"><i class="bi bi-trash"></i></button>
            </div>
            <div class="row g-2">
                <div class="col-md-3"><label class="form-label small">${m('lifecycle.templates.task.code', 'コード')}</label><input class="form-control form-control-sm border-theme task-code" maxlength="50" required pattern=".*\\S.*" title="${blankTitle}"></div>
                <div class="col-md-5"><label class="form-label small">${m('lifecycle.task.name', 'タスク名')}</label><input class="form-control form-control-sm border-theme task-name" maxlength="100" required pattern=".*\\S.*" title="${blankTitle}"></div>
                <div class="col-md-2"><label class="form-label small">${m('lifecycle.templates.task.dueDays', '期限（日）')}</label><input type="number" class="form-control form-control-sm border-theme task-due-days" step="1" min="-365" max="365" title="${m('lifecycle.templates.task.dueDaysTitle', '基準日からの相対日数（負の値は基準日より前）')}"></div>
                <div class="col-md-2"><label class="form-label small">${m('lifecycle.templates.task.sortOrder', '並び順')}</label><input type="number" class="form-control form-control-sm border-theme task-sort-order" min="0"></div>
                <div class="col-md-6"><label class="form-label small">${m('lifecycle.templates.field.description', '説明')}</label><input class="form-control form-control-sm border-theme task-description" maxlength="2000"></div>
                <div class="col-md-3"><label class="form-label small">${m('lifecycle.templates.task.assigneeRule', '担当ルール')}</label><select class="form-select form-select-sm border-theme task-assignee-rule"></select></div>
                <div class="col-md-3"><label class="form-label small">${m('lifecycle.templates.task.assigneeValue', '担当値')}</label><input class="form-control form-control-sm border-theme task-assignee-value" maxlength="100"></div>
                <div class="col-md-4"><label class="form-label small">${m('lifecycle.detail.col.evidenceType', '証跡種別')}</label><select class="form-select form-select-sm border-theme task-evidence-type"><option value="NONE">${m('lifecycle.evidenceType.NONE', 'なし')}</option><option value="COMMENT">${m('lifecycle.evidenceType.COMMENT', 'コメント')}</option><option value="DOCUMENT_LINK">${m('lifecycle.evidenceType.DOCUMENT_LINK', '書類リンク')}</option></select></div>
                <div class="col-md-8"><label class="form-label small">${m('lifecycle.templates.task.predecessors', '前提タスクコード（カンマ区切り）')}</label><input class="form-control form-control-sm border-theme task-predecessors"></div>
                <div class="col-12">
                    <label class="form-label small" data-target-employment-label>対象雇用形態</label>
                    <div class="d-flex flex-wrap gap-3 task-target-employment-types"></div>
                </div>
                <div class="col-12 d-flex flex-wrap gap-3">
                    <label class="form-check"><input type="checkbox" class="form-check-input task-mandatory" checked> ${m('lifecycle.templates.task.mandatory', '必須')}</label>
                    <label class="form-check"><input type="checkbox" class="form-check-input task-blocking" checked> ${m('lifecycle.task.blocking', '阻害')}</label>
                    <label class="form-check"><input type="checkbox" class="form-check-input task-engineer-visible" checked> ${m('lifecycle.templates.task.engineerVisible', '要員に公開')}</label>
                </div>
            </div>`;
        this.addDualEvidenceOption(row.querySelector('.task-evidence-type'), task.evidenceType);
        this.addAssigneeRuleOptions(row.querySelector('.task-assignee-rule'), task.assigneeRule);
        this.addTargetEmploymentTypeOptions(row, task.targetEmploymentTypes);
        const set = (selector, value) => { const element = row.querySelector(selector); if (element && value != null) element.value = value; };
        set('.task-code', task.taskCode || '');
        set('.task-name', task.taskName || '');
        set('.task-due-days', task.relativeDueDays == null ? 0 : task.relativeDueDays);
        set('.task-sort-order', task.sortOrder == null ? '' : task.sortOrder);
        set('.task-description', task.description || '');
        set('.task-assignee-rule', task.assigneeRule || 'APPLICANT');
        set('.task-assignee-value', task.assigneeRuleValue || '');
        set('.task-evidence-type', task.evidenceType || 'NONE');
        set('.task-predecessors', (task.predecessorTaskCodes || []).join(', '));
        row.querySelector('.task-mandatory').checked = task.isMandatory == null || task.isMandatory === 1;
        row.querySelector('.task-blocking').checked = task.isBlocking == null || task.isBlocking === 1;
        row.querySelector('.task-engineer-visible').checked = task.isEngineerVisible == null || task.isEngineerVisible === 1;
        row.querySelector('.remove-template-task').addEventListener('click', () => row.remove());
        document.getElementById('templateTasks').appendChild(row);
    },

    /**
     * 担当ルールは既知のルールだけを選択肢に出す（#343。自由入力で存在しないルールを保存させない）。
     * 既存の未知の値（検査より前の定義）は、改定で黙って別のルールへ変わらないよう「不明なルール」として残す。
     * そのまま保存するとサーバーが400を返すため、正しいルールへ選び直す必要がある。
     */
    addAssigneeRuleOptions: function(select, currentValue) {
        if (!select) return;
        const rules = ['APPLICANT', 'ROLE', 'SPECIFIC_USER', 'ORGANIZATION_MANAGER', 'PRIMARY_SALES', 'ENGINEER_SELF'];
        rules.forEach(rule => {
            const option = document.createElement('option');
            option.value = rule;
            option.textContent = SES.i18n.t('lifecycle.assigneeRule.' + rule, rule);
            select.appendChild(option);
        });
        if (currentValue && !rules.includes(currentValue)) {
            const option = document.createElement('option');
            option.value = currentValue;
            option.textContent = SES.i18n.t('lifecycle.assigneeRule.unknown', currentValue);
            select.appendChild(option);
        }
    },

    /**
     * 対象雇用形態（正社員・契約社員・BP）の複数選択欄を作る（#352）。未選択は全形態（nullで送る）。
     * 既存の未知の値は、改定で黙って消えないよう選択済みのまま残す（そのまま保存するとサーバーが400を返す）。
     */
    addTargetEmploymentTypeOptions: function(row, currentValue) {
        const container = row.querySelector('.task-target-employment-types');
        if (!container) return;
        const label = row.querySelector('[data-target-employment-label]');
        if (label) label.textContent = SES.i18n.t('lifecycle.template.targetEmploymentTypes', '対象雇用形態（未選択の場合は全形態）');
        const known = [
            { value: '正社員', labelKey: 'enum.employmentType.regular' },
            { value: '契約社員', labelKey: 'enum.employmentType.contract' },
            { value: 'BP', labelKey: 'enum.employmentType.bp' }
        ];
        const selected = (currentValue || '').split(',').map(value => value.trim()).filter(Boolean);
        const values = known.map(item => item.value).concat(selected.filter(value => !known.some(item => item.value === value)));
        values.forEach(value => {
            const item = known.find(entry => entry.value === value);
            const wrapper = document.createElement('label');
            wrapper.className = 'form-check';
            const checkbox = document.createElement('input');
            checkbox.type = 'checkbox';
            checkbox.className = 'form-check-input task-employment-type';
            checkbox.value = value;
            checkbox.checked = selected.includes(value);
            wrapper.appendChild(checkbox);
            wrapper.appendChild(document.createTextNode(' ' + (item ? SES.i18n.t(item.labelKey, value) : value)));
            container.appendChild(wrapper);
        });
    },

    /**
     * 証跡種別「二者確認」は子スイッチONのときだけ選べる（テンプレートが #dualEvidenceOptionTemplate を描画する）。
     * 選択肢に無い既存の値（OFF中のDUAL、開発seedのSYSTEM_CHECK・SELF_DECLARATION等）は、改定で値を失わない
     * （空の値を送らない）よう残す。DUALはOFF中なら「無効」と示す。保存の可否（許可値一覧・スイッチ）はサーバーが判定する。
     */
    addDualEvidenceOption: function(select, currentValue) {
        if (!select) return;
        const optionTemplate = document.getElementById('dualEvidenceOptionTemplate');
        if (optionTemplate && optionTemplate.content) {
            select.appendChild(optionTemplate.content.cloneNode(true));
        }
        if (currentValue && !Array.from(select.options).some(option => option.value === currentValue)) {
            const option = document.createElement('option');
            option.value = currentValue;
            option.textContent = currentValue === 'DUAL_CONFIRMATION'
                ? SES.i18n.t('lifecycle.dual.evidenceOptionDisabled')
                : currentValue;
            select.appendChild(option);
        }
    },

    saveTemplate: async function() {
        const form = document.getElementById('templateForm');
        if (!form.checkValidity()) {
            form.reportValidity();
            return;
        }
        const id = document.getElementById('templateId').value;
        const tasks = Array.from(document.querySelectorAll('.template-task-row')).map((row, index) => ({
            taskCode: row.querySelector('.task-code').value.trim(),
            taskName: row.querySelector('.task-name').value.trim(),
            description: row.querySelector('.task-description').value.trim() || null,
            relativeDueDays: Number(row.querySelector('.task-due-days').value || 0),
            assigneeRule: row.querySelector('.task-assignee-rule').value.trim() || 'APPLICANT',
            assigneeRuleValue: row.querySelector('.task-assignee-value').value.trim() || null,
            isMandatory: row.querySelector('.task-mandatory').checked ? 1 : 0,
            isBlocking: row.querySelector('.task-blocking').checked ? 1 : 0,
            evidenceType: row.querySelector('.task-evidence-type').value,
            isEngineerVisible: row.querySelector('.task-engineer-visible').checked ? 1 : 0,
            targetEmploymentTypes: Array.from(row.querySelectorAll('.task-employment-type:checked')).map(checkbox => checkbox.value).join(',') || null,
            sortOrder: Number(row.querySelector('.task-sort-order').value || ((index + 1) * 10)),
            predecessorTaskCodes: row.querySelector('.task-predecessors').value.split(',').map(value => value.trim()).filter(Boolean)
        }));
        const payload = {
            templateType: document.getElementById('templateType').value,
            name: document.getElementById('templateName').value.trim(),
            description: document.getElementById('templateDescription').value.trim() || null,
            validFrom: document.getElementById('templateValidFrom').value,
            validTo: document.getElementById('templateValidTo').value || null,
            tasks: tasks
        };
        try {
            if (id) {
                await SES.api.put(`/api/lifecycle/templates/${encodeURIComponent(id)}`, payload);
            } else {
                await SES.api.post('/api/lifecycle/templates', payload);
            }
            SES.toast.success(id
                ? SES.i18n.t('lifecycle.templates.revised', 'テンプレートを改定しました')
                : SES.i18n.t('lifecycle.templates.created', 'テンプレートを作成しました'));
            bootstrap.Modal.getInstance(document.getElementById('templateModal')).hide();
            await this.loadTemplates();
        } catch (e) {
            console.error(e);
            console.error(e.message || 'テンプレートの保存に失敗しました');
        }
    }
};

$(document).ready(function() {
    SES.lifecycle.init();
});
