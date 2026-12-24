/**
 * 要員セルフサービス - マイライフサイクル JavaScript モジュール
 */
SES.myLifecycle = {
    currentCaseId: null,
    // 証跡書類・版候補の非同期競合対策の連番（select別）。新しい要求やモーダル開き直し
    // （reset）で進め、古い応答が別のタスク・書類の候補を描かないようにする。
    evidenceDocumentsRequestSeq: {},
    evidenceVersionsRequestSeq: {},

    init: function() {
        const container = document.querySelector('[data-case-id]');
        if (container) {
            this.currentCaseId = container.getAttribute('data-case-id');
            if (SES.lifecycleDual) {
                // 二者確認の提出後にタスク一覧を読み直す（本人画面に確認・差戻しの操作は無い）
                SES.lifecycleDual.onChanged = () => this.loadDetail(this.currentCaseId);
            }
            this.loadDetail(this.currentCaseId);
        } else if (document.getElementById('myCasesTableBody')) {
            this.loadCases();
            this.loadPendingTasks();
        }
    },

    // ==========================================
    // 案件一覧 & 未完了タスク一覧
    // ==========================================
    loadCases: async function() {
        try {
            const cases = (await SES.api.get('/api/my/lifecycle/cases')) || [];
            this.renderCases(cases);
        } catch (e) {
            console.error(e);
            if (e && e.notLinked) return; // #1192: 共通案内を表示済み
            const tbody = document.getElementById('myCasesTableBody');
            if (tbody) {
                tbody.innerHTML = '<tr><td colspan="5" class="text-center py-4 text-muted">'
                    + SES.escapeHtml(SES.i18n.t('lifecycle.my.loadFailed', '読み込みに失敗しました。再読み込みしてください。'))
                    + '</td></tr>';
            }
        }
    },

    renderCases: function(cases) {
        const tbody = document.getElementById('myCasesTableBody');
        if (!tbody) return;
        if (cases.length === 0) {
            tbody.innerHTML = '<tr><td colspan="5" class="text-center py-4 text-muted">' + SES.escapeHtml(SES.i18n.t('lifecycle.my.emptyCases', '手続き案件はありません')) + '</td></tr>';
            return;
        }

        const typeMap = {
            'JOIN': { label: SES.i18n.t('lifecycle.my.type.JOIN', '入社手続き'), class: 'bg-primary' },
            'ASSIGNMENT': { label: SES.i18n.t('lifecycle.my.type.ASSIGNMENT', '配属手続き'), class: 'bg-info text-dark' },
            'TRANSFER': { label: SES.i18n.t('lifecycle.my.type.TRANSFER', '異動手続き'), class: 'bg-secondary' },
            'LEAVE': { label: SES.i18n.t('lifecycle.my.type.LEAVE', '休職手続き'), class: 'bg-warning text-dark' },
            'REINSTATEMENT': { label: SES.i18n.t('lifecycle.my.type.REINSTATEMENT', '復職手続き'), class: 'bg-success' },
            'RESIGNATION': { label: SES.i18n.t('lifecycle.my.type.RESIGNATION', '退社手続き'), class: 'bg-danger' }
        };

        const statusMap = {
            'ACTIVE': { label: SES.i18n.t('lifecycle.my.status.ACTIVE', '進行中'), class: 'bg-primary' },
            'ON_HOLD': { label: SES.i18n.t('lifecycle.my.status.ON_HOLD', '保留中'), class: 'bg-warning text-dark' },
            'COMPLETED': { label: SES.i18n.t('lifecycle.my.status.COMPLETED', '完了'), class: 'bg-success' },
            'CANCELLED': { label: SES.i18n.t('lifecycle.my.status.CANCELLED', '中止'), class: 'bg-danger' }
        };

        let html = '';
        cases.forEach(c => {
            const t = typeMap[c.lifecycleType] || { label: SES.i18n.t('common.label.other', 'その他'), class: 'bg-secondary' };
            const s = statusMap[c.status] || { label: SES.i18n.t('common.label.other', 'その他'), class: 'bg-secondary' };
            // 一覧のAPIはタスクを載せず件数だけを返す（RB-POSTLAUNCH B-3。tasks から数えていたため全件 0/0 になっていた）
            const total = Array.isArray(c.tasks) ? c.tasks.length : Number(c.totalTasks || 0);
            const completed = Array.isArray(c.tasks)
                ? c.tasks.filter(tk => tk.status === 'COMPLETED' || tk.status === 'WAIVED').length
                : Number(c.completedTasks || 0);
            const pct = total > 0 ? Math.round((completed / total) * 100) : 0;

            html += `
                <tr>
                    <td class="ps-4"><span class="badge ${t.class} fs-6">${t.label}</span></td>
                    <td class="text-muted small">${SES.escapeHtml(c.anchorDate || '-')}</td>
                    <td style="min-width: 140px;">
                        <div class="d-flex align-items-center gap-2">
                            <div class="progress flex-grow-1 bg-dark" style="height: 6px;">
                                <div class="progress-bar bg-success" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${pct}" aria-label="${SES.escapeHtml(SES.i18n.t('lifecycle.progress', '進捗'))}" style="width: ${pct}%"></div>
                            </div>
                            <span class="small text-muted">${completed}/${total}</span>
                        </div>
                    </td>
                    <td><span class="badge ${s.class}">${s.label}</span></td>
                    <td class="text-end pe-4">
                        <a href="/my/lifecycle/${c.id}" class="btn btn-sm btn-outline-light">
                            <i class="bi bi-arrow-right-circle me-1"></i>${SES.escapeHtml(SES.i18n.t('lifecycle.my.detailSubmit', '詳細・提出'))}
                        </a>
                    </td>
                </tr>
            `;
        });
        tbody.innerHTML = html;
    },

    loadPendingTasks: async function() {
        try {
            const tasks = (await SES.api.get('/api/my/lifecycle/tasks/pending')) || [];
            const badge = document.getElementById('myPendingTasksBadge');
            if (badge) {
                if (tasks.length > 0) {
                    badge.textContent = tasks.length;
                    badge.style.display = 'inline-block';
                } else {
                    badge.style.display = 'none';
                }
            }
            this.renderPendingTasks(tasks);
        } catch (e) {
            console.error(e);
            if (e && e.notLinked) return; // #1192: 共通案内を表示済み
            const list = document.getElementById('myPendingTasksList');
            if (list) {
                list.innerHTML = '<li class="list-group-item bg-transparent text-center py-4 text-muted">'
                    + SES.escapeHtml(SES.i18n.t('lifecycle.my.loadFailed', '読み込みに失敗しました。再読み込みしてください。'))
                    + '</li>';
            }
        }
    },

    renderPendingTasks: function(tasks) {
        const list = document.getElementById('myPendingTasksList');
        if (!list) return;
        if (tasks.length === 0) {
            list.innerHTML = '<li class="list-group-item bg-transparent text-center py-4 text-muted">' + SES.escapeHtml(SES.i18n.t('lifecycle.my.emptyPending', '現在提出が必要なタスクはありません')) + '</li>';
            return;
        }

        let html = '';
        tasks.forEach(tk => {
            // 二者確認タスクは完了APIでは完了できない（409）。提出は案件詳細の二者確認モーダルで行う。
            // 未着手（先行タスク待ち）は完了APIが400で拒否するため、提出の操作を出さない（RB-POSTLAUNCH B-4）
            const action = tk.status === 'PENDING' ? this.waitingPredecessorLabel()
                : tk.evidenceType === 'DUAL_CONFIRMATION'
                ? `<a href="/my/lifecycle/${encodeURIComponent(tk.caseId)}" class="btn btn-sm btn-outline-info"><i class="bi bi-people me-1"></i>${SES.escapeHtml(SES.i18n.t('lifecycle.dual.button.openDetail'))}</a>`
                : `<button type="button" class="btn btn-sm btn-success" onclick="SES.myLifecycle.openCompleteModal(this)" data-task-id="${tk.id}" data-task-name="${SES.escapeHtml(tk.taskName || '')}" data-task-description="${SES.escapeHtml(tk.description || '')}" data-evidence-type="${SES.escapeHtml(tk.evidenceType || 'NONE')}" title="${SES.escapeHtml(SES.i18n.t('lifecycle.my.submitTask', 'タスクを提出'))}" aria-label="${SES.escapeHtml(SES.i18n.t('lifecycle.my.submitTask', 'タスクを提出'))}">
                            <i class="bi bi-check2 me-1"></i>${SES.escapeHtml(SES.i18n.t('lifecycle.my.submitComplete', '提出・完了'))}
                        </button>`;
            html += `
                <li class="list-group-item bg-transparent border-dark d-flex justify-content-between align-items-center py-3">
                    <div>
                        <div class="fw-bold text-light">${SES.escapeHtml(tk.taskName)}</div>
                        <div class="text-muted small">${SES.escapeHtml(SES.i18n.t('lifecycle.my.dueDate', tk.dueDate || '-'))}</div>
                    </div>
                    <div>
                        ${action}
                    </div>
                </li>
            `;
        });
        list.innerHTML = html;
    },

    openCompleteModal: function(buttonOrTaskId, taskName, desc, evidenceType) {
        const taskId = buttonOrTaskId && buttonOrTaskId.dataset
            ? buttonOrTaskId.dataset.taskId
            : buttonOrTaskId;
        if (buttonOrTaskId && buttonOrTaskId.dataset) {
            taskName = buttonOrTaskId.dataset.taskName;
            desc = buttonOrTaskId.dataset.taskDescription;
            evidenceType = buttonOrTaskId.dataset.evidenceType;
        }
        document.getElementById('myTaskId').value = taskId;
        document.getElementById('myEvidenceType').value = evidenceType || 'NONE';
        document.getElementById('myTaskTitleLabel').textContent = taskName;
        document.getElementById('myTaskDescLabel').textContent = desc || '';
        document.getElementById('myCompletionComment').value = '';
        this.resetEvidenceDocuments('myDocumentId');
        this.resetEvidenceVersions('myDocumentVersionId');
        const docSection = document.getElementById('myDocIdSection');
        if (evidenceType === 'DOCUMENT_LINK') {
            docSection.style.display = 'block';
            this.loadEvidenceDocuments(taskId, 'myDocumentId');
        } else {
            docSection.style.display = 'none';
        }
        new bootstrap.Modal(document.getElementById('myCompleteModal')).show();
    },

    // ==========================================
    // 提出文書の版選択
    // 版を固定しない提出はサーバーが400で拒否するため、ウイルス検査済み（CLEAN）の版から選ばせて版IDを送る。
    // ==========================================
    /** #502: 数値IDの手入力ではなく、本人の登録済み書類をタイトルで選ばせる。 */
    resetEvidenceDocuments: function(selectId) {
        this.evidenceDocumentsRequestSeq[selectId] =
            (this.evidenceDocumentsRequestSeq[selectId] || 0) + 1;
        const select = document.getElementById(selectId);
        if (!select) return;
        select.innerHTML = '<option value="">'
            + SES.escapeHtml(SES.i18n.t('lifecycle.my.documentPlaceholder', '書類を選択してください')) + '</option>';
        select.disabled = true;
    },

    loadEvidenceDocuments: async function(taskId, selectId) {
        const select = document.getElementById(selectId);
        if (!select) return;
        const seq = (this.evidenceDocumentsRequestSeq[selectId] || 0) + 1;
        this.evidenceDocumentsRequestSeq[selectId] = seq;
        const isCurrent = () => seq === this.evidenceDocumentsRequestSeq[selectId];
        try {
            const documents = (await SES.api.get(
                `/api/my/lifecycle/tasks/${encodeURIComponent(taskId)}/evidence-documents`)) || [];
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
                + SES.escapeHtml(SES.i18n.t('lifecycle.my.documentNone',
                    '選択できる書類がありません（担当者に書類の登録を依頼してください）')) + '</option>';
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

    resetEvidenceVersions: function(selectId) {
        this.evidenceVersionsRequestSeq[selectId] =
            (this.evidenceVersionsRequestSeq[selectId] || 0) + 1;
        const select = document.getElementById(selectId);
        if (!select) return;
        select.innerHTML = '<option value="">' + SES.escapeHtml(SES.i18n.t('lifecycle.my.versionPlaceholder', '書類を選んで版を読み込んでください')) + '</option>';
        select.disabled = true;
    },

    loadEvidenceVersions: async function(taskInputId, docInputId, selectId) {
        const taskId = document.getElementById(taskInputId).value;
        const docId = document.getElementById(docInputId).value;
        const select = document.getElementById(selectId);
        if (!docId) {
            this.resetEvidenceVersions(selectId);
            return;
        }
        const seq = (this.evidenceVersionsRequestSeq[selectId] || 0) + 1;
        this.evidenceVersionsRequestSeq[selectId] = seq;
        const isCurrent = () => {
            if (seq !== this.evidenceVersionsRequestSeq[selectId]) return false;
            const taskEl = document.getElementById(taskInputId);
            const docEl = document.getElementById(docInputId);
            return !!taskEl && !!docEl
                && String(taskEl.value) === String(taskId)
                && String(docEl.value) === String(docId);
        };
        try {
            const versions = (await SES.api.get(
                `/api/my/lifecycle/tasks/${encodeURIComponent(taskId)}/evidence-versions`,
                { documentId: parseInt(docId, 10) })) || [];
            if (!isCurrent()) return;
            this.renderEvidenceVersions(select, versions);
        } catch (e) {
            console.error(e);
            if (!isCurrent()) return;
            this.resetEvidenceVersions(selectId);
        }
    },

    renderEvidenceVersions: function(select, versions) {
        if (!select) return;
        if (versions.length === 0) {
            select.innerHTML = '<option value="">' + SES.escapeHtml(SES.i18n.t('lifecycle.my.versionNone', '選択できる版がありません（ウイルス検査済みの版がありません）')) + '</option>';
            select.disabled = true;
            return;
        }
        select.innerHTML = versions.map(v => {
            const registered = v.createdAt ? String(v.createdAt).replace('T', ' ').substring(0, 16) : '-';
            return `<option value="${SES.escapeHtml(String(v.id))}">${SES.escapeHtml(SES.i18n.t('lifecycle.my.versionOption', [String(v.versionNo), registered]))}</option>`;
        }).join('');
        select.disabled = false;
    },

    /** 文書IDと選択中の版IDから完了報告の証跡部分を組み立てる。版未選択ならnull（送信しない）。 */
    evidencePayload: function(docInputId, selectId) {
        const docId = document.getElementById(docInputId).value;
        const select = document.getElementById(selectId);
        const versionId = select && !select.disabled ? select.value : '';
        if (docId && !versionId) {
            SES.toast.warning(SES.i18n.t('lifecycle.my.versionRequired', '提出する版を選択してください'));
            return null;
        }
        return {
            documentId: docId ? parseInt(docId, 10) : undefined,
            documentVersionId: docId && versionId ? parseInt(versionId, 10) : undefined
        };
    },

    /** 証跡種別「コメント」は完了コメント必須（#346。サーバー側でも同じ検査をする）。 */
    commentEvidenceMissing: function(evidenceTypeInputId, comment) {
        const input = document.getElementById(evidenceTypeInputId);
        return Boolean(input) && input.value === 'COMMENT' && !(comment || '').trim();
    },

    submitComplete: async function() {
        const taskId = document.getElementById('myTaskId').value;
        const comment = document.getElementById('myCompletionComment').value;
        if (this.commentEvidenceMissing('myEvidenceType', comment)) {
            SES.toast.warning(SES.i18n.t('lifecycle.complete.commentRequired'));
            return;
        }
        if (document.getElementById('myEvidenceType').value === 'DOCUMENT_LINK'
                && !document.getElementById('myDocumentId').value) {
            SES.toast.warning(SES.i18n.t('lifecycle.my.documentRequired', '提出する書類を選択してください'));
            return;
        }
        const evidence = this.evidencePayload('myDocumentId', 'myDocumentVersionId');
        if (!evidence) return;

        const payload = {
            completionComment: comment || undefined,
            documentId: evidence.documentId,
            documentVersionId: evidence.documentVersionId
        };

        try {
            await SES.api.post(`/api/my/lifecycle/tasks/${encodeURIComponent(taskId)}/complete`, payload);
            SES.toast.success(SES.i18n.t('lifecycle.my.completedToast', 'タスクを完了報告しました'));
            bootstrap.Modal.getInstance(document.getElementById('myCompleteModal')).hide();
            await this.loadCases();
            await this.loadPendingTasks();
        } catch (e) {
            console.error(e);
            console.error(e.message || SES.i18n.t('lifecycle.my.loadFailed', '読み込みに失敗しました。再読み込みしてください。'));
        }
    },

    // ==========================================
    // 詳細画面
    // ==========================================
    loadDetail: async function(caseId) {
        try {
            const caseDto = await SES.api.get(`/api/my/lifecycle/cases/${encodeURIComponent(caseId)}`);
            this.renderDetail(caseDto);
        } catch (e) {
            console.error(e);
            this.renderDetailError();
        }
    },

    /** #500: 存在しない・参照権限の無い案件で「読み込み中...」のまま固まらせず、案内と一覧への導線を出す。 */
    renderDetailError: function() {
        const title = SES.i18n.t('lifecycle.my.caseNotFoundTitle', '手続き案件が見つかりません');
        const setText = (id, text) => {
            const el = document.getElementById(id);
            if (el) el.textContent = text;
        };
        setText('myBreadcrumbCaseNo', title);
        setText('myCaseTitleHeader', title);
        setText('myCaseTypeBadge', '-');
        setText('myCaseStatusBadge', '-');
        setText('myAnchorDateHeader', '-');
        setText('myCreatedAtHeader', '-');
        setText('myProgressSummary', '0 / 0');
        setText('myProgressPercentage', '0%');
        const bar = document.getElementById('myProgressBar');
        if (bar) bar.style.width = '0%';
        const tbody = document.getElementById('myTasksTableBody');
        if (tbody) {
            tbody.innerHTML = '<tr><td colspan="6" class="text-center py-4">'
                + '<div class="text-muted mb-3">'
                + SES.escapeHtml(SES.i18n.t('lifecycle.my.caseNotFoundGuide',
                    '案件が存在しないか、参照する権限がありません。一覧から開き直してください。'))
                + '</div>'
                + '<a href="/my/lifecycle" class="btn btn-sm btn-outline-light">'
                + SES.escapeHtml(SES.i18n.t('lifecycle.my.backToList', 'マイライフサイクル一覧へ戻る'))
                + '</a></td></tr>';
        }
    },

    renderDetail: function(caseDto) {
        document.getElementById('myBreadcrumbCaseNo').textContent = caseDto.title || caseDto.caseNo;
        document.getElementById('myCaseTitleHeader').textContent = caseDto.title || caseDto.caseNo;
        document.getElementById('myAnchorDateHeader').textContent = caseDto.anchorDate || '-';
        document.getElementById('myCreatedAtHeader').textContent = caseDto.createdAt ? caseDto.createdAt.replace('T', ' ').substring(0, 10) : '-';

        const typeMap = {
            'JOIN': SES.i18n.t('lifecycle.my.type.JOIN', '入社手続き'),
            'ASSIGNMENT': SES.i18n.t('lifecycle.my.type.ASSIGNMENT', '配属手続き'),
            'TRANSFER': SES.i18n.t('lifecycle.my.type.TRANSFER', '異動手続き'),
            'LEAVE': SES.i18n.t('lifecycle.my.type.LEAVE', '休職手続き'),
            'REINSTATEMENT': SES.i18n.t('lifecycle.my.type.REINSTATEMENT', '復職手続き'),
            'RESIGNATION': SES.i18n.t('lifecycle.my.type.RESIGNATION', '退社手続き')
        };
        const statusMap = {
            'ACTIVE': { label: SES.i18n.t('lifecycle.my.status.ACTIVE', '進行中'), class: 'bg-primary' },
            'ON_HOLD': { label: SES.i18n.t('lifecycle.my.status.ON_HOLD', '保留中'), class: 'bg-warning text-dark' },
            'COMPLETED': { label: SES.i18n.t('lifecycle.my.status.COMPLETED', '完了'), class: 'bg-success' },
            'CANCELLED': { label: SES.i18n.t('lifecycle.my.status.CANCELLED', '中止'), class: 'bg-danger' }
        };

        document.getElementById('myCaseTypeBadge').textContent = typeMap[caseDto.lifecycleType] || SES.i18n.t('common.label.other', 'その他');
        const s = statusMap[caseDto.status] || { label: SES.i18n.t('common.label.other', 'その他'), class: 'bg-secondary' };
        const statusBadge = document.getElementById('myCaseStatusBadge');
        statusBadge.textContent = s.label;
        statusBadge.className = `badge ${s.class}`;

        const tasks = caseDto.tasks || [];
        const total = tasks.length;
        const done = tasks.filter(t => t.status === 'COMPLETED' || t.status === 'WAIVED').length;
        const pct = total > 0 ? Math.round((done / total) * 100) : 0;
        document.getElementById('myProgressSummary').textContent = SES.i18n.t('lifecycle.my.progressSummary', [String(done), String(total)]);
        document.getElementById('myProgressPercentage').textContent = `${pct}%`;
        const myProgressBarEl = document.getElementById('myProgressBar');
        myProgressBarEl.style.width = `${pct}%`;
        myProgressBarEl.setAttribute('aria-valuenow', String(pct));

        this.renderDetailTasks(tasks, caseDto.status);
    },

    renderDetailTasks: function(tasks, caseStatus) {
        const tbody = document.getElementById('myTasksTableBody');
        if (!tbody) return;
        if (tasks.length === 0) {
            tbody.innerHTML = '<tr><td colspan="6" class="text-center py-4 text-muted">' + SES.escapeHtml(SES.i18n.t('lifecycle.my.emptyTasks', '公開タスクはありません')) + '</td></tr>';
            return;
        }

        let html = '';
        tasks.forEach(t => {
            const statusClassMap = {
                'PENDING': 'bg-secondary',
                'IN_PROGRESS': 'bg-primary',
                'COMPLETED': 'bg-success',
                'WAIVED': 'bg-warning text-dark',
                'CANCELLED': 'bg-secondary'
            };
            // 案件中止で未完了タスクは CANCELLED になる（免除ではない。#355）。表示名で出す。
            const statusLabelMap = {
                'PENDING': SES.i18n.t('lifecycle.myTaskStatus.PENDING'),
                'IN_PROGRESS': SES.i18n.t('lifecycle.myTaskStatus.IN_PROGRESS'),
                'COMPLETED': SES.i18n.t('lifecycle.myTaskStatus.COMPLETED'),
                'WAIVED': SES.i18n.t('lifecycle.myTaskStatus.WAIVED'),
                'CANCELLED': SES.i18n.t('lifecycle.myTaskStatus.CANCELLED')
            };

            const sClass = statusClassMap[t.status] || 'bg-secondary';
            const sLabel = statusLabelMap[t.status] || SES.i18n.t('common.label.other', 'その他');

            let actionBtn = '-';
            if (t.evidenceType === 'DUAL_CONFIRMATION') {
                // 二者確認タスク: 進行中は提出（確認・差戻しの操作は本人画面に出さない）、完了後は確認記録の閲覧だけ
                actionBtn = this.dualConfirmationAction(t, caseStatus);
            } else if (caseStatus === 'ACTIVE' && t.status === 'PENDING') {
                // 未着手（先行タスク待ち）は完了できない（完了APIは着手中だけを受け付ける）。操作を出さず理由を示す（B-4）
                actionBtn = this.waitingPredecessorLabel();
            } else if (caseStatus === 'ACTIVE' && t.status === 'IN_PROGRESS') {
                actionBtn = `<button type="button" class="btn btn-sm btn-success" onclick="SES.myLifecycle.openDetailCompleteModal(this)" data-task-id="${t.id}" data-evidence-type="${SES.escapeHtml(t.evidenceType || 'NONE')}" title="${SES.escapeHtml(SES.i18n.t('lifecycle.my.completeTask', 'タスクを完了'))}" aria-label="${SES.escapeHtml(SES.i18n.t('lifecycle.my.completeTask', 'タスクを完了'))}"><i class="bi bi-check-lg me-1"></i>${SES.escapeHtml(SES.i18n.t('lifecycle.my.completeSubmit', '完了・提出'))}</button>`;
            }

            html += `
                <tr>
                    <td class="ps-4 text-muted">${t.stepOrder == null ? '-' : t.stepOrder}</td>
                    <td>
                        <div class="fw-bold text-light">${SES.escapeHtml(t.taskName)}</div>
                        <div class="text-muted small">${SES.escapeHtml(t.description || '')}</div>
                    </td>
                    <td class="text-muted small">${SES.escapeHtml(t.dueDate || '-')}</td>
                    <td><span class="badge ${sClass}">${sLabel}</span></td>
                    <td class="text-light small">${SES.escapeHtml(t.completionComment || '-')}</td>
                    <td class="text-end pe-4">${actionBtn}</td>
                </tr>
            `;
        });
        tbody.innerHTML = html;
    },

    /** 未着手タスクの操作欄（先行タスクの完了後に自動で着手可能になる）。 */
    waitingPredecessorLabel: function() {
        return `<span class="text-muted small">${SES.escapeHtml(SES.i18n.t('lifecycle.my.waitingPredecessor'))}</span>`;
    },

    /** 二者確認タスクの操作。子スイッチOFFでモーダルが無ければ無効の表示だけ。 */
    dualConfirmationAction: function(task, caseStatus) {
        const inProgress = caseStatus === 'ACTIVE' && task.status === 'IN_PROGRESS';
        if (!inProgress && task.status !== 'COMPLETED') {
            return '-';
        }
        if (!SES.lifecycleDual || !SES.lifecycleDual.available()) {
            return inProgress
                ? `<span class="text-muted small">${SES.escapeHtml(SES.i18n.t('lifecycle.dual.disabled'))}</span>`
                : '-';
        }
        const label = SES.i18n.t(inProgress ? 'lifecycle.dual.button.submit' : 'lifecycle.dual.button.history');
        return `<button type="button" class="btn btn-sm ${inProgress ? 'btn-success' : 'btn-outline-secondary'}" onclick="SES.lifecycleDual.open(this)" data-task-id="${SES.escapeHtml(String(task.id))}" data-task-name="${SES.escapeHtml(task.taskName || '')}"><i class="bi bi-people me-1"></i>${SES.escapeHtml(label)}</button>`;
    },

    openDetailCompleteModal: function(buttonOrTaskId, evidenceType) {
        const taskId = buttonOrTaskId && buttonOrTaskId.dataset
            ? buttonOrTaskId.dataset.taskId
            : buttonOrTaskId;
        if (buttonOrTaskId && buttonOrTaskId.dataset) {
            evidenceType = buttonOrTaskId.dataset.evidenceType;
        }
        document.getElementById('myDetailTaskId').value = taskId;
        document.getElementById('myDetailEvidenceType').value = evidenceType || 'NONE';
        document.getElementById('myDetailCompletionComment').value = '';
        this.resetEvidenceDocuments('myDetailDocumentId');
        this.resetEvidenceVersions('myDetailDocumentVersionId');
        const docSection = document.getElementById('myDetailDocIdSection');
        if (evidenceType === 'DOCUMENT_LINK') {
            docSection.style.display = 'block';
            this.loadEvidenceDocuments(taskId, 'myDetailDocumentId');
        } else {
            docSection.style.display = 'none';
        }
        new bootstrap.Modal(document.getElementById('myDetailCompleteModal')).show();
    },

    submitDetailComplete: async function() {
        const taskId = document.getElementById('myDetailTaskId').value;
        const comment = document.getElementById('myDetailCompletionComment').value;
        if (this.commentEvidenceMissing('myDetailEvidenceType', comment)) {
            SES.toast.warning(SES.i18n.t('lifecycle.complete.commentRequired'));
            return;
        }
        if (document.getElementById('myDetailEvidenceType').value === 'DOCUMENT_LINK'
                && !document.getElementById('myDetailDocumentId').value) {
            SES.toast.warning(SES.i18n.t('lifecycle.my.documentRequired', '提出する書類を選択してください'));
            return;
        }
        const evidence = this.evidencePayload('myDetailDocumentId', 'myDetailDocumentVersionId');
        if (!evidence) return;

        const payload = {
            completionComment: comment || undefined,
            documentId: evidence.documentId,
            documentVersionId: evidence.documentVersionId
        };

        try {
            await SES.api.post(`/api/my/lifecycle/tasks/${encodeURIComponent(taskId)}/complete`, payload);
            SES.toast.success(SES.i18n.t('lifecycle.my.completedToast', 'タスクを完了報告しました'));
            bootstrap.Modal.getInstance(document.getElementById('myDetailCompleteModal')).hide();
            await this.loadDetail(this.currentCaseId);
        } catch (e) {
            console.error(e);
            console.error(e.message || SES.i18n.t('lifecycle.my.loadFailed', '読み込みに失敗しました。再読み込みしてください。'));
        }
    }
};

$(document).ready(function() {
    SES.myLifecycle.init();
});
