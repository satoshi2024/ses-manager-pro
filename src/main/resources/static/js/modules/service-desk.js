/**
 * サービスデスク・問い合わせ管理フロントエンドモジュール
 * 画面文言は SES.i18n.t（messages の servicedesk.* 等）から取る（RB-I18N P3-N2-8）。
 */
$(function () {
    const $container = $('[data-request-id]');
    if ($container.length > 0) {
        initDetailPage($container.data('request-id'));
    } else if ($('#requestsTable').length > 0) {
        initListPage();
    }
});

function sdT(key, ...args) {
    return SES.i18n.t(key, ...args);
}

/**
 * 一覧画面の初期化
 */
function initListPage() {
    let currentPage = 1;
    const pageSize = 10;

    loadCustomersForSelect();
    loadOwnerOptions(function (options) { fillOwnerSelect('#newOwnerUserId', options, null, null, false); });
    loadRequests(currentPage);

    // 顧客が決まったら、その顧客を閲覧できる担当者だけに候補を絞る（#333）。
    // 絞り込みで外れた選択済み担当者は保持せず未割当に戻す（最終担保はserver側検証）。
    $('#newCustomerId').on('change', function () {
        const customerId = $(this).val() ? Number($(this).val()) : null;
        const selectedOwner = $('#newOwnerUserId').val() ? Number($('#newOwnerUserId').val()) : null;
        loadOwnerOptions(function (options) {
            fillOwnerSelect('#newOwnerUserId', options, selectedOwner, null, false);
        }, customerId);
    });

    $('#searchForm').on('submit', function (e) {
        e.preventDefault();
        currentPage = 1;
        loadRequests(currentPage);
    });

    $('#resetBtn').on('click', function () {
        $('#searchForm')[0].reset();
        currentPage = 1;
        loadRequests(currentPage);
    });

    $('#newRequestForm').on('submit', function (e) {
        e.preventDefault();
        saveNewRequest();
    });

    $('#btnExportCsv').on('click', function () {
        const params = new URLSearchParams({
            keyword: $('#keyword').val() || '',
            status: $('#statusFilter').val() || '',
            priority: $('#priorityFilter').val() || '',
            category: $('#categoryFilter').val() || ''
        });
        window.location.href = '/api/service-desk/requests/export?' + params.toString();
    });

    function loadRequests(page) {
        const params = {
            current: page,
            size: pageSize,
            keyword: $('#keyword').val(),
            status: $('#statusFilter').val(),
            priority: $('#priorityFilter').val(),
            category: $('#categoryFilter').val()
        };

        $('#requestsTableBody').html('<tr><td colspan="10" class="text-center py-4 text-secondary"><div class="spinner-border spinner-border-sm me-2"></div>'
            + escapeHtml(sdT('common.loading')) + '</td></tr>');

        $.ajax({
            url: '/api/service-desk/requests',
            type: 'GET',
            data: params,
            headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
            success: function (res) {
                if (res.code === 200) {
                    renderTable(res.data);
                } else {
                    if (window.Toast) window.Toast.error(res.message || sdT('servicedesk.msg.loadFailed'));
                }
            },
            error: function () {
                if (window.Toast) window.Toast.error(sdT('error.networkError'));
            }
        });
    }

    function renderTable(pageData) {
        const records = pageData.records || [];
        const $tbody = $('#requestsTableBody').empty();

        if (records.length === 0) {
            $tbody.html('<tr><td colspan="10" class="text-center py-4 text-secondary">' + escapeHtml(sdT('servicedesk.list.empty')) + '</td></tr>');
            $('#pageInfo').text(sdT('servicedesk.list.count', 0));
            $('#pagination').empty();
            return;
        }

        records.forEach(function (r) {
            const statusBadge = getStatusBadge(r.status);
            const priorityBadge = getPriorityBadge(r.priority);
            const resolveDeadline = r.currentSlaClock ? formatDateTime(r.currentSlaClock.resolveDeadline) : '-';
            const isBreached = r.currentSlaClock && r.currentSlaClock.resolveBreached;
            const breachAlert = isBreached ? '<span class="badge bg-danger ms-1">' + escapeHtml(sdT('servicedesk.sla.breached')) + '</span>' : '';

            const row = `
                <tr>
                    <td>
                        <a href="/service-desk/requests/${r.id}" class="text-accent-blue fw-bold text-decoration-none">${escapeHtml(r.requestNo)}</a>
                        <div class="mt-1">${getPortalVisibilityBadge(r.portalVisible)}</div>
                    </td>
                    <td>${escapeHtml(r.customerName || '-')}</td>
                    <td><span class="badge bg-dark">${escapeHtml(categoryLabel(r.category))}</span></td>
                    <td>${priorityBadge}</td>
                    <td class="text-truncate" style="max-width: 250px;">
                        <a href="/service-desk/requests/${r.id}" class="text-white text-decoration-none">${escapeHtml(r.subject)}</a>
                    </td>
                    <td>${escapeHtml(r.ownerUserName || sdT('servicedesk.detail.unassigned'))}</td>
                    <td>${statusBadge}</td>
                    <td>${resolveDeadline} ${breachAlert}</td>
                    <td>${formatDateTime(r.createdAt)}</td>
                    <td class="text-end">
                        <a href="/service-desk/requests/${r.id}" class="btn btn-sm btn-outline-primary">
                            <i class="bi bi-eye me-1"></i>${escapeHtml(sdT('common.detail'))}
                        </a>
                    </td>
                </tr>
            `;
            $tbody.append(row);
        });

        renderPagination(pageData);
    }

    function renderPagination(pageData) {
        const total = pageData.total || 0;
        const current = pageData.current || 1;
        const pages = pageData.pages || 1;
        const size = pageData.size || 10;
        const start = total === 0 ? 0 : (current - 1) * size + 1;
        const end = Math.min(current * size, total);

        $('#pageInfo').text(sdT('servicedesk.list.pageInfo', total, start, end));

        const $ul = $('#pagination').empty();
        if (pages <= 1) return;

        $ul.append(`
            <li class="page-item ${current === 1 ? 'disabled' : ''}">
                <a class="page-link" href="#" data-page="${current - 1}">${escapeHtml(sdT('servicedesk.list.prev'))}</a>
            </li>
        `);

        for (let i = 1; i <= pages; i++) {
            if (i === 1 || i === pages || (i >= current - 2 && i <= current + 2)) {
                $ul.append(`
                    <li class="page-item ${i === current ? 'active' : ''}">
                        <a class="page-link" href="#" data-page="${i}">${i}</a>
                    </li>
                `);
            } else if (i === current - 3 || i === current + 3) {
                $ul.append('<li class="page-item disabled"><span class="page-link">...</span></li>');
            }
        }

        $ul.append(`
            <li class="page-item ${current === pages ? 'disabled' : ''}">
                <a class="page-link" href="#" data-page="${current + 1}">${escapeHtml(sdT('servicedesk.list.next'))}</a>
            </li>
        `);

        $ul.find('a.page-link').on('click', function (e) {
            e.preventDefault();
            const p = parseInt($(this).data('page'));
            if (!isNaN(p) && p > 0 && p <= pages && p !== current) {
                currentPage = p;
                loadRequests(currentPage);
            }
        });
    }

    function loadCustomersForSelect() {
        $.ajax({
            url: '/api/customers',
            type: 'GET',
            data: { current: 1, size: 500 },
            headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
            success: function (res) {
                if (res.code === 200 && res.data && res.data.records) {
                    const $sel = $('#newCustomerId').empty();
                    $sel.append('<option value="">' + escapeHtml(sdT('servicedesk.field.selectCustomer')) + '</option>');
                    res.data.records.forEach(function (c) {
                        $sel.append(`<option value="${c.id}">${escapeHtml(c.companyName)}</option>`);
                    });
                }
            }
        });
    }

    function saveNewRequest() {
        const payload = {
            customerId: $('#newCustomerId').val(),
            channel: $('#newChannel').val(),
            category: $('#newCategory').val(),
            priority: $('#newPriority').val(),
            subject: $('#newSubject').val(),
            description: $('#newDescription').val(),
            ownerUserId: $('#newOwnerUserId').val() ? Number($('#newOwnerUserId').val()) : null
        };

        $('#saveRequestBtn').prop('disabled', true);

        $.ajax({
            url: '/api/service-desk/requests',
            type: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
            success: function (res) {
                $('#saveRequestBtn').prop('disabled', false);
                if (res.code === 200) {
                    if (window.Toast) window.Toast.success(sdT('servicedesk.msg.created'));
                    bootstrap.Modal.getInstance($('#newRequestModal')[0]).hide();
                    $('#newRequestForm')[0].reset();
                    // 顧客未選択の状態に戻るため、候補も顧客文脈なしへ戻す。
                    loadOwnerOptions(function (options) {
                        fillOwnerSelect('#newOwnerUserId', options, null, null, false);
                    });
                    loadRequests(currentPage);
                } else {
                    if (window.Toast) window.Toast.error(res.message || sdT('servicedesk.msg.createFailed'));
                }
            },
            error: function (xhr) {
                $('#saveRequestBtn').prop('disabled', false);
                const msg = xhr.responseJSON ? xhr.responseJSON.message : sdT('servicedesk.msg.createError');
                if (window.Toast) window.Toast.error(msg);
            }
        });
    }
}

/**
 * 詳細画面の初期化
 */
function initDetailPage(requestId) {
    let currentDetail = null;
    let ownerOptions = [];
    loadDetail(requestId);

    $('#editRequestForm').on('submit', function (e) {
        e.preventDefault();
        saveEdit(requestId);
    });

    $('#commentForm').on('submit', function (e) {
        e.preventDefault();
        submitComment(requestId);
    });

    function loadDetail(id) {
        $.ajax({
            url: `/api/service-desk/requests/${id}`,
            type: 'GET',
            headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
            success: function (res) {
                if (res.code === 200) {
                    renderDetail(res.data);
                } else {
                    renderDetailError(res.message || sdT('servicedesk.msg.detailLoadFailed'));
                }
            },
            error: function (xhr) {
                // 存在しない・削除済み・権限の無い詳細は404。読み込み中のまま残さず、
                // 見つからない旨と一覧への誘導を画面自体に表示する（#339）。
                const serverMessage = xhr && xhr.responseJSON ? xhr.responseJSON.message : null;
                if (xhr && xhr.status === 404) {
                    renderDetailError(serverMessage || sdT('error.serviceDesk.requestNotFound'));
                } else {
                    renderDetailError(serverMessage || sdT('servicedesk.msg.detailLoadFailed'));
                }
            }
        });
    }

    function renderDetailError(message) {
        // 再読込失敗時に旧versionのまま保存できないよう、保持中の詳細を破棄し
        // 編集ボタン・編集フォームも無効化する（#339）。
        currentDetail = null;
        ownerOptions = [];
        $('#editRequestBtn').prop('disabled', true);
        $('#editRequestForm :input').prop('disabled', true);
        if (window.Toast) window.Toast.error(message);
        $('#breadcrumbReqNo').text(message);
        $('#requestNoBadge').text('-');
        $('#statusBadge').text('-');
        $('#priorityBadge').text('-');
        $('#categoryBadge').text('-');
        $('#portalVisibilityBadge').empty();
        $('#subjectHeader').text(message);
        $('#customerName').text('-');
        $('#ownerUserName').text('-');
        $('#createdAt').text('-');
        $('#descriptionText').text(sdT('servicedesk.detail.notFoundHint'));
        $('#metaContactName').text('-');
        $('#metaContractCode').text('-');
        $('#metaProjectName').text('-');
        $('#metaEngineerName').text('-');
        $('#metaChannel').text('-');
        $('#metaReopenCount').text('-');
        $('#statusActionButtons').empty();
        $('#slaCardBody').html('<div class="text-secondary small">' + escapeHtml(message) + '</div>');
        $('#commentsContainer').html('<div class="text-center py-3 text-secondary">' + escapeHtml(message) + '</div>');
        $('#csatCard').addClass('d-none');
        // 対象が無い状態でコメント投稿などの操作を残さない。
        $('#commentForm :input').prop('disabled', true);
    }

    function renderDetail(data) {
        currentDetail = data;
        $('#editRequestBtn').prop('disabled', false);
        $('#editRequestForm :input').prop('disabled', false);
        $('#commentForm :input').prop('disabled', false);
        // 編集モーダルへ現在値を入れる（担当者は候補に無い現在値も保持する、#333）。
        // 候補はこの問い合わせの顧客を閲覧できる担当者だけに絞る。
        fillOwnerSelect('#editOwnerUserId', ownerOptions, data.ownerUserId, data.ownerUserName);
        loadOwnerOptions(function (options) {
            ownerOptions = options;
            if (currentDetail && currentDetail.id === data.id) {
                fillOwnerSelect('#editOwnerUserId', ownerOptions,
                    currentDetail.ownerUserId, currentDetail.ownerUserName);
            }
        }, data.customerId);
        $('#editCategory').val(data.category);
        $('#editPriority').val(data.priority);
        $('#editSubject').val(data.subject);
        $('#editDescription').val(data.description);
        $('#breadcrumbReqNo').text(data.requestNo);
        $('#requestNoBadge').text(data.requestNo);
        // 置換後もidを残さないと次回の再描画で要素が見つからずバッジが古いままになる（#332）。
        $('#statusBadge').replaceWith(getStatusBadge(data.status, 'statusBadge'));
        $('#priorityBadge').replaceWith(getPriorityBadge(data.priority, 'priorityBadge'));
        $('#portalVisibilityBadge').html(getPortalVisibilityBadge(data.portalVisible));
        $('#categoryBadge').text(categoryLabel(data.category));
        $('#subjectHeader').text(data.subject);
        $('#customerName').text(data.customerName || '-');
        $('#createdAt').text(formatDateTime(data.createdAt));
        $('#ownerUserName').text(data.ownerUserName || sdT('servicedesk.detail.unassigned'));
        $('#descriptionText').text(data.description);

        // メタデータ
        $('#metaContactName').text(data.contactName || '-');
        $('#metaContractCode').text(relatedContractLabel(data));
        $('#metaProjectName').text(data.projectName || '-');
        $('#metaEngineerName').text(data.engineerName || '-');
        $('#metaChannel').text(channelLabel(data.channel));
        $('#metaReopenCount').text(data.reopenCount || 0);

        // アクションボタン
        renderActionButtons(data);

        // SLA カード
        renderSlaCard(data.currentSlaClock);

        // タイムライン・コメント
        // 返信の既定は問い合わせの公開範囲に合わせる（社内限定なら社内限定メモ。#360）。
        const defaultVisibility = defaultCommentVisibility(data.portalVisible);
        $('#visPortal').prop('checked', defaultVisibility === 'PORTAL_VISIBLE');
        $('#visInternal').prop('checked', defaultVisibility === 'INTERNAL');
        $('#portalNotVisibleWarning').toggleClass('d-none', data.portalVisible === true);
        renderComments(data.comments || [], data.stateEvents || [], data.portalVisible);

        // CSAT カード
        if (data.csatScore) {
            $('#csatCard').removeClass('d-none');
            $('#csatStars').text('★'.repeat(data.csatScore) + '☆'.repeat(5 - data.csatScore));
            $('#csatCommentText').text(data.csatComment || sdT('servicedesk.detail.noCsatComment'));
        } else {
            $('#csatCard').addClass('d-none');
        }
    }

    function saveEdit(id) {
        if (!currentDetail) return;
        const selectedOwner = $('#editOwnerUserId').val() ? Number($('#editOwnerUserId').val()) : null;
        const payload = {
            category: $('#editCategory').val(),
            priority: $('#editPriority').val(),
            subject: $('#editSubject').val(),
            description: $('#editDescription').val(),
            version: currentDetail.version
        };
        // 担当者が変わっていない時は送らない。候補に無い現在担当者（無効化済み等）を
        // そのまま送ると検証で弾かれ、件名だけの編集まで止まるため（部分更新、#333）。
        if (selectedOwner !== (currentDetail.ownerUserId || null)) {
            payload.ownerUserId = selectedOwner;
        }
        $('#saveEditBtn').prop('disabled', true);
        $.ajax({
            url: `/api/service-desk/requests/${id}`,
            type: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
            success: function (res) {
                $('#saveEditBtn').prop('disabled', false);
                if (res.code === 200) {
                    if (window.Toast) window.Toast.success(sdT('servicedesk.msg.updated'));
                    bootstrap.Modal.getInstance($('#editRequestModal')[0]).hide();
                    loadDetail(id);
                } else {
                    if (window.Toast) window.Toast.error(res.message || sdT('servicedesk.msg.updateFailed'));
                }
            },
            error: function (xhr) {
                $('#saveEditBtn').prop('disabled', false);
                const msg = xhr.responseJSON ? xhr.responseJSON.message : sdT('servicedesk.msg.updateFailed');
                if (window.Toast) window.Toast.error(msg);
            }
        });
    }

    function statusButton(cls, status, icon, labelKey) {
        return `<button class="btn ${cls} btn-sm btn-status" data-status="${status}"><i class="bi ${icon} me-1"></i>${escapeHtml(sdT(labelKey))}</button>`;
    }

    function renderActionButtons(data) {
        const $btns = $('#statusActionButtons').empty();
        const s = data.status;

        if (s === 'RECEIVED') {
            $btns.append(statusButton('btn-primary', 'IN_PROGRESS', 'bi-play-fill', 'servicedesk.action.start'));
            $btns.append(statusButton('btn-outline-warning', 'WAITING_CUSTOMER', 'bi-pause-fill', 'servicedesk.status.waitingCustomer'));
            $btns.append(statusButton('btn-outline-secondary', 'CLOSED', 'bi-x-circle', 'servicedesk.status.closed'));
        } else if (s === 'IN_PROGRESS') {
            $btns.append(statusButton('btn-warning', 'WAITING_CUSTOMER', 'bi-pause-fill', 'servicedesk.status.waitingCustomer'));
            $btns.append(statusButton('btn-success', 'RESOLVED', 'bi-check-circle', 'servicedesk.action.resolve'));
            $btns.append(statusButton('btn-outline-secondary', 'CLOSED', 'bi-x-circle', 'servicedesk.status.closed'));
        } else if (s === 'WAITING_CUSTOMER') {
            $btns.append(statusButton('btn-primary', 'IN_PROGRESS', 'bi-play-fill', 'servicedesk.action.resume'));
            $btns.append(statusButton('btn-success', 'RESOLVED', 'bi-check-circle', 'servicedesk.action.resolve'));
            $btns.append(statusButton('btn-outline-secondary', 'CLOSED', 'bi-x-circle', 'servicedesk.status.closed'));
        } else if (s === 'RESOLVED') {
            $btns.append(statusButton('btn-outline-secondary', 'CLOSED', 'bi-check-all', 'servicedesk.action.closeComplete'));
            $btns.append(statusButton('btn-outline-danger', 'REOPENED', 'bi-arrow-repeat', 'servicedesk.status.reopened'));
        } else if (s === 'CLOSED') {
            $btns.append(statusButton('btn-outline-danger', 'REOPENED', 'bi-arrow-repeat', 'servicedesk.status.reopened'));
        }

        $btns.find('.btn-status').on('click', function () {
            const nextStatus = $(this).data('status');
            changeStatus(data.id, nextStatus, data.version);
        });
    }

    function changeStatus(id, targetStatus, version) {
        Swal.fire({
            title: sdT('servicedesk.statusChange.title', statusLabel(targetStatus)),
            input: 'textarea',
            inputLabel: sdT('servicedesk.statusChange.inputLabel'),
            inputPlaceholder: sdT('servicedesk.statusChange.placeholder'),
            showCancelButton: true,
            confirmButtonText: sdT('servicedesk.statusChange.confirm'),
            cancelButtonText: sdT('common.cancel')
        }).then(function (result) {
            if (result.isConfirmed) {
                // APIの項目名は toStatus（以前は targetStatus を送っていたため必須検査で400になっていた）。
                // 理由が空なら送らず、serverが言語に依らない既定の理由を記録する（RB-I18N review P3-10）。
                const reason = result.value && result.value.trim() ? result.value.trim() : null;
                const payload = {
                    toStatus: targetStatus,
                    reason: reason,
                    version: version
                };
                $.ajax({
                    url: `/api/service-desk/requests/${id}/status`,
                    type: 'POST',
                    contentType: 'application/json',
                    data: JSON.stringify(payload),
                    headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
                    success: function (res) {
                        if (res.code === 200) {
                            if (window.Toast) window.Toast.success(sdT('servicedesk.msg.statusUpdated'));
                            loadDetail(id);
                        } else {
                            if (window.Toast) window.Toast.error(res.message || sdT('error.updateFailed'));
                        }
                    },
                    error: function (xhr) {
                        const msg = xhr.responseJSON ? xhr.responseJSON.message : sdT('error.updateFailed');
                        if (window.Toast) window.Toast.error(msg);
                    }
                });
            }
        });
    }

    function renderSlaCard(clock) {
        if (!clock) {
            $('#slaCardBody').html('<div class="text-secondary small">' + escapeHtml(sdT('servicedesk.sla.notApplied')) + '</div>');
            return;
        }

        const isBreached = clock.resolveBreached;
        const isPaused = clock.status === 'PAUSED';
        let cardClass = isBreached ? 'sla-card-breached' : (isPaused ? 'sla-card-paused' : 'sla-card-running');
        $('#slaCard').removeClass('sla-card-running sla-card-paused sla-card-breached').addClass(cardClass);

        const breachedBadge = '<span class="badge bg-danger">' + escapeHtml(sdT('servicedesk.sla.breached')) + '</span>';
        const achievedBadge = '<span class="badge bg-success">' + escapeHtml(sdT('servicedesk.sla.completed')) + '</span>';

        const respDeadline = formatDateTime(clock.responseDeadline);
        const respActual = clock.firstRespondedAt ? formatDateTime(clock.firstRespondedAt) : sdT('servicedesk.sla.notResponded');
        const respBreachedBadge = clock.responseBreached ? breachedBadge : achievedBadge;

        const resolveDeadline = formatDateTime(clock.resolveDeadline);
        const resolveActual = clock.resolvedAt ? formatDateTime(clock.resolvedAt)
            : (clock.status === 'COMPLETED' ? sdT('servicedesk.sla.done') : sdT('servicedesk.status.inProgress'));
        const resolveBreachedBadge = clock.resolveBreached ? breachedBadge : (clock.status === 'COMPLETED' ? achievedBadge : '');

        const pauseInfo = clock.totalPauseMinutes > 0
            ? `<div class="text-secondary small mt-1"><i class="bi bi-pause-circle me-1"></i>${escapeHtml(sdT('servicedesk.sla.totalPause', clock.totalPauseMinutes))}</div>` : '';

        const html = `
            <div class="mb-3">
                <div class="d-flex justify-content-between align-items-center mb-1">
                    <span class="text-secondary small">${escapeHtml(sdT('servicedesk.sla.responseTarget'))}</span>
                    ${clock.firstRespondedAt ? respBreachedBadge : ''}
                </div>
                <div class="text-white small">${escapeHtml(sdT('servicedesk.sla.deadline', respDeadline))}</div>
                <div class="text-secondary small">${escapeHtml(sdT('servicedesk.sla.actual', respActual))}</div>
            </div>
            <div class="border-top border-dark pt-2">
                <div class="d-flex justify-content-between align-items-center mb-1">
                    <span class="text-secondary small">${escapeHtml(sdT('servicedesk.sla.resolveTarget'))}</span>
                    ${resolveBreachedBadge}
                </div>
                <div class="text-white small fw-bold">${escapeHtml(sdT('servicedesk.sla.deadline', resolveDeadline))}</div>
                <div class="text-secondary small">${escapeHtml(sdT('servicedesk.sla.actual', resolveActual))}</div>
                ${pauseInfo}
            </div>
        `;
        $('#slaCardBody').html(html);
    }

    function renderComments(comments, stateEvents, portalVisible) {
        const $container = $('#commentsContainer').empty();
        const items = timelineItems(comments, stateEvents || []);
        if (items.length === 0) {
            $container.html('<div class="text-center py-3 text-secondary">' + escapeHtml(sdT('servicedesk.comment.empty')) + '</div>');
            return;
        }

        items.forEach(function (item) {
            if (item.kind === 'stateEvent') {
                const e = item.event;
                const actor = e.actorName || (e.actorType === 'SYSTEM'
                    ? sdT('servicedesk.timeline.systemActor')
                    : sdT(e.actorType === 'PORTAL_USER'
                        ? 'servicedesk.comment.authorCustomer' : 'servicedesk.comment.authorInternal'));
                const reasonHtml = e.reason
                    ? `<div class="text-white" style="white-space: pre-wrap;">${escapeHtml(sdT('servicedesk.timeline.reason', e.reason))}</div>` : '';
                $container.append(`
                <div class="card border-0 mb-3 comment-internal p-3 rounded shadow-sm">
                    <div class="d-flex justify-content-between align-items-center mb-2">
                        <div>
                            <span class="badge bg-secondary me-2"><i class="bi bi-arrow-repeat me-1"></i>${escapeHtml(stateEventLabel(e))}</span>
                            <strong class="text-white">${escapeHtml(actor)}</strong>
                        </div>
                        <span class="text-secondary small">${formatDateTime(e.createdAt)}</span>
                    </div>
                    ${reasonHtml}
                </div>
            `);
                return;
            }
            const c = item.comment;
            const isInternal = c.visibility !== 'PORTAL_VISIBLE';
            const boxClass = isInternal ? 'comment-internal' : 'comment-portal';
            const badge = commentVisibilityBadge(c.visibility, portalVisible);
            const author = c.authorType === 'INTERNAL_USER'
                ? sdT('servicedesk.comment.authorInternal') : sdT('servicedesk.comment.authorCustomer');

            const html = `
                <div class="card border-0 mb-3 ${boxClass} p-3 rounded shadow-sm">
                    <div class="d-flex justify-content-between align-items-center mb-2">
                        <div>
                            ${badge}
                            <strong class="text-white">${escapeHtml(c.authorName)}</strong>
                            <span class="text-secondary small ms-2">${escapeHtml(author)}</span>
                        </div>
                        <span class="text-secondary small">${formatDateTime(c.createdAt)}</span>
                    </div>
                    <div class="text-white" style="white-space: pre-wrap;">${escapeHtml(c.commentText)}</div>
                </div>
            `;
            $container.append(html);
        });
    }

    function submitComment(requestId) {
        const text = $('#commentTextInput').val();
        const vis = $('input[name="visibility"]:checked').val();

        if (!text.trim()) {
            if (window.Toast) window.Toast.error(sdT('servicedesk.comment.required'));
            return;
        }

        $('#submitCommentBtn').prop('disabled', true);

        const payload = {
            commentText: text,
            visibility: vis
        };

        $.ajax({
            url: `/api/service-desk/requests/${requestId}/comments`,
            type: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
            success: function (res) {
                $('#submitCommentBtn').prop('disabled', false);
                if (res.code === 200) {
                    if (window.Toast) window.Toast.success(sdT('servicedesk.comment.posted'));
                    $('#commentTextInput').val('');
                    loadDetail(requestId);
                } else {
                    if (window.Toast) window.Toast.error(res.message || sdT('servicedesk.comment.postFailed'));
                }
            },
            error: function () {
                $('#submitCommentBtn').prop('disabled', false);
                if (window.Toast) window.Toast.error(sdT('servicedesk.comment.postError'));
            }
        });
    }
}

// ユーティリティ
const SD_STATUS_LABEL_KEYS = {
    RECEIVED: 'servicedesk.status.received',
    IN_PROGRESS: 'servicedesk.status.inProgress',
    WAITING_CUSTOMER: 'servicedesk.status.waitingCustomer',
    RESOLVED: 'servicedesk.status.resolved',
    CLOSED: 'servicedesk.status.closed',
    REOPENED: 'servicedesk.status.reopened'
};

const SD_CATEGORY_LABEL_KEYS = {
    CONTRACT: 'servicedesk.category.contract',
    BILLING: 'servicedesk.category.billing',
    ATTENDANCE: 'servicedesk.category.attendance',
    QUALITY: 'servicedesk.category.quality',
    SYSTEM: 'servicedesk.category.system',
    OTHER: 'servicedesk.category.other'
};

const SD_CHANNEL_LABEL_KEYS = {
    PORTAL: 'servicedesk.channel.portal',
    EMAIL: 'servicedesk.channel.email',
    PHONE: 'servicedesk.channel.phone',
    MEETING: 'servicedesk.channel.meeting',
    INTERNAL: 'servicedesk.channel.internal'
};

/** 既知のコードは表示名にし、未知のコードはそのまま出す（未登録keyを表示しない）。 */
function labelFor(keys, code) {
    if (!code) return '-';
    return keys[code] ? sdT(keys[code]) : String(code);
}

/** 役割の表示名。DB値（管理者・営業・マネージャー等）を既存の enum.userRole.* へ寄せる。 */
function roleLabel(role) {
    if (!role) return '';
    return (typeof SES !== 'undefined' && SES.i18n && SES.i18n.e)
        ? SES.i18n.e('userRole', role) : String(role);
}

/** コメントと状態変更履歴を時系列に混ぜる（#336）。同刻は状態変更を先に置く。 */
function timelineItems(comments, stateEvents) {
    const items = (stateEvents || []).map(function (e) {
        return { kind: 'stateEvent', event: e, at: e.createdAt || '' };
    }).concat((comments || []).map(function (c) {
        return { kind: 'comment', comment: c, at: c.createdAt || '' };
    }));
    return items.sort(function (a, b) {
        if (a.at !== b.at) return a.at < b.at ? -1 : 1;
        if (a.kind !== b.kind) return a.kind === 'stateEvent' ? -1 : 1;
        return 0;
    });
}

/** 状態変更履歴の見出し（内部コードではなく表示名、#336/#340）。 */
function stateEventLabel(event) {
    if (!event || !event.fromStatus) {
        return sdT('servicedesk.timeline.created');
    }
    return sdT('servicedesk.timeline.statusChange', statusLabel(event.fromStatus), statusLabel(event.toStatus));
}

/** 担当者候補を取得する（割当可能な担当者だけ。顧客文脈では顧客scopeでも絞る、#333）。 */
function loadOwnerOptions(callback, customerId) {
    $.ajax({
        url: '/api/service-desk/requests/owner-options'
            + (customerId ? '?customerId=' + encodeURIComponent(customerId) : ''),
        type: 'GET',
        headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
        success: function (res) {
            callback(res.code === 200 && Array.isArray(res.data) ? res.data : []);
        },
        error: function () { callback([]); }
    });
}

/**
 * 担当者selectの選択肢。現在担当者が候補に無い場合（無効化・役割変更）も
 * 現在値として残し、開いただけで未割当に変わらないようにする（#333）。
 */
function ownerOptionList(options, currentId, currentName, preserveCurrent) {
    // preserveCurrent=false（起票時）は候補に無い選択を保持せず未割当に戻す。
    // 既定（詳細編集）は候補に無い現在担当者も現在値として残す。
    const preserve = preserveCurrent !== false;
    let found = false;
    const candidates = (options || []).map(function (u) {
        const selected = currentId != null && Number(u.id) === Number(currentId);
        if (selected) found = true;
        return {
            value: String(u.id),
            // usernameは候補APIが返さない（開示しない）ためfallbackにも使わない。
            // 役割はDB値（日本語原値）をそのまま出さず、既存の enum.userRole.* で表示する。
            label: (u.realName || String(u.id)) + (u.role ? ' (' + roleLabel(u.role) + ')' : ''),
            selected: selected
        };
    });
    const list = [{
        value: '',
        label: sdT('servicedesk.detail.unassigned'),
        selected: preserve ? !currentId : !found
    }].concat(candidates);
    if (preserve && currentId != null && !found) {
        list.push({ value: String(currentId), label: currentName || String(currentId), selected: true });
    }
    return list;
}

function fillOwnerSelect(selector, options, currentId, currentName, preserveCurrent) {
    const $sel = $(selector);
    if (!$sel.length) return;
    $sel.empty();
    ownerOptionList(options, currentId, currentName, preserveCurrent).forEach(function (o) {
        $sel.append('<option value="' + escapeHtml(o.value) + '"' + (o.selected ? ' selected' : '')
            + '>' + escapeHtml(o.label) + '</option>');
    });
}

function statusLabel(status) {
    return labelFor(SD_STATUS_LABEL_KEYS, status);
}

function categoryLabel(category) {
    return labelFor(SD_CATEGORY_LABEL_KEYS, category);
}

/** API DTOの項目名は contractNo（contractCodeではない、#334）。 */
function relatedContractLabel(data) {
    return (data && data.contractNo) || '-';
}

function channelLabel(channel) {
    return labelFor(SD_CHANNEL_LABEL_KEYS, channel);
}

function badgeIdAttr(elementId) {
    return elementId ? ' id="' + escapeHtml(elementId) + '"' : '';
}

function getStatusBadge(status, elementId) {
    const idAttr = badgeIdAttr(elementId);
    switch (status) {
        case 'RECEIVED':
            return '<span' + idAttr + ' class="badge bg-primary">' + escapeHtml(statusLabel(status)) + '</span>';
        case 'IN_PROGRESS':
            return '<span' + idAttr + ' class="badge bg-info text-dark">' + escapeHtml(statusLabel(status)) + '</span>';
        case 'WAITING_CUSTOMER':
            return '<span' + idAttr + ' class="badge bg-warning text-dark">' + escapeHtml(statusLabel(status)) + '</span>';
        case 'RESOLVED':
            return '<span' + idAttr + ' class="badge bg-success">' + escapeHtml(statusLabel(status)) + '</span>';
        case 'CLOSED':
            return '<span' + idAttr + ' class="badge bg-secondary">' + escapeHtml(statusLabel(status)) + '</span>';
        case 'REOPENED':
            return '<span' + idAttr + ' class="badge bg-danger">' + escapeHtml(statusLabel(status)) + '</span>';
        default:
            return `<span${idAttr} class="badge bg-dark">${escapeHtml(status || '-')}</span>`;
    }
}

function getPriorityBadge(priority, elementId) {
    const idAttr = badgeIdAttr(elementId);
    switch (priority) {
        case 'P0':
            return '<span' + idAttr + ' class="badge bg-danger fw-bold">' + escapeHtml(sdT('servicedesk.priority.p0')) + '</span>';
        case 'P1':
            return '<span' + idAttr + ' class="badge bg-warning text-dark fw-bold">' + escapeHtml(sdT('servicedesk.priority.p1')) + '</span>';
        case 'P2':
            return '<span' + idAttr + ' class="badge bg-info text-dark">' + escapeHtml(sdT('servicedesk.priority.p2')) + '</span>';
        case 'P3':
            return '<span' + idAttr + ' class="badge bg-secondary">' + escapeHtml(sdT('servicedesk.priority.p3')) + '</span>';
        default:
            return `<span${idAttr} class="badge bg-dark">${escapeHtml(priority || '-')}</span>`;
    }
}

/**
 * 返信の公開範囲の既定値（#360）。問い合わせ自体が顧客ポータルの対象外（社内限定）の間は
 * 顧客に届かない公開返信を既定にせず、社内限定メモにする。値が無い場合も公開側へ倒さない。
 */
function defaultCommentVisibility(portalVisible) {
    return portalVisible === true ? 'PORTAL_VISIBLE' : 'INTERNAL';
}

/**
 * コメントの公開範囲バッジ（#360）。公開設定でも問い合わせ自体がポータル対象外なら
 * 「ポータル公開」とだけ出さず、現在は顧客に表示されていないことを示す。
 * 未知の公開範囲は公開側へ倒さず社内限定として扱う。
 */
function commentVisibilityBadge(visibility, portalVisible) {
    if (visibility !== 'PORTAL_VISIBLE') {
        return '<span class="badge bg-warning text-dark me-2"><i class="bi bi-lock-fill me-1"></i>'
            + escapeHtml(sdT('servicedesk.comment.internalBadge')) + '</span>';
    }
    if (portalVisible === true) {
        return '<span class="badge bg-primary me-2"><i class="bi bi-globe me-1"></i>'
            + escapeHtml(sdT('servicedesk.comment.portalBadge')) + '</span>';
    }
    return '<span class="badge bg-secondary me-2"><i class="bi bi-eye-slash me-1"></i>'
        + escapeHtml(sdT('servicedesk.comment.portalBadgeNotVisible')) + '</span>';
}

/**
 * 顧客ポータルへ出す範囲の問い合わせかを示すバッジ（W2 r2 P3-5）。portalVisible はサーバー側の公開範囲policyの判定
 * （portal起票、または公開開始時刻以降の作成）。顧客ポータルの子スイッチがOFFの間は「顧客公開対象」でも顧客には
 * 表示されないため、title の補足文で示す。値が無い場合は社内限定として扱う（公開側へ倒さない）。
 */
function getPortalVisibilityBadge(portalVisible) {
    const visible = portalVisible === true;
    const label = SES.i18n.t(visible ? 'servicedesk.portalVisibility.visible' : 'servicedesk.portalVisibility.internal');
    const hint = SES.i18n.t(visible ? 'servicedesk.portalVisibility.visibleHint'
        : 'servicedesk.portalVisibility.internalHint');
    const cls = visible ? 'bg-warning text-dark' : 'bg-secondary';
    const icon = visible ? 'bi-eye' : 'bi-eye-slash';
    return `<span class="badge ${cls}" data-portal-visible="${visible}" title="${escapeHtml(hint)}">`
        + `<i class="bi ${icon} me-1" aria-hidden="true"></i>${escapeHtml(label)}</span>`;
}

function formatDateTime(dtStr) {
    if (!dtStr) return '-';
    return dtStr.replace('T', ' ').substring(0, 16);
}

function escapeHtml(str) {
    if (str === null || str === undefined || str === '') return '';
    return String(str)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#039;');
}
