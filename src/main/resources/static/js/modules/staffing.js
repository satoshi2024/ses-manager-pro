// ============================================================
// staffing-capacity-planning（S12）: ポジションボード/要員タイムライン/配置モーダル
// 過配賦になる操作はservice層が拒否し、D&D失敗時はカードを元の位置へ戻す（design §3）。
// ============================================================
window.SES_staffing = (function () {
    'use strict';

    const TYPE_PROJECT = '案件';
    const TYPE_INTERNAL = '社内';
    const TYPE_BENCH = '待機';
    const STATUS_DRAFT = '下書き';
    const STATUS_CONFIRMED = '確定';

    const t = function (key, fallback) {
        return (window.SES && SES.i18n && SES.i18n.t) ? SES.i18n.t(key) : fallback;
    };

    /** 過配賦例外の承認状態バッジ（却下は承認待ちと区別する。#1246）。 */
    function approvalBadge(alloc) {
        if (alloc.approvalStatus === 'approved') {
            return '<span class="badge bg-success text-light ms-1">' + t('staffing.timeline.approval.approved', '承認済') + '</span>';
        }
        if (alloc.approvalStatus === 'rejected') {
            return '<span class="badge bg-danger text-light ms-1">' + t('staffing.timeline.approval.rejected', '却下') + '</span>';
        }
        if (alloc.approvalStatus === 'requested' || alloc.approvalStatus === 'in_review' || alloc.approvalStatus === 'returned') {
            return '<span class="badge bg-warning text-dark ms-1">' + t('staffing.timeline.approval.pending', '承認待ち') + '</span>';
        }
        return '';
    }

    /**
     * 過配賦例外の承認申請ボタン（#1246）。例外理由のある下書きで、未申請・却下・
     * 取下げ・競合のときに出す。保存時点では過配賦でなくても、他の配置が先に確定
     * すれば確定時点で過配賦になるため、保存し直さなくてもその場で（再）申請できる。
     */
    function btnRequestApproval(alloc, cls) {
        const isActual = alloc.sourceContractId != null;
        const pending = ['requested', 'in_review', 'returned'].includes(alloc.approvalStatus);
        if (isActual || alloc.status !== STATUS_DRAFT || !alloc.exceptionReason
                || alloc.approvalStatus === 'approved' || pending) {
            return '';
        }
        const label = alloc.approvalStatus === 'rejected'
            ? t('staffing.timeline.rerequestApproval', '再申請')
            : t('staffing.timeline.requestApproval', '承認申請');
        return '<button type="button" class="btn btn-sm btn-outline-warning py-0 px-1 ' + cls + '" data-alloc-id="'
            + alloc.id + '">' + label + '</button>';
    }

    // ---------------- 配置モーダル（共有） ----------------

    let modalEngineerId = null;   // 保存先の要員ID
    let modalProjectId = null;    // 案件が固定されている場合の案件ID（案件詳細）
    let modalAllocationId = null; // null=新規
    let modalVersion = null;

    /**
     * 配置の作成/編集モーダルを開く。
     * @param opts {engineerId, engineerName, allocation(既存), positionId(既定), projectId}
     */
    function openAllocationModal(opts) {
        modalEngineerId = opts.engineerId;
        modalProjectId = opts.projectId != null ? opts.projectId : null;
        modalAllocationId = opts.allocation ? opts.allocation.id : null;
        modalVersion = opts.allocation ? opts.allocation.version : null;

        $('#sa-engineer-name').text(opts.engineerName || '—');
        $('#sa-engineer-name').data('engineer-id', modalEngineerId);
        $('#sa-engineer-select-wrap').toggleClass('d-none', opts.engineerId != null);
        $('#sa-engineer-name-wrap').toggleClass('d-none', opts.engineerId == null);
        const alloc = opts.allocation || {};
        $('#sa-id').val(modalAllocationId || '');
        $('#sa-type').val(alloc.allocationType || TYPE_PROJECT);
        $('#sa-startDate').val(alloc.startDate || '');
        $('#sa-endDate').val(alloc.endDate || '');
        $('#sa-percent').val(alloc.allocationPercent != null ? alloc.allocationPercent : '100');
        $('#sa-exceptionReason').val(alloc.exceptionReason || '');
        $('#sa-projectId').empty().append($('<option>').val('').text('—'));
        $('#sa-positionId').empty();
        if (opts.projectId != null) {
            loadPositions(opts.projectId, alloc.positionId != null ? alloc.positionId : (opts.positionId != null ? opts.positionId : null));
        } else {
            // 要員詳細など案件が固定されていない画面では案件一覧を読み込む（#1164）。
            // 編集時は既存配置の案件・ポジションを選択状態にする。
            loadProjectOptions(alloc.projectId != null ? alloc.projectId : null,
                alloc.positionId != null ? alloc.positionId : null);
        }
        onTypeChanged();
        if (opts.engineerId == null) {
            loadEngineerOptions();
        }
        bootstrap.Modal.getOrCreateInstance(document.getElementById('staffingAllocationModal')).show();
    }

    function onTypeChanged() {
        const type = $('#sa-type').val();
        $('#sa-position-wrap').toggleClass('d-none', type !== TYPE_PROJECT);
        $('#sa-project-wrap').toggleClass('d-none', type !== TYPE_PROJECT || modalProjectId != null);
        $('#sa-internal-hint').toggleClass('d-none', type === TYPE_PROJECT);
    }

    /** 案件optionsをロードしてセレクトへ入れる（要員詳細用。#1164）。 */
    function loadProjectOptions(selectedProjectId, selectedPositionId) {
        $.ajax({
            url: '/api/projects/options',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) { return; }
                const select = $('#sa-projectId');
                select.empty().append($('<option>').val('').text('—'));
                (res.data || []).forEach(function (project) {
                    $('<option>').val(project.id).text(project.name || project.id).appendTo(select);
                });
                if (selectedProjectId != null) {
                    select.val(String(selectedProjectId));
                    loadPositions(selectedProjectId, selectedPositionId);
                }
            }
        });
    }

    /** 案件配下のポジションをロードしてセレクトへ入れる。 */
    function loadPositions(projectId, selectedPositionId) {
        $.ajax({
            url: '/api/projects/' + projectId + '/positions',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) { return; }
                const select = $('#sa-positionId');
                select.empty();
                (res.data || []).forEach(function (p) {
                    $('<option>').val(p.id).text(p.positionNo + ' ' + (p.roleName || '') + (p.status ? ' [' + p.status + ']' : '')).appendTo(select);
                });
                if (selectedPositionId != null) { select.val(String(selectedPositionId)); }
            }
        });
    }

    /** 要員optionsをロードしてセレクトへ入れる（board用）。 */
    function loadEngineerOptions() {
        $.ajax({
            url: '/api/engineers/options',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) { return; }
                const select = $('#sa-engineerId');
                select.empty();
                (res.data || []).forEach(function (e) {
                    $('<option>').val(e.id).text(e.name || e.id).appendTo(select);
                });
                const current = $('#sa-engineer-name').data('engineer-id');
                if (current != null) { select.val(String(current)); }
            }
        });
    }

    /** 案件セレクト変更でポジションを再ロードする。 */
    function bindProjectSelect() {
        $(document).on('change', '#sa-projectId', function () {
            const projectId = $(this).val();
            if (!projectId) {
                $('#sa-positionId').empty();
                return;
            }
            loadPositions(Number(projectId), null);
        });
    }

    function saveAllocation() {
        const selectId = $('#sa-engineerId').val();
        const engineerId = selectId ? Number(selectId) : ($('#sa-engineer-name').data('engineer-id') || null);
        if (!engineerId) {
            Toast.error(t('error.staffing.engineerRequired', '要員が指定されていません'));
            return;
        }
        const startDate = $('#sa-startDate').val();
        const endDate = $('#sa-endDate').val();
        if (!startDate) {
            Toast.error(t('error.staffing.startDateRequired', '開始日は必須です'));
            return;
        }
        if (endDate && endDate < startDate) {
            Toast.error(t('error.staffing.invalidPeriod', '終了日は開始日以降を指定してください'));
            return;
        }
        if ($('#sa-type').val() === TYPE_PROJECT && !$('#sa-positionId').val()) {
            Toast.error(t('error.staffing.positionRequired', '案件配置にはポジションが必要です'));
            return;
        }
        const payload = {
            id: $('#sa-id').val() ? Number($('#sa-id').val()) : null,
            allocationType: $('#sa-type').val(),
            positionId: $('#sa-type').val() === TYPE_PROJECT && $('#sa-positionId').val()
                ? Number($('#sa-positionId').val()) : null,
            startDate: startDate,
            endDate: endDate || null,
            allocationPercent: Number($('#sa-percent').val()),
            exceptionReason: $('#sa-exceptionReason').val() || null,
            version: modalVersion
        };
        const url = '/api/engineers/' + engineerId + '/allocations';
        $.ajax({
            url: url,
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('error.systemError', 'エラーが発生しました'));
                    return;
                }
                bootstrap.Modal.getInstance(document.getElementById('staffingAllocationModal')).hide();
                Toast.success(t('staffing.msg.saved', '配置を保存しました'));
                reloadCurrentView();
            },
            error: function (xhr) {
                // 失敗理由は common.js の共通ハンドラが表示する（重ねて通知しない。#177）
            }
        });
    }

    function confirmAllocation(allocationId, engineerId) {
        $.ajax({
            url: '/api/engineers/' + engineerId + '/allocations/' + allocationId + '/confirm',
            method: 'POST',
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('error.systemError', 'エラーが発生しました'));
                    return;
                }
                Toast.success(t('staffing.msg.confirmed', '配置を確定しました'));
                reloadCurrentView();
            },
            error: function (xhr) {
                // 失敗理由は common.js の共通ハンドラが表示する（重ねて通知しない。#177）
            }
        });
    }

    /** 過配賦例外の承認申請（却下後の再申請を含む。#1246）。 */
    function requestExceptionApproval(allocationId, engineerId) {
        $.ajax({
            url: '/api/engineers/' + engineerId + '/allocations/' + allocationId + '/exception-approval',
            method: 'POST',
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('error.systemError', 'エラーが発生しました'));
                    return;
                }
                Toast.success(t('staffing.msg.approvalRequested', '過配賦例外の承認を申請しました。承認後に確定してください'));
                reloadCurrentView();
            },
            error: function (xhr) {
                // 失敗理由は common.js の共通ハンドラが表示する（重ねて通知しない。#177）
            }
        });
    }

    function discardAllocation(allocationId, engineerId) {
        Swal.fire({
            title: t('staffing.confirm.discardTitle', '配置を破棄しますか'),
            text: t('staffing.confirm.discardText', '破棄した配置は一覧から除外されます'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('common.ok', 'OK'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        }).then(function (result) {
            if (!result.isConfirmed) { return; }
            $.ajax({
                url: '/api/engineers/' + engineerId + '/allocations/' + allocationId + '/discard',
                method: 'POST',
                success: function (res) {
                    if (res.code !== 200) {
                        Toast.error(res.message || t('error.systemError', 'エラーが発生しました'));
                        return;
                    }
                    Toast.success(t('staffing.msg.discarded', '配置を破棄しました'));
                    reloadCurrentView();
                },
                error: function (xhr) {
                    // 失敗理由は common.js の共通ハンドラが表示する（重ねて通知しない。#177）
                }
            });
        });
    }

    // ---------------- ポジションボード（案件詳細） ----------------

    let boardProjectId = null;
    let boardColumns = [];   // [{positionId, positionNo, roleName, requiredCount, filledCount, status, allocations:[card]}]
    let boardEngineerNameById = {};
    let boardAllocatable = false;   // 配置のボタンとドラッグを出してよいか（#1505）

    function initProjectBoard(projectId) {
        boardProjectId = projectId;
        loadBoard();
        bindBoardDragDrop();
    }

    function loadBoard() {
        $.ajax({
            url: '/api/projects/' + boardProjectId + '/board',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) {
                    $('#position-board-body').html('<div class="text-danger py-3">' + (res.message || SES.i18n.t('common.error')) + '</div>');
                    return;
                }
                renderBoard(res.data || { columns: [], benchAllocations: [] });
            },
            error: function (xhr) {
                $('#position-board-body').html('<div class="text-danger py-3">' + (xhr.responseJSON && (xhr.responseJSON.message || xhr.responseJSON.error) || SES.i18n.t('common.error')) + '</div>');
            }
        });
    }

    function renderBoard(data) {
        // 押すと404になる操作を出さないため、サーバーの判定に合わせてボタンを出し分ける（#1505）
        // 案件を変えられない人には、登録・編集・削除のボタンを出さない（#1776）。
        const operable = data.operable === true && (SES.action?.can('project.update') ?? true);
        boardAllocatable = data.allocatable === true;
        $('#position-board-add').toggleClass('d-none', !operable);
        boardColumns = (data.columns || []).map(function (col) {
            return {
                positionId: col.position.id,
                positionNo: col.position.positionNo,
                roleName: col.position.roleName,
                requiredCount: col.position.requiredCount,
                filledCount: col.filledCount,
                status: col.position.status,
                startDate: col.position.startDate || '',
                endDate: col.position.endDate || '',
                location: col.position.location || '',
                allocationPercent: col.position.allocationPercent != null ? col.position.allocationPercent : 100,
                skillsJson: col.position.skillsJson || '',
                unitPriceMin: col.position.unitPriceMin != null ? col.position.unitPriceMin : '',
                unitPriceMax: col.position.unitPriceMax != null ? col.position.unitPriceMax : '',
                version: col.position.version,
                allocations: col.allocations || []
            };
        });
        const $cols = $('#position-board-columns').empty();
        if (boardColumns.length === 0) {
            $cols.append('<div class="col-12 text-muted small py-3">' + t('staffing.board.noPositions', 'ポジションが未登録です') + '</div>');
        }
        boardColumns.forEach(function (col) {
            const $col = $('<div>').addClass('col-md-6 col-xl-4 mb-3');
            const $card = $('<div>').addClass('card bg-card border-dark shadow-sm h-100');
            const header =
                '<div class="card-header bg-transparent border-dark d-flex justify-content-between align-items-center py-2">' +
                '  <div class="d-flex align-items-center gap-2 flex-wrap">' +
                '    <span class="badge bg-primary">' + SES.escapeHtml(col.positionNo || '') + '</span>' +
                '    <span class="text-white fw-bold small">' + SES.escapeHtml(col.roleName || '—') + '</span>' +
                '    <span class="badge bg-secondary text-light">' + SES.escapeHtml(col.status || '') + '</span>' +
                '    <span class="badge bg-info text-dark">' + t('staffing.board.filledCount', '充足') + ' ' + (col.filledCount || 0) + '/' + (col.requiredCount || 0) + '</span>' +
                '  </div>' +
                '  <div class="d-flex gap-1">' +
                (boardAllocatable ? '    <button type="button" class="btn btn-sm btn-outline-primary py-0 px-1" data-action="add-allocation" data-position-id="' + col.positionId + '" title="' + t('staffing.timeline.add', '配置追加') + '"><i class="bi bi-person-plus"></i></button>' : '') +
                (operable ? '    <button type="button" class="btn btn-sm btn-outline-primary py-0 px-1" data-action="edit-position" data-position-id="' + col.positionId + '" title="' + t('staffing.board.positionEdit', '編集') + '"><i class="bi bi-pencil"></i></button>' +
                '    <button type="button" class="btn btn-sm btn-outline-danger py-0 px-1" data-action="delete-position" data-position-id="' + col.positionId + '" title="' + t('staffing.board.positionDelete', '削除') + '"><i class="bi bi-trash"></i></button>' : '') +
                '  </div>' +
                '</div>';
            const $body = $('<div>').addClass('card-body p-2 staff-drop-column').attr('data-position-id', col.positionId).css('min-height', '90px');
            col.allocations.forEach(function (alloc) {
                $body.append(cardElement(alloc));
            });
            $card.append(header).append($body);
            $col.append($card);
            $cols.append($col);
        });
        // 社内/待機列
        const bench = data.benchAllocations || [];
        const $bench = $('#position-board-bench').empty();
        bench.forEach(function (alloc) {
            $bench.append(cardElement(alloc));
        });
        bindCardDrag();
    }

    /** 範囲外の要員の配置カード。期間だけを出し、操作はできない（#1505）。 */
    function outOfScopeCardElement(alloc) {
        return $('<div>')
            .addClass('staff-alloc-card border rounded p-2 mb-1 small bg-dark bg-opacity-50')
            .attr('draggable', 'false')
            .append(
                '<div class="text-muted fw-bold">' + SES.escapeHtml(t('staffing.board.outOfScopeEngineer', '他組織の要員')) + '</div>' +
                '<div class="text-muted">' + SES.escapeHtml(alloc.startDate || '—') + ' 〜 ' + SES.escapeHtml(alloc.endDate || t('staffing.board.openEnd', '未定')) + '</div>'
            );
    }

    /** 配置カード要素（actualと、配置を変更できない案件ではドラッグ不可）。 */
    function cardElement(alloc) {
        if (alloc.outOfScope) {
            return outOfScopeCardElement(alloc);
        }
        const isActual = alloc.sourceContractId != null;
        const editable = boardAllocatable && !isActual;
        const isDraft = alloc.status === STATUS_DRAFT;
        const statusClass = isActual ? 'bg-success' : (isDraft ? 'bg-warning text-dark' : 'bg-primary');
        const statusLabel = isActual ? t('staffing.timeline.actual', '実績') : (isDraft ? t('staffing.timeline.draft', '下書き') : t('staffing.timeline.plan', '計画'));
        const approval = approvalBadge(alloc);
        const btnApproval = editable ? btnRequestApproval(alloc, 'staff-alloc-request-approval') : '';
        const btnEdit = !editable ? '' :
            '<button type="button" class="btn btn-sm btn-outline-secondary py-0 px-1 staff-alloc-edit" data-alloc-id="' + alloc.id + '" title="' + t('staffing.timeline.edit', '編集') + '"><i class="bi bi-pencil"></i></button>';
        const btnConfirm = !editable || !isDraft ? '' :
            '<button type="button" class="btn btn-sm btn-outline-success py-0 px-1 staff-alloc-confirm" data-alloc-id="' + alloc.id + '" title="' + t('staffing.timeline.confirm', '確定') + '"><i class="bi bi-check-lg"></i></button>';
        const btnDiscard = !editable ? '' :
            '<button type="button" class="btn btn-sm btn-outline-danger py-0 px-1 staff-alloc-discard" data-alloc-id="' + alloc.id + '" title="' + t('staffing.timeline.discard', '破棄') + '"><i class="bi bi-x-lg"></i></button>';
        return $('<div>')
            .addClass('staff-alloc-card border rounded p-2 mb-1 small bg-dark bg-opacity-50')
            .attr('draggable', editable ? 'true' : 'false')
            .attr('data-alloc-id', alloc.id)
            .attr('data-engineer-id', alloc.engineerId)
            .attr('data-position-id', alloc.positionId != null ? alloc.positionId : '')
            .attr('data-project-id', alloc.projectId != null ? alloc.projectId : '')
            .attr('data-is-actual', isActual ? '1' : '0')
            .attr('data-start', alloc.startDate || '')
            .attr('data-end', alloc.endDate || '')
            .attr('data-percent', alloc.allocationPercent != null ? alloc.allocationPercent : 100)
            .attr('data-version', alloc.version != null ? alloc.version : 0)
            .attr('data-exception-reason', alloc.exceptionReason || '')
            .append(
                '<div class="d-flex justify-content-between align-items-start gap-1">' +
                '  <div class="text-truncate">' +
                '    <span class="text-white fw-bold">' + SES.escapeHtml(alloc.engineerName || '—') + '</span>' +
                '    <span class="badge ' + statusClass + ' ms-1">' + statusLabel + '</span>' + approval +
                '  </div>' +
                '  <div class="d-flex gap-1 flex-shrink-0">' + btnApproval + btnEdit + btnConfirm + btnDiscard + '</div>' +
                '</div>' +
                '<div class="text-muted">' + SES.escapeHtml(alloc.allocationType || '') + ' ' +
                (alloc.allocationPercent != null ? alloc.allocationPercent : '') + '% · ' +
                (alloc.startDate || '—') + ' 〜 ' + (alloc.endDate || t('staffing.board.openEnd', '未定')) + '</div>' +
                (alloc.exceptionReason ? '<div class="text-warning" title="' + SES.escapeHtml(alloc.exceptionReason) + '">⚠ ' + SES.escapeHtml(alloc.exceptionReason) + '</div>' : '')
            );
    }

    function bindCardDrag() {
        $('.staff-alloc-card[draggable="true"]').off('dragstart dragend').on('dragstart', function (e) {
            e.originalEvent.dataTransfer.setData('text/plain', String($(this).data('alloc-id')));
            $(this).addClass('opacity-50');
            $(this).data('from-position', String($(this).data('position-id') || 'bench'));
        }).on('dragend', function () {
            $(this).removeClass('opacity-50');
        });
    }

    function bindBoardDragDrop() {
        $(document).on('dragover', '.staff-drop-column', function (e) {
            e.preventDefault();
        });
        $(document).on('drop', '.staff-drop-column', function (e) {
            e.preventDefault();
            const allocId = e.originalEvent.dataTransfer.getData('text/plain');
            const targetPositionId = $(this).data('position-id');
            const $card = $('.staff-alloc-card[data-alloc-id="' + allocId + '"]');
            if (!$card.length || String($card.data('position-id') || 'bench') === String(targetPositionId)) { return; }
            if ($card.data('is-actual') === '1') {
                Toast.error(t('staffing.msg.actualNotMovable', '実契約由来の配置は変更できません'));
                return;
            }
            // 移動は配置の上書き保存で行う。失敗時はカードを元の位置へ戻す（UI rollback）。
            const fromColumn = $card.closest('.staff-drop-column');
            $(this).append($card);
            const engineerId = $card.data('engineer-id');
            const dragPayload = {
                id: Number(allocId),
                allocationType: TYPE_PROJECT,
                positionId: Number(targetPositionId),
                startDate: $card.attr('data-start') || null,
                endDate: $card.attr('data-end') || null,
                allocationPercent: Number($card.attr('data-percent') || 100),
                version: Number($card.attr('data-version') || 0)
            };
            // 空の exceptionReason はキーごと省略し、サーバ側 CON-01 補完に委ねる
            const exceptionReason = $card.attr('data-exception-reason');
            if (exceptionReason) {
                dragPayload.exceptionReason = exceptionReason;
            }
            $.ajax({
                url: '/api/engineers/' + engineerId + '/allocations',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(dragPayload),
                success: function (res) {
                    if (res.code !== 200) {
                        rollbackCard($card, fromColumn);
                        Toast.error(res.message || t('error.systemError', 'エラーが発生しました'));
                        return;
                    }
                    Toast.success(t('staffing.msg.moved', '配置を移動しました'));
                    loadBoard();
                },
                error: function (xhr) {
                    rollbackCard($card, fromColumn);
                    // 失敗理由は common.js の共通ハンドラが表示する（重ねて通知しない。#177）
                }
            });
        });
        $(document).on('click', '[data-action="edit-position"]', function () {
            openPositionModal(Number($(this).data('position-id')));
        });
        $(document).on('click', '[data-action="add-allocation"]', function () {
            openAllocationModal({ engineerId: null, engineerName: null, projectId: boardProjectId, positionId: Number($(this).data('position-id')) });
        });
        $(document).on('click', '[data-action="delete-position"]', function () {
            deletePosition(Number($(this).data('position-id')));
        });
        $(document).on('click', '.staff-alloc-edit', function () {
            const alloc = cardDataOf($(this).data('alloc-id'));
            const projectId = $('.staff-alloc-card[data-alloc-id="' + alloc.id + '"]').data('project-id');
            openAllocationModal({ allocation: alloc, engineerId: null, projectId: projectId || null });
        });
        $(document).on('click', '.staff-alloc-confirm', function () {
            const alloc = cardDataOf($(this).data('alloc-id'));
            confirmAllocation(alloc.id, alloc.engineerId);
        });
        $(document).on('click', '.staff-alloc-request-approval', function () {
            const alloc = cardDataOf($(this).data('alloc-id'));
            requestExceptionApproval(alloc.id, alloc.engineerId);
        });
        $(document).on('click', '.staff-alloc-discard', function () {
            const alloc = cardDataOf($(this).data('alloc-id'));
            discardAllocation(alloc.id, alloc.engineerId);
        });
    }

    /** カードを元の列へ戻す（D&D失敗時のUI rollback）。 */
    function rollbackCard($card, fromColumn) {
        if (fromColumn && fromColumn.length) {
            fromColumn.append($card);
        } else {
            loadBoard();
        }
        $card.removeClass('opacity-50');
    }

    function cardDataOf(allocId) {
        const $card = $('.staff-alloc-card[data-alloc-id="' + allocId + '"]');
        return {
            id: Number(allocId),
            engineerId: $card.data('engineer-id'),
            positionId: $card.data('position-id') ? Number($card.data('position-id')) : null,
            startDate: $card.attr('data-start') || null,
            endDate: $card.attr('data-end') || null,
            allocationPercent: Number($card.attr('data-percent') || 100),
            version: Number($card.attr('data-version') || 0),
            allocationType: $card.text().indexOf(TYPE_PROJECT) >= 0 ? TYPE_PROJECT : ($card.text().indexOf(TYPE_INTERNAL) >= 0 ? TYPE_INTERNAL : TYPE_BENCH)
        };
    }

    // ---------------- ポジションモーダル（案件詳細） ----------------

    let modalPositionId = null;
    let modalPositionVersion = null; // 編集画面を開いた時の版（#1696）

    function openPositionModal(positionId) {
        modalPositionId = positionId || null;
        const column = positionId ? boardColumns.find(function (c) { return c.positionId === positionId; }) : null;
        modalPositionVersion = column ? column.version : null;
        $('#sp-id').val(positionId || '');
        $('#sp-positionNo').val(column ? column.positionNo : '');
        $('#sp-roleName').val(column ? column.roleName : '');
        $('#sp-requiredCount').val(column ? column.requiredCount : 1);
        // 編集時は既存の開始/終了日・勤務地・稼働率を埋める（空クリアで ALWAYS 列を NULL 上書きしない）
        $('#sp-startDate').val(column ? (column.startDate || '') : '');
        $('#sp-endDate').val(column ? (column.endDate || '') : '');
        $('#sp-location').val(column ? (column.location || '') : '');
        $('#sp-percent').val(column && column.allocationPercent != null ? column.allocationPercent : 100);
        $('#sp-skills').val(column ? skillsTextOf(column.skillsJson) : '');
        $('#sp-unitPriceMin').val(column ? column.unitPriceMin : '');
        $('#sp-unitPriceMax').val(column ? column.unitPriceMax : '');
        bootstrap.Modal.getOrCreateInstance(document.getElementById('staffingPositionModal')).show();
    }

    /** skillsJson（JSON配列）をカンマ区切り表示へ。壊れた値はそのまま返す。 */
    function skillsTextOf(skillsJson) {
        if (!skillsJson) { return ''; }
        try {
            const skills = JSON.parse(skillsJson);
            return Array.isArray(skills) ? skills.join(', ') : String(skillsJson);
        } catch (e) {
            return String(skillsJson);
        }
    }

    function savePosition() {
        const positionNo = $('#sp-positionNo').val();
        const roleName = $('#sp-roleName').val();
        if (!positionNo || !roleName) {
            Toast.error(t('error.staffing.positionRequired', 'ポジション番号と役割名は必須です'));
            return;
        }
        const payload = {
            id: $('#sp-id').val() ? Number($('#sp-id').val()) : null,
            positionNo: positionNo,
            roleName: roleName,
            requiredCount: Number($('#sp-requiredCount').val() || 1),
            startDate: $('#sp-startDate').val() || null,
            endDate: $('#sp-endDate').val() || null,
            location: $('#sp-location').val() || null,
            allocationPercent: Number($('#sp-percent').val() || 100),
            // 必須スキル・単価帯（#1165/#1166補足: ヒートマップのスキル別需要と
            // シナリオ粗利の売上に使う）。空欄はnullで明示しクリアできるようにする。
            skillsJson: (function () {
                const skills = ($('#sp-skills').val() || '').split(/[,、]/)
                    .map(function (v) { return v.trim(); }).filter(function (v) { return v; });
                return skills.length ? JSON.stringify(skills) : null;
            })(),
            unitPriceMin: $('#sp-unitPriceMin').val() ? Number($('#sp-unitPriceMin').val()) : null,
            unitPriceMax: $('#sp-unitPriceMax').val() ? Number($('#sp-unitPriceMax').val()) : null,
            priority: null
        };
        // 編集時は開いた時の版を送る（statusは送らない。古ければ409で入力は残る。#1696）。
        if (payload.id) payload.version = modalPositionVersion;
        const method = payload.id ? 'PUT' : 'POST';
        const url = payload.id
            ? '/api/projects/' + boardProjectId + '/positions/' + payload.id
            : '/api/projects/' + boardProjectId + '/positions';
        $.ajax({
            url: url,
            method: method,
            contentType: 'application/json',
            data: JSON.stringify(payload),
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('error.systemError', 'エラーが発生しました'));
                    return;
                }
                bootstrap.Modal.getInstance(document.getElementById('staffingPositionModal')).hide();
                Toast.success(t('staffing.msg.positionSaved', 'ポジションを保存しました'));
                loadBoard();
            },
            error: function (xhr) {
                // 失敗理由は common.js の共通ハンドラが表示する（重ねて通知しない。#177）
            }
        });
    }

    function deletePosition(positionId) {
        const column = boardColumns.find(function (c) { return c.positionId === positionId; });
        Swal.fire({
            title: t('staffing.board.positionDeleteConfirm', 'ポジションを削除しますか'),
            text: (column ? column.positionNo + ' ' : '') + t('staffing.board.positionDeleteText', '充足済みポジションは削除できません'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('common.ok', 'OK'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        }).then(function (result) {
            if (!result.isConfirmed) { return; }
            $.ajax({
                url: '/api/projects/' + boardProjectId + '/positions/' + positionId,
                method: 'DELETE',
                success: function (res) {
                    if (res.code !== 200) {
                        Toast.error(res.message || t('error.systemError', 'エラーが発生しました'));
                        return;
                    }
                    Toast.success(t('staffing.msg.positionDeleted', 'ポジションを削除しました'));
                    loadBoard();
                },
                error: function (xhr) {
                    // 失敗理由は common.js の共通ハンドラが表示する（重ねて通知しない。#177）
                }
            });
        });
    }

    // ---------------- 要員タイムライン（要員詳細） ----------------

    let timelineEngineerId = null;

    function initEngineerTimeline(engineerId) {
        timelineEngineerId = engineerId;
        loadTimeline();
    }

    function loadTimeline() {
        $.ajax({
            url: '/api/engineers/' + timelineEngineerId + '/allocations',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) {
                    $('#staffing-timeline-body').html('<div class="text-danger py-2">' + (res.message || SES.i18n.t('common.error')) + '</div>');
                    return;
                }
                renderTimeline(res.data || []);
            },
            error: function (xhr) {
                $('#staffing-timeline-body').html('<div class="text-danger py-2">' + (xhr.responseJSON && (xhr.responseJSON.message || xhr.responseJSON.error) || SES.i18n.t('common.error')) + '</div>');
            }
        });
    }

    function renderTimeline(cards) {
        const $body = $('#staffing-timeline-body').empty();
        if (cards.length === 0) {
            $body.append('<div class="text-muted small py-2">' + t('staffing.timeline.empty', '配置計画はありません') + '</div>');
            return;
        }
        cards.forEach(function (alloc) {
            const isActual = alloc.sourceContractId != null;
            const isDraft = alloc.status === STATUS_DRAFT;
            const statusClass = isActual ? 'bg-success' : (isDraft ? 'bg-warning text-dark' : 'bg-primary');
            const statusLabel = isActual ? t('staffing.timeline.actual', '実績') : (isDraft ? t('staffing.timeline.draft', '下書き') : t('staffing.timeline.plan', '計画'));
            const approval = approvalBadge(alloc);
            const btnApproval = btnRequestApproval(alloc, 'st-request-approval');
            const btnEdit = isActual ? '' :
                '<button type="button" class="btn btn-sm btn-outline-secondary py-0 px-1 st-edit" data-alloc-id="' + alloc.id + '" title="' + t('staffing.timeline.edit', '編集') + '"><i class="bi bi-pencil"></i></button>';
            const btnConfirm = isActual || !isDraft ? '' :
                '<button type="button" class="btn btn-sm btn-outline-success py-0 px-1 st-confirm" data-alloc-id="' + alloc.id + '" title="' + t('staffing.timeline.confirm', '確定') + '"><i class="bi bi-check-lg"></i></button>';
            const btnDiscard = isActual ? '' :
                '<button type="button" class="btn btn-sm btn-outline-danger py-0 px-1 st-discard" data-alloc-id="' + alloc.id + '" title="' + t('staffing.timeline.discard', '破棄') + '"><i class="bi bi-x-lg"></i></button>';
            const name = alloc.positionId
                ? (alloc.positionNo || '') + ' ' + (alloc.roleName || '') + ' · ' + (alloc.projectName || '')
                : (alloc.allocationType === TYPE_INTERNAL ? t('staffing.timeline.internal', '社内業務') : t('staffing.timeline.bench', '待機'));
            $body.append(
                '<div class="d-flex justify-content-between align-items-center border border-dark rounded p-2 mb-2 bg-dark bg-opacity-25 gap-2 flex-wrap">' +
                '  <div class="min-w-0">' +
                '    <div class="d-flex align-items-center flex-wrap">' +
                '      <span class="badge ' + statusClass + '">' + statusLabel + '</span>' +
                '      <span class="text-white fw-bold small ms-2">' + SES.escapeHtml(name) + '</span>' + approval +
                '    </div>' +
                '    <div class="text-muted small mt-1">' +
                (alloc.startDate || '—') + ' 〜 ' + (alloc.endDate || t('staffing.board.openEnd', '未定')) +
                ' · ' + (alloc.allocationPercent != null ? alloc.allocationPercent : '') + '%' +
                (alloc.exceptionReason ? ' · <span class="text-warning">' + SES.escapeHtml(alloc.exceptionReason) + '</span>' : '') +
                '    </div>' +
                '  </div>' +
                '  <div class="d-flex gap-1 flex-shrink-0">' + btnApproval + btnEdit + btnConfirm + btnDiscard + '</div>' +
                '</div>'
            );
        });
        $body.find('.st-edit').on('click', function () {
            const alloc = cards.find(function (c) { return c.id === Number($(this).data('alloc-id')); }.bind(this));
            openAllocationModal({ allocation: alloc, engineerId: timelineEngineerId, projectId: alloc.projectId });
        });
        $body.find('.st-confirm').on('click', function () {
            confirmAllocation(Number($(this).data('alloc-id')), timelineEngineerId);
        });
        $body.find('.st-request-approval').on('click', function () {
            requestExceptionApproval(Number($(this).data('alloc-id')), timelineEngineerId);
        });
        $body.find('.st-discard').on('click', function () {
            discardAllocation(Number($(this).data('alloc-id')), timelineEngineerId);
        });
    }

    /** 現在の画面（boardまたはtimeline）を再読み込みする。 */
    function reloadCurrentView() {
        if (boardProjectId != null) { loadBoard(); }
        if (timelineEngineerId != null) { loadTimeline(); }
    }

    // ---------------- 公開 ----------------

    bindProjectSelect();

    return {
        initProjectBoard: initProjectBoard,
        initEngineerTimeline: initEngineerTimeline,
        openAllocationModal: openAllocationModal,
        saveAllocation: saveAllocation,
        openPositionModal: openPositionModal,
        savePosition: savePosition,
        onTypeChanged: onTypeChanged
    };
})();
