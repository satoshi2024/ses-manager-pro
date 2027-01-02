// 権限の無い操作のボタンは出さない（#1776）。サーバー側の403は別に効く。
function canWriteProposal(operation) {
    return SES.action?.can('proposal.' + operation) ?? true;
}

// サーバーの遷移表（ProposalServiceImpl の ALLOWED）と一致させる。選考中は前の段階へも戻せる（#1754）。
const PROPOSAL_STATUS_TRANSITIONS = {
    '書類選考中': ['一次面接', '見送り'],
    '一次面接': ['二次面接', '結果待ち', '見送り', '書類選考中'],
    '二次面接': ['結果待ち', '見送り', '一次面接'],
    '結果待ち': ['成約', '見送り', '二次面接', '一次面接'],
    '成約': [],
    '見送り': []
};

$(document).ready(function() {
    const sourceOpportunityId = new URLSearchParams(window.location.search).get('sourceOpportunityId');
    if (sourceOpportunityId) $('#prop-sourceOpportunityId').val(sourceOpportunityId);
    // #320: ヘッダー「提案を作成」から来たら作成モーダルを開く
    // （openNewProposalModalのフォームリセットで商機連携IDを消さない）
    if (SES.util.consumeNewActionParam() && canWriteProposal('create')) {
        openNewProposalModal();
        if (sourceOpportunityId) $('#prop-sourceOpportunityId').val(sourceOpportunityId);
    }
    // 通知から開いた時（?proposalId=）は、対象の提案を開いてカードを目立たせる（#991）。
    const focusProposalId = new URLSearchParams(window.location.search).has('proposalId')
        ? SES.focusTarget.id('proposalId') : null;
    if (focusProposalId) {
        SES.focusTarget.load(`/api/proposals/${focusProposalId}/detail`).then(function(proposal) {
            if (!proposal) return;
            if (proposal.status === '成約' || proposal.status === '見送り') SES.focusTarget.notice('processed');
            viewProposalDetail(focusProposalId);
            // カードは列ごとに後から描画される。「さらに表示」の中にある時は詳細だけを開く。
            let tries = 0;
            const timer = setInterval(function() {
                const card = document.querySelector(`.kanban-card[data-id="${focusProposalId}"]`);
                if (card) SES.focusTarget.row(card);
                if (card || ++tries >= 20) clearInterval(timer);
            }, 500);
        });
    }
    // --- Initialize Sortable for Kanban Columns ---
    const columns = document.querySelectorAll('.kanban-column-body');
    const sortables = [];
    
    columns.forEach(column => {
        const sortable = new Sortable(column, {
            disabled: !canWriteProposal('update'),
            group: 'kanban', // set both lists to same group
            animation: 150,
            ghostClass: 'sortable-ghost',
            dragClass: 'sortable-drag',
            easing: "cubic-bezier(1, 0, 0, 1)",
            scroll: true,
            scrollSensitivity: 100, // How close to the edge to trigger scrolling
            scrollSpeed: 20, // px per frame
            delay: 200,
            delayOnTouchOnly: true,
            fallbackTolerance: 3,
            
            // Triggered when an item is dropped into this list from another list
            onAdd: function (evt) {
                const itemEl = evt.item;  // dragged HTMLElement
                const newCol = evt.to;    // target list
                
                const proposalId = itemEl.dataset.id;
                const oldStatus = evt.from.parentElement.dataset.status;
                const newStatus = newCol.parentElement.dataset.status;

                if (!isProposalStatusTransitionAllowed(oldStatus, newStatus)) {
                    moveProposalCardBack(itemEl, evt.from, evt.oldIndex);
                    Toast.error(SES.i18n.t('proposal.msg.statusChangeNotAllowed', [oldStatus, newStatus]));
                    updateBadgeCounts();
                    renderKanbanLoadMore(oldStatus);
                    renderKanbanLoadMore(newStatus);
                    return;
                }

                refreshKanbanEmptyState(newCol);
                refreshKanbanEmptyState(evt.from);
                updateProposalStatus(proposalId, oldStatus, newStatus, itemEl, evt.from, evt.oldIndex);
            }
        });
        sortables.push(sortable);
    });

    // --- Load Data ---
    loadKanbanData();
    loadSelectOptions();

    // Horizontal Scrolling for Kanban Board by dragging the background
    const slider = document.querySelector('.kanban-board-container');
    let isDown = false;
    let startX;
    let scrollLeft;

    slider.addEventListener('mousedown', (e) => {
        // Prevent scrolling if clicking on a card (let Sortable handle it)
        if (e.target.closest('.kanban-card')) return;
        
        isDown = true;
        slider.style.cursor = 'grabbing';
        startX = e.pageX - slider.offsetLeft;
        scrollLeft = slider.scrollLeft;
    });
    slider.addEventListener('mouseleave', () => {
        isDown = false;
        slider.style.cursor = 'grab';
    });
    slider.addEventListener('mouseup', () => {
        isDown = false;
        slider.style.cursor = 'grab';
    });
    slider.addEventListener('mousemove', (e) => {
        if (!isDown) return;
        e.preventDefault();
        const x = e.pageX - slider.offsetLeft;
        const walk = (x - startX) * 2; // scroll-fast
        slider.scrollLeft = scrollLeft - walk;
    });

    // Horizontal scrolling with mouse wheel
    slider.addEventListener('wheel', (e) => {
        // If the user is scrolling vertically (deltaY) and NOT hovering over a scrollable column body,
        // or if they hold shift, scroll the board horizontally.
        if (e.deltaY !== 0) {
            // Check if hovered element is a column body that has vertical scroll
            const columnBody = e.target.closest('.kanban-column-body');
            const hasVerticalScroll = columnBody && columnBody.scrollHeight > columnBody.clientHeight;
            
            // If we are over a column that can scroll vertically, let it scroll vertically.
            // Otherwise, translate vertical wheel to horizontal scroll.
            const maxScrollLeft = slider.scrollWidth - slider.clientWidth;
            const canScrollInDirection =
                (e.deltaY > 0 && slider.scrollLeft < maxScrollLeft) ||
                (e.deltaY < 0 && slider.scrollLeft > 0);

            if ((!hasVerticalScroll || e.shiftKey) && canScrollInDirection) {
                e.preventDefault();
                slider.scrollLeft += e.deltaY;
            }
        }
    }, { passive: false });
});

function isProposalStatusTransitionAllowed(oldStatus, newStatus) {
    return (PROPOSAL_STATUS_TRANSITIONS[oldStatus] || []).includes(newStatus);
}

/** 編集モーダルで開いている提案の現在のステータス（保存時に変更有無を比べる）。 */
let proposalModalOriginalStatus = null;
let proposalModalVersion = null; // 編集画面を開いた時の版（#1696）

/**
 * 編集モーダルのステータス候補。全部の状態を出し、今は選べないものは押せない形で残して、
 * 理由を下に書く（#1754。以前は選べない状態を黙って消していたため、無いのか選べないのか分からなかった）。
 * スマートフォンでドラッグできない場合の代替経路であり、遷移可否の最終判定は
 * ドラッグと同じ PUT /api/proposals/{id}/status（サーバー側の遷移・担当範囲チェック）。
 * 新規作成と終端ステータス（成約・見送り）では選べない。
 */
function renderProposalStatusOptions(currentStatus, editable) {
    proposalModalOriginalStatus = currentStatus;
    const select = $('#prop-status');
    select.empty();
    const allowed = editable ? (PROPOSAL_STATUS_TRANSITIONS[currentStatus] || []) : [];
    Object.keys(PROPOSAL_STATUS_TRANSITIONS).forEach(status => {
        const option = $('<option>').val(status).text(SES.i18n.e('proposalStatus', status));
        option.prop('disabled', status !== currentStatus && !allowed.includes(status));
        select.append(option);
    });
    select.val(currentStatus);
    select.prop('disabled', !allowed.length);
    const helpKey = !editable ? 'proposal.status.help.new'
        : allowed.length ? 'proposal.status.help.edit' : 'proposal.status.help.closed';
    $('#prop-status-help').text(SES.i18n.t(helpKey));
    // 削除は見送りにしたものだけ（#1753）。
    $('#btn-delete-proposal').prop('hidden',
        !editable || currentStatus !== '見送り' || !canWriteProposal('delete'));
}

/** 見送りの提案を削除する（#1753）。契約・見積・面談が残っている時はサーバーが理由を返す。 */
function deleteProposal() {
    const id = $('#prop-id').val();
    const $btn = $('#btn-delete-proposal');
    if (!id || $btn.prop('disabled')) return;
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle', '削除確認'),
        text: SES.i18n.t('proposal.delete.confirm'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        confirmButtonText: SES.i18n.t('common.delete'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then(result => {
        if (!result.isConfirmed) return;
        $btn.prop('disabled', true);
        $.ajax({ url: `/api/proposals/${id}`, method: 'DELETE' }).done(res => {
            if (res.code !== 200) { Toast.error(res.message); return; }
            Toast.success(SES.i18n.t('common.deleted'));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('proposalModal')).hide();
            loadKanbanData();
        }).fail(xhr => {
            Toast.error((xhr && xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('js.common.error_network'));
        }).always(() => $btn.prop('disabled', false));
    });
}

function moveProposalCardBack(itemEl, fromCol, oldIndex) {
    const targetCol = itemEl.parentElement;
    const children = Array.from(fromCol.children).filter(child => child !== itemEl);
    const beforeNode = children[oldIndex] || null;
    fromCol.insertBefore(itemEl, beforeNode);
    refreshKanbanEmptyState(fromCol);
    if (targetCol && targetCol !== fromCol) refreshKanbanEmptyState(targetCol);
}

/**
 * 列の「データがありません」をカードの有無に合わせる（#1563）。
 * 空の列へ移した時に文が残らず、失敗で戻した時に空の列へ文が戻る。
 * 読み込み失敗の表示がある列には重ねない。
 */
function refreshKanbanEmptyState(colBody) {
    if (!colBody) return;
    const empty = colBody.querySelector('[data-kanban-empty]');
    const hasCard = !!colBody.querySelector('.kanban-card');
    if (hasCard) {
        if (empty) empty.remove();
    } else if (!empty && !colBody.querySelector('[data-kanban-load-failed]')
            && !colBody.querySelector('.kanban-load-more-btn')) {
        const div = document.createElement('div');
        div.className = 'text-center text-muted small py-4';
        div.setAttribute('data-kanban-empty', '');
        div.textContent = SES.i18n.t('common.noData');
        colBody.appendChild(div);
    }
}

const kanbanColumnPages = {};
/** 列ごとの実件数（API の total）。表示済みカード枚数とは分けて保持する（#300/#301）。 */
const kanbanColumnTotals = {};
/** ステータス更新中の提案ID。連打・再ドラッグで同じ移動を二重に送らない。 */
const kanbanStatusUpdating = new Set();
/** 取得中の列。「さらに表示」の連打で同じ範囲を二重に取りに行かない（#301）。 */
const kanbanColumnLoading = new Set();
/** 列ごとの取得世代。全件再取得（loadKanbanData）が追加取得より新しい世代を発行し、
 *  遅れて返った旧世代の応答が spinner・カード・件数を上書きしないようにする。 */
const kanbanColumnGenerations = {};
/** 読み込みに失敗した列。0件と見分けられるよう件数を「－」にする（#1454）。 */
const kanbanColumnFailed = new Set();
const KANBAN_PAGE_SIZE = 20;
/** 提案カンバンAPIの size 上限（ProposalServiceImpl#getKanbanPage）。 */
const KANBAN_MAX_PAGE_SIZE = 100;

const KANBAN_STATUS_MAP = {
    '書類選考中': '#col-document',
    '一次面接': '#col-interview1',
    '二次面接': '#col-interview2',
    '結果待ち': '#col-waiting',
    '成約': '#col-won',
    '見送り': '#col-lost'
};

function loadKanbanData() {
    $('.kanban-column-body').html('<div class="text-center text-muted p-4"><div class="spinner-border spinner-border-sm me-2"></div>' + SES.i18n.t('js.common.loading') + '</div>');
    $('.kanban-column .badge').text('0');

    const statuses = Object.keys(KANBAN_STATUS_MAP);
    let completed = 0;

    statuses.forEach(status => {
        kanbanColumnPages[status] = 1;
        delete kanbanColumnTotals[status];
        // 追加取得が進行中でも再取得を止めない。止めると spinner を出したまま
        // 旧応答が追記して spinner が残り、表示も古い範囲のままになる。
        loadKanbanColumnPage(status, 1, false, KANBAN_PAGE_SIZE, true);
    });
}

function loadKanbanColumnPage(status, page, append = false, size = KANBAN_PAGE_SIZE, forceReload = false) {
    const colSelector = KANBAN_STATUS_MAP[status];
    if (!colSelector || (kanbanColumnLoading.has(status) && !forceReload)) return;
    const colBody = $(colSelector);
    const colHeaderBadge = colBody.closest('.kanban-column').find('.badge');
    const generation = (kanbanColumnGenerations[status] || 0) + 1;
    kanbanColumnGenerations[status] = generation;
    kanbanColumnLoading.add(status);
    // 取得中は「さらに表示」を無効化して連打を防ぐ（loadMore 側のガードと二重）。
    renderKanbanLoadMore(status);

    if (!append) {
        colBody.html('<div class="text-center text-muted p-3"><div class="spinner-border spinner-border-sm me-2"></div>' + SES.i18n.t('js.common.loading') + '</div>');
    }

    $.ajax({
        url: '/api/proposals/kanban/page',
        method: 'GET',
        data: { status: status, current: page, size: size },
        success: function(res) {
            // 新しい取得が始まっていたら旧応答は捨てる（カード・件数の上書き防止）。
            if (kanbanColumnGenerations[status] !== generation) return;
            if (res.code !== 200 || !res.data) {
                showKanbanColumnFailed(status, append);
            } else {
                kanbanColumnFailed.delete(status);
                const pageData = res.data;
                kanbanColumnTotals[status] = pageData.total || 0;
                colHeaderBadge.text(kanbanColumnTotals[status]);

                if (!append) {
                    colBody.empty();
                }
                // 先頭からの再取得（loadMoreKanbanColumn）では表示済みの行も返るため、
                // 既に列にあるカードは描画しない（重複カードを作らない）。
                const displayedIds = new Set();
                colBody.find('.kanban-card').each(function() {
                    displayedIds.add(String(this.dataset.id));
                });
                const records = pageData.records || [];
                records.forEach(item => {
                    if (!displayedIds.has(String(item.id))) {
                        displayedIds.add(String(item.id));
                        colBody.append(createKanbanCard(item));
                    }
                });

                if (records.length === 0 && !append) {
                    colBody.html('<div class="text-center text-muted small py-4" data-kanban-empty>' + SES.i18n.t('common.noData') + '</div>');
                }
            }
        },
        error: function(err) {
            if (kanbanColumnGenerations[status] !== generation) return;
            console.error(err);
            showKanbanColumnFailed(status, append);
        },
        complete: function() {
            // 旧世代の完了で新しい取得の「取得中」状態やボタンを消さない。
            if (kanbanColumnGenerations[status] !== generation) return;
            kanbanColumnLoading.delete(status);
            // 表示済み枚数（累計）と実件数でボタンを出し直す。失敗時も有効に戻り再試行できる。
            renderKanbanLoadMore(status);
        }
    });
}

/**
 * 列の読み込み失敗を列の中に残し、その列だけ読み直せるようにする（#1454）。
 * 「さらに表示」の失敗では表示済みのカードを残し、お知らせだけを出す（ボタンで再試行できる）。
 */
function showKanbanColumnFailed(status, append) {
    if (append) {
        Toast.error(SES.i18n.t('common.listLoadFailed', '読み込めませんでした'));
        return;
    }
    kanbanColumnFailed.add(status);
    const colBody = $(KANBAN_STATUS_MAP[status]);
    colBody.html('<div class="text-center small p-3" data-kanban-load-failed></div>');
    SES.listLoadError.show(colBody.find('[data-kanban-load-failed]')[0], 1,
        () => loadKanbanColumnPage(status, 1, false, KANBAN_PAGE_SIZE, true));
    updateBadgeCounts();
}

/** 未表示分が残っている列だけ「さらに表示 (表示済み/実件数)」を出す（#301）。 */
function renderKanbanLoadMore(status) {
    const colBody = $(KANBAN_STATUS_MAP[status]);
    colBody.find('.kanban-load-more-btn').remove();
    const shown = colBody.find('.kanban-card').length;
    const total = kanbanColumnTotals[status] || 0;
    if (shown < total) {
        const loading = kanbanColumnLoading.has(status);
        colBody.append(`
            <div class="text-center py-2 kanban-load-more-btn">
                <button class="btn btn-sm btn-outline-secondary text-muted hover-text-white border-dark w-100" ${loading ? 'disabled' : ''} onclick="loadMoreKanbanColumn('${status}')">
                    <i class="bi bi-chevron-down me-1"></i>${SES.i18n.t('js.kanban.loadMore')} (${shown}/${total})
                </button>
            </div>
        `);
    }
}

function loadMoreKanbanColumn(status) {
    // 取得中の連打では同じ範囲を二重に取りに行かない。
    if (kanbanColumnLoading.has(status)) return;
    const colBody = $(KANBAN_STATUS_MAP[status]);
    const shown = colBody.find('.kanban-card').length;
    // APIはcurrent/size方式でoffsetを直接指定できない。単純に次ページを取ると、
    // ドラッグ移動で列の並びがずれた分だけ重複・欠落する（移動元では1件飛ばし、
    // 移動先では末尾が重複する。#249 と同型）。そこで表示済み件数をoffset代わりに使い、
    // 「表示済み+20件」を先頭から再取得して未表示分だけ追加する。
    // 残る限界: 表示済みがsize上限100件に達した列では先頭再取得で進めないため
    // ページ方式へ戻す。その状態で移動が挟まると欠落し得るが、重複は描画前除外で防ぐ。
    if (shown >= KANBAN_MAX_PAGE_SIZE) {
        const nextPage = Math.floor(shown / KANBAN_PAGE_SIZE) + 1;
        kanbanColumnPages[status] = nextPage;
        loadKanbanColumnPage(status, nextPage, true);
        return;
    }
    kanbanColumnPages[status] = 1;
    loadKanbanColumnPage(status, 1, true, Math.min(shown + KANBAN_PAGE_SIZE, KANBAN_MAX_PAGE_SIZE));
}

/** 現在値が候補（scope内・未削除）に無くても選択肢に残し、編集保存で黙って空にしない。 */
function ensureCurrentOption(select, value) {
    if (value == null || value === '') return;
    if (!select.find('option').filter(function () { return this.value === String(value); }).length) {
        select.append($('<option>').val(value).text('#' + value));
    }
}

function loadSelectOptions() {
    $.get('/api/engineers/options', function(res) {
        if(res.code === 200 && res.data) {
            const select = $('#prop-engineerId');
            const current = select.val();
            select.empty().append(`<option value="">${SES.i18n.t('proposal.engineer.select')}</option>`);
            res.data.forEach(e => select.append(`<option value="${e.id}">${SES.escapeHtml(e.name)}</option>`));
            ensureCurrentOption(select, current);
            if (current) select.val(current);
        }
    });
    $.get('/api/projects/options?scope=viewable', function(res) {
        if(res.code === 200 && res.data) {
            const select = $('#prop-projectId');
            const current = select.val();
            select.empty().append(`<option value="">${SES.i18n.t('proposal.project.select')}</option>`);
            res.data.forEach(p => select.append(`<option value="${p.id}">${SES.escapeHtml(p.name)}</option>`));
            ensureCurrentOption(select, current);
            if (current) select.val(current);
        }
    });
}

function renderKanbanBoard(data) {
    // Clear all columns
    $('.kanban-column-body').empty();
    $('.kanban-column .badge').text('0');

    // Group by status
    const statusMap = {
        '書類選考中': '#col-document',
        '一次面接': '#col-interview1',
        '二次面接': '#col-interview2',
        '結果待ち': '#col-waiting',
        '成約': '#col-won',
        '見送り': '#col-lost'
    };
    
    const counts = {};

    data.forEach(item => {
        const targetSelector = statusMap[item.status] || '#col-document';
        const col = $(targetSelector);
        
        if (col.length) {
            col.append(createKanbanCard(item));
            counts[item.status] = (counts[item.status] || 0) + 1;
        }
    });

    // Update counts（渡された全件が実数。表示枚数で上書きしないよう保持する）
    Object.keys(statusMap).forEach(status => {
        kanbanColumnTotals[status] = counts[status] || 0;
    });
    updateBadgeCounts();
}

/** 成約後の案内。契約の画面を開けない人には、移動を勧めず作成したことだけを伝える（#1508）。 */
function showWonDialog() {
    if (!SES.menu.can('contract')) {
        return Swal.fire({
            title: SES.i18n.t('js.kanban.won.title'),
            text: SES.i18n.t('js.kanban.won.created'),
            icon: 'success'
        });
    }
    return Swal.fire({
        title: SES.i18n.t('js.kanban.won.title'),
        text: SES.i18n.t('js.kanban.won.text'),
        icon: 'success',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('js.kanban.won.confirm'),
        cancelButtonText: SES.i18n.t('js.kanban.won.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            window.location.href = '/contract/list';
        }
    });
}

function createKanbanCard(item) {
    const scoreColor = item.aiMatchScore >= 80 ? 'text-success' : (item.aiMatchScore >= 60 ? 'text-warning' : 'text-danger');
    const scoreIcon = 'bi-robot';
    
    return `
        <div class="kanban-card" data-id="${item.id}" onclick="viewProposalDetail(${item.id})">
            <button type="button" class="kanban-card-title kanban-card-open" onclick="event.stopPropagation(); viewProposalDetail(${item.id})">${SES.escapeHtml(item.projectName || SES.i18n.t('js.kanban.project_tbd'))}</button>

            <div class="kanban-card-subtitle">
                <div class="avatar bg-gradient-purple text-white rounded-circle d-flex justify-content-center align-items-center me-2" style="width: 24px; height: 24px; font-size: 0.6rem;">
                    ${SES.escapeHtml(item.engineerInitial || 'N/A')}
                </div>
                <span class="text-truncate">${SES.escapeHtml(item.engineerName || SES.i18n.t('js.kanban.engineer_not_set'))}</span>
            </div>

            <div class="kanban-card-subtitle mb-2 small">
                <i class="bi bi-building me-1"></i><span class="text-truncate">${SES.escapeHtml(item.customerName || SES.i18n.t('js.kanban.customer_tbd'))}</span>
            </div>
            ${item.nextInterviewAt ? `<div class="kanban-card-subtitle mb-2 small text-info">
                <i class="bi bi-calendar-event me-1"></i>${SES.escapeHtml(SES.i18n.t('interview.next', '次の面談'))}: ${SES.escapeHtml(String(item.nextInterviewAt).replace('T', ' ').substring(0, 16))}
            </div>` : ''}
            ${SES.menu.can('interview') ? `<div class="mb-2"><a class="small" href="/interview/list?subjectType=PROPOSAL&subjectId=${item.id}" onclick="event.stopPropagation()">${SES.escapeHtml(SES.i18n.t('interview.register', '面談を登録'))}</a></div>` : ''}
            
            <div class="kanban-card-meta">
                <span class="kanban-card-price">¥${item.proposedUnitPrice != null ? item.proposedUnitPrice.toLocaleString() : '---'}</span>

                ${item.aiMatchScore ? `
                <div class="ai-score-badge small" title="${SES.i18n.t('js.kanban.ai_score')}">
                    <i class="bi ${scoreIcon} me-1"></i>${item.aiMatchScore}%
                </div>
                ` : ''}
                ${canWriteProposal('create') ? `<button class="btn btn-sm btn-link text-info p-0 ms-auto tap-target-32" title="${SES.i18n.t('js.kanban.mail_send')}"
                        onclick="event.stopPropagation(); openMailModal(${item.id})">
                    <i class="bi bi-envelope"></i>
                </button>` : ''}
                <button class="btn btn-sm btn-link text-primary p-0 ms-2 tap-target-32" title="${SES.i18n.t('kanban.proposal.skillsheet', 'スキルシート出力')}"
                        onclick="event.stopPropagation(); openSkillSheetModal(${item.id})">
                    <i class="bi bi-file-earmark-person"></i>
                </button>
                ${SES.menu.can('quotation') ? `<button class="btn btn-sm btn-link text-warning p-0 ms-2 tap-target-32" title="${SES.i18n.t('quotation.btn.new', '見積作成')}"
                        onclick="event.stopPropagation(); location.href='/quotation?fromProposal=${item.id}'">
                    <i class="bi bi-file-earmark-ruled"></i>
                </button>` : ''}
            </div>
        </div>
    `;
}

function openSkillSheetModal(proposalId) {
    $('#skillsheet-proposalId').val(proposalId);
    $('#skillsheet-anonymize').prop('checked', false);
    $('#skillsheet-includeAge, #skillsheet-includeGender, #skillsheet-includeNearestStation').prop('checked', false);
    
    const $template = $('#skillsheet-template');
    $template.html('<option value="">' + (SES.i18n.t('js.common.loading') || 'Loading...') + '</option>');
    $.get('/api/skillsheet-templates', function(res) {
        if (res.code === 200 && res.data) {
            $template.empty();
            res.data.forEach(t => $template.append(`<option value="${t.id}">${SES.escapeHtml(t.name)}</option>`));
        }
    }).fail(function() {
        $template.html(`<option value="STANDARD">${SES.escapeHtml(SES.i18n.t('kanban.proposal.skillsheet.template.standard'))}</option>`);
    });

    $('#skillsheet-format').val('PDF');
    bootstrap.Modal.getOrCreateInstance(document.getElementById('skillSheetModal')).show();
}

function exportSkillSheet() {
    SES.confirmAnonymizedFreeText($('#skillsheet-anonymize').is(':checked'), doExportSkillSheet);
}

function doExportSkillSheet() {
    const proposalId = $('#skillsheet-proposalId').val();
    const anonymize = $('#skillsheet-anonymize').is(':checked');
    const template = $('#skillsheet-template').val();
    const format = $('#skillsheet-format').val();

    $.ajax({
        url: `/api/proposals/${proposalId}/skill-sheet/export`,
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({
            anonymize: anonymize, template: template, format: format,
            includeAge: $('#skillsheet-includeAge').is(':checked'),
            includeGender: $('#skillsheet-includeGender').is(':checked'),
            includeNearestStation: $('#skillsheet-includeNearestStation').is(':checked')
        }),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.kanban.skillsheet.success'));
                bootstrap.Modal.getInstance(document.getElementById('skillSheetModal')).hide();
                window.location.href = `/api/files/${res.data}`;
            } else {
                Toast.error(res.message || SES.i18n.t('js.kanban.skillsheet.error'));
            }
        },
        error: function(xhr) {
            const msg = (xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('js.kanban.skillsheet.error');
            Toast.error(msg);
        }
    });
}

function updateProposalStatus(proposalId, oldStatus, newStatus, itemEl, fromCol, oldIndex) {
    executeStatusChange(proposalId, oldStatus, newStatus, itemEl, fromCol, oldIndex, newStatus === '成約');
}

function executeStatusChange(proposalId, oldStatus, newStatus, itemEl, fromCol, oldIndex, isWon) {
    if (kanbanStatusUpdating.has(String(proposalId))) {
        // 更新中の再ドラッグは送らず、カードだけ元の列へ戻す（件数は動かさない）。
        moveProposalCardBack(itemEl, fromCol, oldIndex);
        return;
    }
    kanbanStatusUpdating.add(String(proposalId));
    $.ajax({
        url: `/api/proposals/${proposalId}/status`,
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify({ status: newStatus }),
        success: function(res) {
            if (res.code === 200) {
                // 実件数は動かした2列だけ ±1 する。他列は表示済み枚数で書き換えない（#300）。
                if (kanbanColumnTotals[oldStatus] != null) {
                    kanbanColumnTotals[oldStatus] = Math.max(0, kanbanColumnTotals[oldStatus] - 1);
                }
                if (kanbanColumnTotals[newStatus] != null) {
                    kanbanColumnTotals[newStatus] += 1;
                }
                updateBadgeCounts();
                // 表示済み枚数と実件数が両列で変わるため「さらに表示 (shown/total)」も出し直す。
                renderKanbanLoadMore(oldStatus);
                renderKanbanLoadMore(newStatus);

                // 先の面談予定の確認を先に出し、閉じてから成約の案内を出す（窓を重ねない。#1457）。
                const futureChecked = newStatus === '見送り' || newStatus === '成約'
                    ? SES.interview.confirmCancelFuture('PROPOSAL', proposalId) : Promise.resolve();
                if (isWon) {
                    // 契約ドラフトはサーバー側(成約と同一トランザクション)で自動生成済み。
                    // クライアントからの契約作成は行わず、確認導線のみ提示する。
                    futureChecked.then(showWonDialog);
                } else {
                    Toast.success(SES.i18n.t('js.kanban.status.update').replace('{0}', SES.i18n.e('proposalStatus', newStatus)));
                }
            } else {
                Toast.error(res.message);
                moveProposalCardBack(itemEl, fromCol, oldIndex);
                updateBadgeCounts();
                renderKanbanLoadMore(oldStatus);
                renderKanbanLoadMore(newStatus);
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('js.common.error_network'));
            }
            moveProposalCardBack(itemEl, fromCol, oldIndex);
            updateBadgeCounts();
            renderKanbanLoadMore(oldStatus);
            renderKanbanLoadMore(newStatus);
        }
    }).always(function() {
        // complete: を渡すと共通の ajaxSetup complete（サーバー文言・401案内）が
        // 置き換わって動かなくなるため、後処理は .always で行う（#1559レビュー中1）。
        kanbanStatusUpdating.delete(String(proposalId));
    });
}

/** バッジは実件数（total）を出す。未取得の列だけ表示済み枚数で代用する（#300）。 */
function updateBadgeCounts() {
    Object.keys(KANBAN_STATUS_MAP).forEach(status => {
        const column = $(KANBAN_STATUS_MAP[status]).closest('.kanban-column');
        const total = kanbanColumnTotals[status];
        column.find('.badge').text(total != null ? total
            : kanbanColumnFailed.has(status) ? '－' : column.find('.kanban-card').length);
    });
}

function viewProposalDetail(id) {
    $.ajax({
        url: `/api/proposals/${id}/detail`,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const p = res.data;
                $('#prop-id').val(p.id); // Hidden input for edit mode
                proposalModalVersion = p.version;
                ensureCurrentOption($('#prop-engineerId'), p.engineerId);
                $('#prop-engineerId').val(p.engineerId);
                ensureCurrentOption($('#prop-projectId'), p.projectId);
                $('#prop-projectId').val(p.projectId);
                $('#prop-proposedUnitPrice').val(p.proposedUnitPrice ?? '');
                $('#prop-proposalEmailText').val(p.proposalEmailText || '');
                $('#prop-matchReason').val(p.matchReason || '');
                $('#prop-aiMatchScore').val(p.aiMatchScore || '');
                // 選考ステータスは実際の値を出し、遷移可能な先だけ選べる（#302・#1239）。
                renderProposalStatusOptions(p.status, true);
                $('#btn-save-proposal-label').text(SES.i18n.t('common.update'));
                if (!canWriteProposal('update')) {
                    // 参照だけの人には内容だけを見せる（#1776）。
                    $('#proposal-form').find('input, select, textarea').prop('disabled', true);
                    $('#btn-save-proposal, #btn-ai-draft').addClass('d-none');
                }

                $('#proposalModalLabel').text(SES.i18n.t('kanban.proposal.modal.edit') || '提案編集');
                bootstrap.Modal.getOrCreateInstance(document.getElementById('proposalModal')).show();
            } else {
                Toast.error(res.message || SES.i18n.t('js.kanban.error_fetch'));
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('js.common.error_network'));
            }
        }
    });
}

function saveProposal() {
    const $btn = $('#btn-save-proposal');
    if ($btn.prop('disabled')) return; // 重複クリックによる二重の重複チェック→保存を防ぐ

    const id = $('#prop-id').val();
    const engineerId = $('#prop-engineerId').val();
    const projectId = $('#prop-projectId').val();

    if (!engineerId || !projectId) {
        Toast.error(SES.i18n.t('js.kanban.error.engineer_project'));
        return;
    }

    // 小数は黙って切り捨てず、整数で入れ直してもらう（0.5 が¥0で保存されていた。#1809）
    const proposedPriceText = String($('#prop-proposedUnitPrice').val() || '').trim();
    if (proposedPriceText && !/^\d{1,10}$/.test(proposedPriceText)) {
        Toast.error(SES.i18n.t('js.kanban.error.unit_price_integer'));
        return;
    }

    $btn.prop('disabled', true);

    const data = {
        engineerId: parseInt(engineerId),
        projectId: parseInt(projectId),
        proposedUnitPrice: $('#prop-proposedUnitPrice').val() ? parseInt($('#prop-proposedUnitPrice').val()) : null,
        proposalEmailText: $('#prop-proposalEmailText').val(),
        matchReason: $('#prop-matchReason').val(),
        aiMatchScore: $('#prop-aiMatchScore').val() ? parseFloat($('#prop-aiMatchScore').val()) : null
        ,sourceOpportunityId: $('#prop-sourceOpportunityId').val() ? Number($('#prop-sourceOpportunityId').val()) : null
    };
    // 編集時は開いた時の版を送る。古ければ409で入力はモーダルに残る（#1696）。
    if (id) data.version = proposalModalVersion;

    const method = id ? 'PUT' : 'POST';
    const url = id ? `/api/proposals/${id}` : '/api/proposals';
    // 編集モーダルでステータスを変えた場合だけ、保存後にドラッグと同じAPIで遷移させる（#1239）。
    // 候補は遷移可能な先だけに絞ってあるが、遷移・担当範囲の最終判定はサーバー側。
    const selectedStatus = $('#prop-status').val();
    const statusChange = (id && proposalModalOriginalStatus && selectedStatus
            && selectedStatus !== proposalModalOriginalStatus
            && isProposalStatusTransitionAllowed(proposalModalOriginalStatus, selectedStatus))
        ? { proposalId: id, from: proposalModalOriginalStatus, to: selectedStatus }
        : null;

    let checkUrl = `/api/proposals/duplicate-check?engineerId=${engineerId}&projectId=${projectId}`;
    if (id) {
        checkUrl += `&excludeId=${id}`;
    }

    $.ajax({
        url: checkUrl,
        method: 'GET',
        success: function(checkRes) {
            if (checkRes.code === 200 && checkRes.data && checkRes.data.length > 0) {
                let dupMsg = '';
                checkRes.data.forEach(dup => {
                    const proposedAtStr = dup.proposedAt ? dup.proposedAt.replace('T', ' ').substring(0, 10) : '-';
                    const statusAndDate = `${dup.status} / ${proposedAtStr}`;
                    dupMsg += SES.i18n.t('proposal.duplicate.warning', [dup.customerName, dup.projectName, statusAndDate]) + '\n';
                });
                // 同じ案件で提案中なら登録は必ず断られるため、「続行する」を出さない（#1274）。
                if (checkRes.data.some(dup => String(dup.projectId) === String(projectId))) {
                    Swal.fire({
                        title: SES.i18n.t('proposal.duplicate.blockedTitle'),
                        text: dupMsg + '\n' + SES.i18n.t('error.proposal.alreadyProposed'),
                        icon: 'warning',
                        confirmButtonText: SES.i18n.t('common.close')
                    });
                    $btn.prop('disabled', false);
                    return;
                }
                dupMsg += '\n' + SES.i18n.t('proposal.duplicate.confirm');
                Swal.fire({
                    title: SES.i18n.t('common.confirm'),
                    text: dupMsg.trim(),
                    icon: 'warning',
                    showCancelButton: true,
                    confirmButtonText: SES.i18n.t('common.continue'),
                    cancelButtonText: SES.i18n.t('common.cancel')
                }).then((result) => {
                    if (result.isConfirmed) {
                        doSaveProposal(url, method, data, statusChange);
                    } else {
                        $btn.prop('disabled', false);
                    }
                });
            } else {
                doSaveProposal(url, method, data, statusChange);
            }
        },
        error: function(err) {
            console.error(err);
            doSaveProposal(url, method, data, statusChange);
        }
    });
}

function doSaveProposal(url, method, data, statusChange) {
    const $btn = $('#btn-save-proposal');
    let statusChangePending = false;
    $.ajax({
        url: url,
        method: method,
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                if (statusChange) {
                    statusChangePending = true;
                    changeProposalStatusFromModal(statusChange, method);
                    return;
                }
                finishProposalSave(method);
            } else {
                Toast.error(res.message || SES.i18n.t(method === 'PUT' ? 'js.kanban.error.update' : 'js.kanban.error.register'));
            }
        },
        error: function(xhr) {
            console.error(xhr);
            // 入力エラー(400)・重複(409)などはサーバーの項目別メッセージを出し、通信断のときだけ通信エラーにする（#528）
            const serverMessage = xhr && xhr.responseJSON && xhr.responseJSON.message;
            Toast.error(serverMessage || SES.i18n.t('js.common.error_network'));
        },
        complete: function() {
            // ステータス遷移の応答待ちの間は二重保存させない。
            if (!statusChangePending) $btn.prop('disabled', false);
        }
    });
}

function finishProposalSave(method) {
    Toast.success(SES.i18n.t(method === 'PUT' ? 'js.kanban.success.update' : 'js.kanban.success.register'));
    bootstrap.Modal.getOrCreateInstance(document.getElementById('proposalModal')).hide();
    $('#proposal-form')[0].reset();
    $('#prop-id').val(''); // clear id
    proposalModalOriginalStatus = null;
    proposalModalVersion = null;
    loadKanbanData(); // Refresh board
}

// 項目は保存済みで遷移だけ失敗したとき、状態欄を元の値へ戻して控えを取り直す。
// そのまま閉じても未保存の確認を出さない（#1561の同型）。
function markProposalFieldsSaved() {
    if (proposalModalOriginalStatus) $('#prop-status').val(proposalModalOriginalStatus);
    if (window.SES && SES.unsavedGuard) {
        SES.unsavedGuard.markSaved(document.getElementById('proposalModal'));
    }
}

/**
 * 編集モーダルからのステータス遷移（#1239）。ドラッグと同じAPI・同じサーバー判定を使う。
 * 項目の保存は済んでいるため、遷移に失敗したらモーダルを開いたまま理由を出し、
 * 板だけ再取得する（保存済みの項目を未保存のように見せない）。
 */
function changeProposalStatusFromModal(statusChange, method) {
    const $btn = $('#btn-save-proposal');
    $.ajax({
        url: `/api/proposals/${statusChange.proposalId}/status`,
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify({ status: statusChange.to }),
        success: function(res) {
            if (res.code === 200) {
                finishProposalSave(method);
                // 編集の窓から終わりにした時も、ドラッグ時と同じ順で聞く（#1457）。
                const futureChecked = statusChange.to === '見送り' || statusChange.to === '成約'
                    ? SES.interview.confirmCancelFuture('PROPOSAL', statusChange.proposalId) : Promise.resolve();
                if (statusChange.to === '成約') {
                    // 契約ドラフトはサーバー側で自動生成済み。ドラッグ時と同じ確認導線を出す。
                    futureChecked.then(showWonDialog);
                }
            } else {
                Toast.error(res.message || SES.i18n.t('js.kanban.error.update'));
                markProposalFieldsSaved();
                loadKanbanData();
            }
        },
        error: function(xhr) {
            console.error(xhr);
            const serverMessage = xhr && xhr.responseJSON && xhr.responseJSON.message;
            Toast.error(serverMessage || SES.i18n.t('js.common.error_network'));
            markProposalFieldsSaved();
            loadKanbanData();
        },
        complete: function() {
            $btn.prop('disabled', false);
        }
    });
}

function openNewProposalModal() {
    $('#proposal-form')[0].reset();
    $('#prop-id').val('');
    renderProposalStatusOptions('書類選考中', false);
    $('#btn-save-proposal-label').text(SES.i18n.t('common.register'));
    $('#proposalModalLabel').text(SES.i18n.t('kanban.proposal.modal.new') || '新規提案作成');
    bootstrap.Modal.getOrCreateInstance(document.getElementById('proposalModal')).show();
}

function generateAiDraft() {
    const engineerId = $('#prop-engineerId').val();
    const projectId = $('#prop-projectId').val();
    
    if (!engineerId || !projectId) {
        Toast.error(SES.i18n.t('js.kanban.error.engineer_project'));
        return;
    }

    const btn = $('#btn-ai-draft');
    const spinner = $('#spinner-ai-draft');
    
    btn.prop('disabled', true);
    spinner.removeClass('d-none');

    $.ajax({
        url: '/api/ai/proposal-draft',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({
            engineerId: parseInt(engineerId),
            projectId: parseInt(projectId),
            // #1213 画面で入力した提案単価だけを渡す（未入力なら単価に触れない文になる）
            proposedUnitPrice: $('#prop-proposedUnitPrice').val()
                ? parseInt($('#prop-proposedUnitPrice').val()) : null
        }),
        success: function(res) {
            btn.prop('disabled', false);
            spinner.addClass('d-none');
            
            if (res.code === 200 && res.data) {
                $('#prop-proposalEmailText').val(res.data.emailText || '');
                $('#prop-ai-draft-notice').removeClass('d-none');
                const fullReason = (res.data.matchReason || '') + '\n' + (res.data.sellingPoints || '');
                $('#prop-matchReason').val(fullReason.trim());
                $('#prop-aiMatchScore').val(res.data.matchScore || '');
                Toast.success(SES.i18n.t('js.kanban.ai.success'));
            } else {
                Toast.error(res.message || SES.i18n.t('proposal.msg.generateFailed'));
            }
        },
        error: function(err) {
            btn.prop('disabled', false);
            spinner.addClass('d-none');
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('proposal.msg.aiCommunicationFailed'));
            }
        }
    });
}

// ==========================================
// 提案メール送信
// ==========================================
function openMailModal(proposalId) {
    $('#mail-proposalId').val(proposalId);
    $('#mail-to').val('');
    resetMailPreview();
    const templateEl = document.getElementById('mail-template');
    if (templateEl && !templateEl.dataset.previewResetBound) {
        templateEl.dataset.previewResetBound = '1';
        templateEl.addEventListener('change', resetMailPreview);
        document.getElementById('mail-to').addEventListener('input', resetMailPreview);
    }
    const $select = $('#mail-template');
    $select.html('<option value="">' + SES.i18n.t('js.common.loading') + '</option>');
    
    // テンプレート一覧取得前に提案詳細を取得してAI提案文の有無を確認
    $.get(`/api/proposals/${proposalId}/detail`, function(propRes) {
        $.get('/api/email-templates', function(res) {
            const list = res.data && (res.data.records || res.data) || [];
            $select.empty().append(`<option value="">${SES.i18n.t('kanban.proposal.mail.template.select')}</option>`);
            
            // AI提案文が存在する場合は一番上に追加
            if (propRes.code === 200 && propRes.data && propRes.data.proposalEmailText) {
                $select.append(`<option value="-1" class="text-primary fw-bold">✨ ${SES.i18n.t('kanban.proposal.mail.template.ai')}</option>`);
            }
            
            list.forEach(t => $select.append(`<option value="${t.id}">${SES.escapeHtml(t.templateName)}</option>`));
        }).fail(function() {
            $select.html(`<option value="">${SES.i18n.t('js.kanban.mail.fetch_error')}</option>`);
        });
    }).fail(function() {
        // 詳細取得に失敗した場合でもテンプレート取得は試みる
        $.get('/api/email-templates', function(res) {
            const list = res.data && (res.data.records || res.data) || [];
            $select.empty().append(`<option value="">${SES.i18n.t('kanban.proposal.mail.template.select')}</option>`);
            list.forEach(t => $select.append(`<option value="${t.id}">${SES.escapeHtml(t.templateName)}</option>`));
        }).fail(function() {
            $select.html(`<option value="">${SES.i18n.t('js.kanban.mail.fetch_error')}</option>`);
        });
    });
    
    bootstrap.Modal.getOrCreateInstance(document.getElementById('mailModal')).show();
}

// #1172: 送信前に必ずプレビュー（件名・本文）を見せ、自動で埋められなかった
// 変数は入力欄を出して埋めさせる。未入力のままでは送信できない（サーバー側でも止める）。
let mailPreviewReady = false;
let mailVariableValues = {};

function resetMailPreview() {
    mailPreviewReady = false;
    mailVariableValues = {};
    $('#mail-preview-area').addClass('d-none');
    $('#mail-missing-variables').empty();
    $('#mail-send-btn-label').text(SES.i18n.t('kanban.proposal.mail.preview'));
}

function collectMailVariables() {
    // プレビュー再描画で入力欄が消えても値を保持する
    document.querySelectorAll('#mail-missing-variables input[data-variable]').forEach(input => {
        const value = input.value.trim();
        if (value) mailVariableValues[input.dataset.variable] = value;
    });
    return Object.assign({}, mailVariableValues);
}

function sendProposalMail() {
    const proposalId = $('#mail-proposalId').val();
    const templateId = $('#mail-template').val();
    const to = $('#mail-to').val();
    if (!templateId) { Toast.error(SES.i18n.t('js.kanban.mail.select_template')); return; }

    if (!mailPreviewReady) {
        $.ajax({
            url: `/api/proposals/${proposalId}/mail-preview`,
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ templateId: templateId, to: to, variables: collectMailVariables() }),
            success: function(res) {
                if (res.code !== 200 || !res.data) {
                    Toast.error(res.message || SES.i18n.t('js.kanban.mail.preview_error'));
                    return;
                }
                renderMailPreview(res.data);
            },
            error: function(xhr) {
                const msg = (xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('js.kanban.mail.preview_error');
                Toast.error(msg);
            }
        });
        return;
    }

    $.ajax({
        url: `/api/proposals/${proposalId}/send-mail`,
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ templateId: templateId, to: to, variables: collectMailVariables() }),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.kanban.mail.success'));
                bootstrap.Modal.getInstance(document.getElementById('mailModal')).hide();
            } else {
                Toast.error(res.message || SES.i18n.t('js.kanban.mail.error'));
            }
        },
        error: function(xhr) {
            const msg = (xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('js.kanban.mail.error');
            Toast.error(msg);
        }
    });
}

function renderMailPreview(data) {
    const missing = (data.missingVariables || []).filter(name => name !== '...');
    const $missing = $('#mail-missing-variables');
    $missing.empty();
    if (missing.length > 0) {
        $missing.append(`<div class="alert alert-warning py-2 small">${SES.escapeHtml(SES.i18n.t('kanban.proposal.mail.missingVariables'))}</div>`);
        missing.forEach(name => {
            const id = 'mail-var-' + name.replace(/[^A-Za-z0-9_]/g, '_');
            $missing.append(`
                <div class="mb-2">
                    <label class="form-label text-muted small" for="${id}">{${SES.escapeHtml(name)}}</label>
                    <input type="text" class="form-control bg-dark border-secondary text-light" id="${id}" data-variable="${SES.escapeHtml(name)}" value="${SES.escapeHtml(mailVariableValues[name] || '')}">
                </div>`);
        });
        // 入力したらプレビューを更新できるよう、確認ボタンへ戻す
        $missing.find('input[data-variable]').on('input', function() {
            mailVariableValues[this.dataset.variable] = this.value.trim();
            mailPreviewReady = false;
            $('#mail-send-btn-label').text(SES.i18n.t('kanban.proposal.mail.preview'));
        });
    }
    $('#mail-preview-subject').text(data.subject || '');
    $('#mail-preview-body').text(data.body || '');
    $('#mail-preview-area').removeClass('d-none');
    mailPreviewReady = missing.length === 0;
    $('#mail-send-btn-label').text(mailPreviewReady
        ? SES.i18n.t('kanban.proposal.mail.confirmSend')
        : SES.i18n.t('kanban.proposal.mail.preview'));
}

// AIの下書きの注意は、作成した直後だけ出す（開き直したときは消す。#1281）。
$(document).on('show.bs.modal', '.modal', function() {
    $(this).find('#prop-ai-draft-notice').addClass('d-none');
});
