/**
 * ToDo・通知一覧画面用JavaScript
 */

// 初期化
document.addEventListener('DOMContentLoaded', function() {
    loadAssigneeFilterOptions();
    // 通知から開いた時（?taskId=）は対象のタスクだけを出す（#991）。
    const focusTaskId = new URLSearchParams(window.location.search).has('taskId')
        ? SES.focusTarget.id('taskId') : null;
    if (focusTaskId) {
        SES.focusTarget.load('/api/tasks/' + focusTaskId).then(function(task) {
            if (!task) {
                loadTasks(1);
                return;
            }
            renderTaskTable([task]);
            SES.focusTarget.row(document.querySelector('#task-table-body tr'));
            SES.focusTarget.notice('only');
        });
    } else {
        loadTasks(1);
    }
    loadTodos(1);
});

// #1173/#1316: 要員は自分宛タスクの閲覧・ステータス更新のみで、
// autocomplete.view を持たないため割当可能ユーザー一覧は取得しない（403防止）。
function isTodoMemberRole() {
    return (document.getElementById('todoRoot')?.dataset.currentRole || '') === '要員';
}

// 担当者絞り込みの選択肢（モーダルの担当者選択と同じ割当可能ユーザー一覧を使う）
function loadAssigneeFilterOptions() {
    if (isTodoMemberRole()) return;
    const $select = $('#taskAssigneeFilter');
    if (!$select.length) return;
    $.ajax({ url: '/api/autocomplete/assignable-users', type: 'GET' }).then(function(res) {
        if (res && res.code === 200 && res.data) {
            const current = $select.val();
            let html = `<option value="">${SES.escapeHtml(SES.i18n.t('common.all'))}</option>`;
            res.data.forEach(u => {
                html += `<option value="${u.id}">${SES.escapeHtml(u.realName || u.username)}</option>`;
            });
            $select.html(html);
            if (current) $select.val(current);
        }
    }).catch(function() { /* 絞り込みなしで一覧表示は継続する */ });
}

let taskCurrentPage = 1;

// タスク一覧の読み込み
async function loadTasks(page = 1) {
    taskCurrentPage = page;
    try {
        const status = document.getElementById('taskStatusFilter')?.value || '';
        const keyword = document.getElementById('taskKeywordFilter')?.value?.trim() || '';
        const priority = document.getElementById('taskPriorityFilter')?.value || '';
        const assigneeUserId = document.getElementById('taskAssigneeFilter')?.value || '';
        const overdue = document.getElementById('taskOverdueFilter')?.checked || false;
        const params = { current: page, size: 20 };
        if (status) params.status = status;
        if (keyword) params.keyword = keyword;
        if (priority) params.priority = priority;
        if (assigneeUserId) params.assigneeUserId = assigneeUserId;
        if (overdue) params.overdue = true;
        const res = await $.ajax({ url: '/api/tasks/page', type: 'GET', data: params });
        if (res && res.code === 200 && res.data) {
            renderTaskTable(res.data.records || []);
            renderTaskTablePagination(res.data);
        } else {
            // 0件表示と区別できる失敗表示を残す（#1232）
            SES.listLoadError.show('#task-table-body', 6, function() { loadTasks(page); });
        }
    } catch (e) {
        console.error('Failed to load tasks', e);
        SES.listLoadError.show('#task-table-body', 6, function() { loadTasks(page); });
    }
}

function renderTaskTable(tasks) {
    const tbody = document.getElementById('task-table-body');
    if (!tbody) return;
    if (!tasks || tasks.length === 0) {
        tbody.innerHTML = `<tr><td colspan="6" class="text-center text-muted py-4">${SES.i18n.t('todo.task.empty')}</td></tr>`;
        return;
    }

    const priorityBadge = {
        'HIGH': `<span class="badge bg-danger">${SES.i18n.t('todo.task.priority.high')}</span>`,
        'MEDIUM': `<span class="badge bg-warning text-dark">${SES.i18n.t('todo.task.priority.medium')}</span>`,
        'LOW': `<span class="badge bg-secondary">${SES.i18n.t('todo.task.priority.low')}</span>`
    };

    const statusBadge = {
        'NOT_STARTED': `<span class="badge bg-secondary">${SES.i18n.t('todo.task.status.notStarted')}</span>`,
        'IN_PROGRESS': `<span class="badge bg-info text-dark">${SES.i18n.t('todo.task.status.inProgress')}</span>`,
        'COMPLETED': `<span class="badge bg-success">${SES.i18n.t('todo.task.status.completed')}</span>`,
        'CANCELLED': `<span class="badge bg-dark text-muted">${SES.i18n.t('todo.task.status.cancelled')}</span>`
    };

    // #1173: 要員は自分宛タスクの閲覧・ステータス更新のみ。詳細編集（担当変更含む）は出さない。
    const isMemberRole = isTodoMemberRole();
    let html = '';
    tasks.forEach(t => {
        const isTerminal = t.status === 'COMPLETED' || t.status === 'CANCELLED';
        const isOverdue = t.dueDate && new Date(t.dueDate) < new Date().setHours(0,0,0,0) && !isTerminal;
        const dueText = t.dueDate ? (isOverdue ? `<span class="text-danger fw-bold"><i class="bi bi-exclamation-triangle me-1"></i>${t.dueDate} (${SES.i18n.t('todo.task.overdueSuffix')})</span>` : t.dueDate) : `<span class="text-muted">${SES.i18n.t('todo.task.noDue')}</span>`;
        const assigneeName = t.assigneeUserName || SES.i18n.t('todo.task.unassigned');

        html += `
            <tr class="${isTerminal ? 'opacity-75' : ''}">
                <td class="ps-4 text-nowrap" data-label="${SES.escapeHtml(SES.i18n.t('todo.task.col.status', 'ステータス'))}">${statusBadge[t.status] || t.status}</td>
                <td class="text-nowrap" data-label="${SES.escapeHtml(SES.i18n.t('todo.task.col.priority', '優先度'))}">${priorityBadge[t.priority] || t.priority}</td>
                <td class="text-nowrap" data-label="${SES.escapeHtml(SES.i18n.t('todo.task.col.assignee', '担当者'))}"><span class="badge bg-body-secondary text-body border fw-normal">${SES.escapeHtml(assigneeName)}</span></td>
                <td class="task-title-cell" data-label="${SES.escapeHtml(SES.i18n.t('todo.task.col.title', 'タスク件名 / 詳細'))}">
                    <div class="fw-bold text-light task-title-text" title="${SES.escapeHtml(t.title || '')}">${SES.escapeHtml(t.title)}</div>
                    ${t.description ? `<div class="small text-muted task-description-text" title="${SES.escapeHtml(t.description)}">${SES.escapeHtml(t.description)}</div>` : ''}
                </td>
                <td class="text-nowrap" data-label="${SES.escapeHtml(SES.i18n.t('todo.task.col.due', '期限'))}">${dueText}</td>
                <td class="text-end pe-4 text-nowrap" data-label="${SES.escapeHtml(SES.i18n.t('todo.task.col.action', '操作'))}">
<div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1">${!isTerminal ? `
                        ${isMemberRole ? '' : `<button class="btn btn-sm btn-outline-warning text-nowrap" onclick="openEditTaskModal(this)" data-id="${t.id}" data-assignee="${t.assigneeUserId}" data-due-date="${t.dueDate || ''}" data-title="${SES.escapeHtml(t.title || '')}" data-description="${SES.escapeHtml(t.description || '')}" data-priority="${t.priority || 'MEDIUM'}" data-version="${t.version != null ? t.version : ''}" title="${SES.escapeHtml(SES.i18n.t('todo.task.btn.editTitle'))}" aria-label="${SES.escapeHtml(SES.i18n.t('todo.task.btn.editTitle'))}"><i class="bi bi-pencil me-1" aria-hidden="true"></i>${SES.i18n.t('todo.task.btn.edit')}</button>`}
                        ${t.status === 'NOT_STARTED' ? `<button class="btn btn-sm btn-outline-info text-nowrap" onclick="updateTaskStatus(${t.id}, 'IN_PROGRESS')">${SES.i18n.t('todo.task.btn.toInProgress')}</button>` : ''}
                        ${t.status === 'IN_PROGRESS' ? `<button class="btn btn-sm btn-outline-success text-nowrap" onclick="updateTaskStatus(${t.id}, 'COMPLETED')">${SES.i18n.t('todo.task.btn.complete')}</button>` : ''}
                        <button class="btn btn-sm btn-outline-secondary text-nowrap" onclick="updateTaskStatus(${t.id}, 'CANCELLED')">${SES.i18n.t('todo.task.btn.cancelTask')}</button>
                    ` : `<span class="small text-muted">${SES.i18n.t('todo.task.processed')}</span>`}
                </div>
</td>
            </tr>
        `;
    });
    tbody.innerHTML = html;
}

function renderTaskTablePagination(pageData) {
    const container = $('#task-pagination');
    if (!container.length) return;
    if (pageData.total === 0) {
        container.html(`<div class="text-muted small ps-2">${SES.i18n.t('common.page.totalZero')}</div>`);
        return;
    }

    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);
    let html = `<div class="text-muted small ps-2">${SES.i18n.t('common.page.info', [pageData.total, start, end])}</div>`;
    if (pageData.pages > 1) {
        html += `<nav aria-label="Page navigation"><ul class="pagination pagination-sm mb-0 pe-2">`;
        html += `<li class="page-item ${pageData.current <= 1 ? 'disabled' : ''}"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadTasks(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
        const pageItems = (window.SES && SES.pagination && typeof SES.pagination.pageRange === 'function')
            ? SES.pagination.pageRange(pageData.current, pageData.pages)
            : Array.from({ length: pageData.pages }, (_, idx) => idx + 1);
        pageItems.forEach(item => {
            if (item === '...') {
                html += `<li class="page-item disabled"><span class="page-link bg-dark border-secondary text-muted">...</span></li>`;
            } else if (item === pageData.current) {
                html += `<li class="page-item active" aria-current="page"><a class="page-link bg-primary border-primary" href="javascript:void(0)">${item}</a></li>`;
            } else {
                html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadTasks(${item})">${item}</a></li>`;
            }
        });
        html += `<li class="page-item ${pageData.current >= pageData.pages ? 'disabled' : ''}"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="loadTasks(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
        html += `</ul></nav>`;
    }
    container.html(html);
}

let editingTaskVersion = null; // 編集画面を開いた時の版（#1696）
let editingTaskDueDate = ''; // 編集画面を開いた時の期限（#1820）

function openNewTaskModal() {
    editingTaskVersion = null;
    document.getElementById('taskForm').reset();
    document.getElementById('task-id').value = '';
    const label = document.getElementById('taskModalLabel');
    if (label) label.textContent = SES.i18n.t('todo.task.modal.newTitle');
    const submitBtn = document.getElementById('taskSubmitBtn');
    if (submitBtn) submitBtn.textContent = SES.i18n.t('common.register', '登録');
    loadUserOptions();
}

async function openEditTaskModal(el) {
    document.getElementById('taskForm').reset();
    const ds = el ? (el.dataset || el) : {};
    const id = ds.id || ds.taskId;
    const assigneeUserId = ds.assignee || ds.assigneeUserId;
    const dueDate = ds.dueDate || ds.due;
    editingTaskDueDate = dueDate || '';
    const title = ds.title;
    const description = ds.description;
    const priority = ds.priority;
    editingTaskVersion = ds.version !== undefined && ds.version !== '' ? Number(ds.version) : null;

    document.getElementById('task-id').value = id || '';
    const label = document.getElementById('taskModalLabel');
    if (label) label.textContent = SES.i18n.t('todo.task.modal.editTitle');
    const submitBtn = document.getElementById('taskSubmitBtn');
    if (submitBtn) submitBtn.textContent = SES.i18n.t('common.update', '更新');

    if (title) document.getElementById('task-title').value = title;
    if (description) document.getElementById('task-description').value = description;
    if (priority) document.getElementById('task-priority').value = priority;
    if (dueDate) document.getElementById('task-due-date').value = dueDate;

    await loadUserOptions(assigneeUserId);

    const modalEl = document.getElementById('taskModal');
    const modal = new bootstrap.Modal(modalEl);
    modal.show();
}

function loadUserOptions(selectedUserId) {
    // #1316: 要員には新規・編集モーダルを出さない。万一呼ばれても403になる候補取得はしない。
    if (isTodoMemberRole()) return Promise.resolve();
    const $select = $('#task-assignee-user-id');
    if (!$select.length) return Promise.resolve();
    return $.ajax({
        url: '/api/autocomplete/assignable-users',
        type: 'GET'
    }).then(function(res) {
        if (res && res.code === 200 && res.data) {
            let html = '';
            res.data.forEach(u => {
                const selected = (selectedUserId && parseInt(selectedUserId) === u.id) ? 'selected' : '';
                html += `<option value="${u.id}" ${selected}>${SES.escapeHtml(u.realName || u.username)}</option>`;
            });
            $select.html(html);
            if (selectedUserId) {
                $select.val(selectedUserId);
            }
        }
    }).catch(function() {
        $select.html(`<option value="">${SES.i18n.t('todo.task.msg.loadUsersFailed')}</option>`);
    });
}

/** 過去の期限を確かめてから保存する（#1820） */
function confirmTaskDueDate(dueDate, before) {
    return new Promise(resolve => SES.pastDate.confirm(
        [{ label: SES.i18n.t('todo.task.form.due'), value: dueDate, before: before }],
        () => resolve(true), () => resolve(false)));
}

async function saveTask() {
    const taskId = document.getElementById('task-id').value;
    const title = document.getElementById('task-title').value.trim();
    if (!title) {
        Toast.error(SES.i18n.t('todo.task.msg.titleRequired'));
        return;
    }
    const assigneeUserId = document.getElementById('task-assignee-user-id').value;
    if (!assigneeUserId) {
        Toast.error(SES.i18n.t('todo.task.msg.assigneeRequired'));
        return;
    }
    const description = document.getElementById('task-description').value.trim();
    const priority = document.getElementById('task-priority').value;
    const dueDateVal = document.getElementById('task-due-date').value;
    const dueDate = dueDateVal ? dueDateVal : null;
    const clearDueDate = taskId && !dueDateVal;
    if (!await confirmTaskDueDate(dueDate, taskId ? editingTaskDueDate : '')) return;

    try {
        let res;
        if (taskId) {
            // タスク詳細（担当者・期限・優先度）の変更
            res = await $.ajax({
                url: `/api/tasks/${taskId}/details`,
                type: 'PUT',
                contentType: 'application/json',
                data: JSON.stringify({
                    title: title,
                    description: description,
                    assigneeUserId: parseInt(assigneeUserId),
                    dueDate: dueDate,
                    clearDueDate: clearDueDate,
                    priority: priority,
                    version: editingTaskVersion
                })
            });
        } else {
            // 新規タスク登録
            res = await $.ajax({
                url: '/api/tasks',
                type: 'POST',
                contentType: 'application/json',
                data: JSON.stringify({
                    title: title,
                    assigneeUserId: parseInt(assigneeUserId),
                    description: description,
                    priority: priority,
                    dueDate: dueDate
                })
            });
        }
        if (res && res.code === 200) {
            Toast.success(SES.i18n.t(taskId ? 'todo.task.msg.updated' : 'todo.task.msg.created'));
            const modalEl = document.getElementById('taskModal');
            const modalInstance = bootstrap.Modal.getInstance(modalEl);
            if (modalInstance) modalInstance.hide();
            loadTasks(taskCurrentPage);
        } else {
            Toast.error(res.message || SES.i18n.t('todo.task.msg.saveFailed'));
        }
    } catch (e) {
        let msg = SES.i18n.t('todo.task.msg.saveFailed');
        try {
            if (e.responseJSON && e.responseJSON.message) msg = e.responseJSON.message;
        } catch(err) {}
        Toast.error(msg);
    }
}

async function updateTaskStatus(taskId, status) {
    // 完了・取消は終端状態で再オープンできないため、実行前に確認ダイアログを表示する（#434）
    if (status === 'COMPLETED' || status === 'CANCELLED') {
        const confirmKey = status === 'COMPLETED' ? 'todo.task.confirm.complete' : 'todo.task.confirm.cancel';
        const fallback = status === 'COMPLETED'
            ? 'このタスクを完了にしますか？完了後は再オープンできません。'
            : 'このタスクを取り消しますか？取消後は再オープンできません。';
        let confirmed;
        if (window.Swal && typeof Swal.fire === 'function') {
            const result = await Swal.fire({
                title: SES.i18n.t(confirmKey, fallback),
                icon: 'warning',
                showCancelButton: true,
                confirmButtonText: SES.i18n.t(status === 'COMPLETED' ? 'todo.task.btn.complete' : 'todo.task.btn.cancelTask',
                    status === 'COMPLETED' ? '完了' : '取消'),
                cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
                ...(window.SES && SES.swal ? SES.swal.themeConfig() : {})
            });
            confirmed = result.isConfirmed;
        } else {
            confirmed = window.confirm(SES.i18n.t(confirmKey, fallback));
        }
        if (!confirmed) return;
    }
    try {
        const res = await $.ajax({
            url: `/api/tasks/${taskId}/status?status=${status}`,
            type: 'PUT'
        });
        if (res && res.code === 200) {
            Toast.success(SES.i18n.t('todo.task.msg.statusUpdated'));
            loadTasks(taskCurrentPage);
        } else {
            Toast.error(res.message || SES.i18n.t('todo.task.msg.updateFailed'));
        }
    } catch (e) {
        let msg = SES.i18n.t('todo.task.msg.updateFailed');
        try {
            if (e.responseJSON && e.responseJSON.message) msg = e.responseJSON.message;
        } catch(err) {}
        Toast.error(msg);
    }
}

async function convertNotificationToTask(event, notificationId) {
    event.stopPropagation();
    try {
        const res = await $.ajax({
            url: `/api/tasks/from-notification/${notificationId}`,
            type: 'POST'
        });
        if (res && res.code === 200) {
            Toast.success(SES.i18n.t('todo.task.msg.converted'));
            loadTasks(taskCurrentPage);
        } else {
            Toast.error(res.message || SES.i18n.t('todo.task.msg.convertFailed'));
        }
    } catch (e) {
        let msg = SES.i18n.t('todo.task.msg.convertFailed');
        try {
            if (e.responseJSON && e.responseJSON.message) msg = e.responseJSON.message;
        } catch(err) {}
        Toast.error(msg);
    }
}

// 遅れて届いた前の応答で、新しいページの表示を戻さない（#1838）
let todoLoadSeq = 0;

// ToDo（通知）一覧を読み込む
async function loadTodos(page) {
    const seq = ++todoLoadSeq;
    const typeSelect = document.getElementById('searchType');
    const type = typeSelect ? typeSelect.value : '';
    const unreadCheck = document.getElementById('searchUnreadOnly') || document.getElementById('unreadOnly');
    const unreadOnly = unreadCheck ? unreadCheck.checked : false;

    const params = {
        current: page,
        size: 10
    };
    if (type) params.type = type;
    if (unreadOnly) params.unreadOnly = true;

    try {
        const pageData = await SES.api.get('/api/notifications/page', params);
        if (seq !== todoLoadSeq) return;
        if (pageData) {
            renderTable(pageData.records);
            renderPagination(pageData);
        }
    } catch (e) {
        if (seq !== todoLoadSeq) return;
        console.error('Failed to load todos', e);
        SES.listLoadError.show('#todo-table-body', 4, function() { loadTodos(page); });
    }
}

// テーブル描画
function renderTable(records) {
    const tbody = document.getElementById('todo-table-body');
    if (!tbody) return;
    if (!records || records.length === 0) {
        tbody.innerHTML = `<tr><td colspan="4" class="text-center text-muted py-4">${SES.i18n.t('todo.notification.empty')}</td></tr>`;
        return;
    }

    const iconColorMap = {
        'CONTRACT_END': 'text-accent-red',
        'PROPOSAL_STALE': 'text-accent-yellow',
        'BENCH_LONG': 'text-accent-blue',
        'PROJECT_URGENT': 'text-accent-red',
        'RETIRING_ENGINEER': 'text-accent-yellow',
        'AI_MATCHING': 'text-accent-blue'
    };

    let html = '';
    records.forEach(item => {
        const colorClass = iconColorMap[item.type] || 'text-accent-blue';
        const isRead = item.isRead;
        const rowClass = !isRead ? 'fw-bold bg-secondary bg-opacity-10' : '';
        const badgeHtml = isRead
            ? `<span class="badge bg-secondary">${SES.i18n.t('todo.list.badge.read')}</span>`
            : `<span class="badge bg-accent-red">${SES.i18n.t('todo.list.badge.unread')}</span>`;

        const safeUrl = SES.escapeHtml(item.linkUrl || '#');
        // 遷移先が無い通知は押せる見た目にしない（#1006）。既読化は行内のボタンで行う。
        const clickableClass = item.linkUrl ? ' cursor-pointer' : '';
        html += `
            <tr class="${rowClass}${clickableClass}" onclick="handleRowClick(event, ${item.id}, this.dataset.url)" data-url="${safeUrl}">
                <td class="ps-4">${badgeHtml}</td>
                <td class="small text-muted">${SES.escapeHtml(item.date || '')}</td>
                <td class="notification-message-cell">
                    <div class="d-flex align-items-center">
                        <i class="bi ${SES.escapeHtml(item.icon)} ${colorClass} me-2 fs-5"></i>
                        <span class="notification-message-text" title="${SES.escapeHtml(item.message || '')}">${item.title ? `<span class="fw-semibold d-block">${SES.escapeHtml(item.title)}</span>` : ''}${SES.escapeHtml(item.message)}</span>
                    </div>
                </td>
                <td class="text-end pe-4">
<div class="d-flex flex-wrap justify-content-end align-items-center gap-1">${item.linkUrl ? `<a class="btn btn-sm btn-primary" href="${safeUrl}" onclick="openNotification(event, ${item.id}, this.href)"><i class="bi bi-box-arrow-up-right me-1" aria-hidden="true"></i>${SES.escapeHtml(SES.i18n.t('todo.list.btn.open'))}</a>` : ''}
                    <button class="btn btn-sm btn-outline-primary" onclick="convertNotificationToTask(event, ${item.id})" title="${SES.escapeHtml(SES.i18n.t('todo.task.btn.toTaskTitle'))}" aria-label="${SES.escapeHtml(SES.i18n.t('todo.task.btn.toTaskTitle'))}"><i class="bi bi-plus-square" aria-hidden="true"></i>${SES.i18n.t('todo.task.btn.toTask')}</button>
                    ${!isRead ? `<button class="btn btn-sm btn-outline-secondary" onclick="markAsRead(event, ${item.id})">${SES.i18n.t('todo.list.badge.read')}</button>` : ''}
                </div>
</td>
            </tr>
        `;
    });

    tbody.innerHTML = html;
}

// ページネーション描画
function renderPagination(pageData) {
    const info = document.getElementById('pagination-info');
    const controls = document.getElementById('pagination-controls');

    if (!info || !controls) return;
    if (pageData.total === 0) {
        info.textContent = SES.i18n.t('common.page.totalZero');
        controls.innerHTML = '';
        return;
    }

    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);
    info.textContent = SES.i18n.t('common.page.info', [pageData.total, start, end]);

    let html = '';
    
    // Prev
    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="#" onclick="event.preventDefault(); loadTodos(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="#" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-left"></i></a></li>`;
    }

    // ページ番号はタスク一覧と同じく省略して枠内に収める（#951）
    const items = (window.SES && SES.pagination && typeof SES.pagination.pageRange === 'function')
        ? SES.pagination.pageRange(pageData.current, pageData.pages)
        : Array.from({ length: pageData.pages }, (_, index) => index + 1);
    items.forEach(function (i) {
        if (i === '...') {
            html += `<li class="page-item disabled"><span class="page-link bg-dark border-secondary text-muted">...</span></li>`;
        } else if (i === pageData.current) {
            html += `<li class="page-item active"><a class="page-link bg-primary border-primary" href="#" onclick="event.preventDefault()">${i}</a></li>`;
        } else {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="#" onclick="event.preventDefault(); loadTodos(${i})">${i}</a></li>`;
        }
    });

    // Next
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="#" onclick="event.preventDefault(); loadTodos(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="#" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-right"></i></a></li>`;
    }

    controls.innerHTML = html;
}

// 行クリックハンドラ。対象の画面がある通知は既読にして開く。無い通知は既読にするだけ。
async function handleRowClick(e, id, url) {
    if (e.target.closest('button, a')) return;
    if (url && url !== '#') {
        await openNotification(e, id, url);
        return;
    }
    try {
        await SES.api.put(`/api/notifications/${id}/read`, {});
        loadTodos(1);
        SES.notification.load();
    } catch (err) {
        console.error(err);
    }
}

// 通知の対象の画面を開く（#1767）。別のタブで開く操作は browser に任せる。既読にできなくても画面は開く。
async function openNotification(e, id, url) {
    if (e.ctrlKey || e.metaKey || e.shiftKey) return;
    e.preventDefault();
    try {
        await SES.api.put(`/api/notifications/${id}/read`, {});
    } catch (err) {
        console.error(err);
    }
    window.location.href = url;
}

// 既読にするボタンハンドラ
async function markAsRead(e, id) {
    e.stopPropagation();
    try {
        await SES.api.put(`/api/notifications/${id}/read`, {});
        loadTodos(1);
        SES.notification.load();
    } catch (err) {
        console.error(err);
    }
}

// すべて既読にする
async function markAllAsRead() {
    try {
        await SES.api.put('/api/notifications/read-all', {});
        SES.toast.success(SES.i18n.t('todo.msg.mark_all_read_success'));
        loadTodos(1);
        SES.notification.load();
    } catch (err) {
        console.error(err);
    }
}
