const CRM_OPPORTUNITY_STAGES = ['見込', '要件確認', '提案準備', '見積提出', '交渉', '受注', '失注'];
$(function () { loadAssignees(); loadCustomerOptions(); loadOpportunities(); initOpportunityDragDrop(); if (SES.menu.can('proposal')) $('#opportunityModal .modal-footer').prepend(`<button type="button" id="opportunity-create-proposal" class="btn btn-outline-info me-auto" onclick="openOpportunityProposal()">${SES.i18n.t('crm.opportunity.createProposal')}</button>`); $('#opportunityModal').on('hidden.bs.modal', function () { window._editingOpportunityId = null; }); });

function loadCustomerOptions() {
    $.get('/api/customers/options', function(res) {
        if (res.code !== 200) return;
        const options = (res.data || []).map(c => `<option value="${c.id}">${SES.escapeHtml(c.name || '')}</option>`).join('');
        $('#opportunity-customer-filter').append(options);
        $('#opportunity-customer').append(options);
    });
}

function applyOpportunityFilters() {
    const params = new URLSearchParams(window.location.search);
    const customerId = $('#opportunity-customer-filter').val();
    const stage = $('#opportunity-stage-filter').val();
    customerId ? params.set('customerId', customerId) : params.delete('customerId');
    stage ? params.set('stage', stage) : params.delete('stage');
    history.replaceState(null, '', `${location.pathname}?${params.toString()}`);
    loadOpportunities(1);
}

function loadAssignees() {
    $.get('/api/crm/leads/assignees', function(res) {
        if (res.code !== 200) return;
        const current = $('#opportunity-owner').val();
        $('#opportunity-owner').html(`<option value="">${SES.i18n.t('crm.opportunity.unassigned')}</option>` + (res.data || []).map(u => `<option value="${u.id}">${SES.escapeHtml(u.name || '')}</option>`).join(''));
        setOpportunityOwner(current);
    });
}

// 担当者が候補に無い・候補の読込前でも「未割当」に見せない。そのまま保存して担当を消さないため（#1771）。
function setOpportunityOwner(ownerUserId) {
    const select = $('#opportunity-owner');
    const value = ownerUserId == null ? '' : String(ownerUserId);
    if (value && !select.find('option').filter(function () { return this.value === value; }).length) {
        select.append($('<option>').val(value).text('#' + value));
    }
    select.val(value);
}

// #249: かんばんはステージごとに取得する。全ステージ一括のページ分けでは
// 列の件数バッジとカードがそのページ分だけになり、実数と食い違うため。
const OPPORTUNITY_PAGE_SIZE = 50;
// APIのsize上限（サーバ側で1000に丸められる）。「もっと見る」の先頭再取得で使う。
const OPPORTUNITY_MAX_PAGE_SIZE = 1000;
let opportunityStageTotals = {};
let opportunityStagePages = {};
let opportunityLoadSequence = 0;
// 列ごとの取得中フラグ（stage -> 取得を開始したload sequence）。連打による
// 同じ範囲の二重取得を防ぐ。sequenceで持つのは、再読込後に旧取得の完了が
// 新しい取得のフラグを消さないようにするため。
let opportunityStageLoading = {};

function opportunityFilterParams() {
    const query = new URLSearchParams(window.location.search);
    const params = {};
    if (query.get('customerId')) params.customerId = query.get('customerId');
    if (query.get('ownerUserId')) params.ownerUserId = query.get('ownerUserId');
    return { params, stage: query.get('stage') };
}

function loadOpportunities() {
    const sequence = ++opportunityLoadSequence;
    const { params, stage } = opportunityFilterParams();
    const stages = CRM_OPPORTUNITY_STAGES;
    window.crmOpportunities = [];
    opportunityStageTotals = {};
    opportunityStagePages = {};
    opportunityStageLoading = {};
    $('#opportunity-board [data-stage] .crm-kanban-list').empty();
    renderOpportunityPagination(null);
    // 件数が届くまでは 0 と出さない（#1593）。
    updateOpportunityCounts();
    // ステージ絞り込み時も、他列の件数バッジは実数を示す（カードは絞り込み列だけ）。
    const requests = stages.map(stageName => fetchOpportunityStage(
        stageName, 1, params, sequence, !stage || stageName === stage));
    Promise.all(requests).catch(() => {
        if (sequence === opportunityLoadSequence) Toast.error(SES.i18n.t('crm.opportunity.loadFailed'));
    });
}

function fetchOpportunityStage(stageName, page, params, sequence, renderCards = true, size = null) {
    const requestParams = Object.assign({}, params,
        { stage: stageName, current: page, size: size != null ? size : (renderCards ? OPPORTUNITY_PAGE_SIZE : 1) });
    if (renderCards) {
        opportunityStageLoading[stageName] = sequence;
        // 取得中は「もっと見る」を無効化して連打を防ぐ（loadMore側のガードと二重）。
        renderOpportunityLoadMore(stageName);
    }
    const request = $.get('/api/crm/opportunities', requestParams).then(function (res) {
        if (sequence !== opportunityLoadSequence || res.code !== 200) return;
        const payload = res.data || {};
        const rows = payload.records || [];
        opportunityStageTotals[stageName] = payload.total != null ? payload.total : rows.length;
        opportunityStagePages[stageName] = payload.current || page;
        if (renderCards) {
            // 既に盤面（他列含む）にあるカードは描画しない。ドラッグ移動や
            // 先頭再取得で同じ行が返っても重複カードを作らないため。
            const displayedIds = new Set();
            $('#opportunity-board .crm-opportunity-card').each(function () {
                displayedIds.add(String(this.dataset.id));
            });
            const freshRows = rows.filter(row => {
                const id = String(row.id);
                if (displayedIds.has(id)) return false;
                displayedIds.add(id);
                return true;
            });
            const knownIds = new Set((window.crmOpportunities || []).map(item => String(item.id)));
            window.crmOpportunities = (window.crmOpportunities || [])
                .concat(freshRows.filter(row => !knownIds.has(String(row.id))));
            freshRows.forEach(renderOpportunityCard);
            renderOpportunityLoadMore(stageName);
        }
        updateOpportunityCounts();
    });
    // 成功・失敗どちらでも取得中フラグを解き、ボタンの無効化を戻す。
    // 自分が立てたフラグ（同じsequence）の場合だけ消す。
    const clearLoading = () => {
        if (renderCards && opportunityStageLoading[stageName] === sequence) {
            delete opportunityStageLoading[stageName];
            if (sequence === opportunityLoadSequence) renderOpportunityLoadMore(stageName);
        }
    };
    return request.then(
        () => { clearLoading(); },
        err => { clearLoading(); throw err; });
}

function loadMoreOpportunities(stageName) {
    // 取得中の連打では同じ範囲を二重に取りに行かない。
    if (opportunityStageLoading[stageName] != null) return;
    const { params } = opportunityFilterParams();
    const list = $(`#opportunity-board .crm-kanban-list[data-stage="${CSS.escape(stageName)}"]`);
    const shown = list.find('.crm-opportunity-card').length;
    // APIはcurrent/size方式でoffsetを直接指定できない。単純に次ページを取ると、
    // ドラッグ移動で列の並びがずれた分だけ重複・欠落する（移動元では1件飛ばし、
    // 移動先では末尾が重複する）。そこで表示済み件数をoffset代わりに使い、
    // 「表示済み+50件」を先頭から再取得して未表示分だけ追加する。
    // 残る限界: 表示済みがsize上限1000件に達した列では先頭再取得で進めないため
    // ページ方式へ戻す。その状態で移動が挟まると欠落し得るが、重複は描画前除外で防ぐ。
    // また他ユーザーの同時更新や取得中のドラッグでは件数バッジが一時的に古くなり得る
    // （再読込で解消。重複カードは作らない）。
    if (shown >= OPPORTUNITY_MAX_PAGE_SIZE) {
        const nextPage = Math.floor(shown / OPPORTUNITY_PAGE_SIZE) + 1;
        fetchOpportunityStage(stageName, nextPage, params, opportunityLoadSequence, true, OPPORTUNITY_PAGE_SIZE)
            .catch(() => Toast.error(SES.i18n.t('crm.opportunity.loadFailed')));
        return;
    }
    const size = Math.min(shown + OPPORTUNITY_PAGE_SIZE, OPPORTUNITY_MAX_PAGE_SIZE);
    fetchOpportunityStage(stageName, 1, params, opportunityLoadSequence, true, size)
        .catch(() => Toast.error(SES.i18n.t('crm.opportunity.loadFailed')));
}

// 列に未表示の商機が残っている場合だけ「もっと見る」を出す。取得中は無効化する。
function renderOpportunityLoadMore(stageName) {
    const list = $(`#opportunity-board .crm-kanban-list[data-stage="${CSS.escape(stageName)}"]`);
    list.find('[data-load-more]').remove();
    const shown = list.find('.crm-opportunity-card').length;
    const total = opportunityStageTotals[stageName] || 0;
    if (shown < total) {
        const loading = opportunityStageLoading[stageName] != null;
        list.append(`<button type="button" class="btn btn-sm btn-outline-secondary w-100" data-load-more="${SES.escapeHtml(stageName)}" ${loading ? 'disabled' : ''} onclick="loadMoreOpportunities('${SES.escapeHtml(stageName)}')">${SES.escapeHtml(SES.i18n.t('crm.opportunity.loadMore'))} (${shown} / ${total})</button>`);
    }
}

function renderOpportunityPagination(page) {
    // ステージ別取得では全体のページ送りは使わない。1ページ以下なら残っていた表示を消す（#250）。
    if (!page || page.pages === undefined || page.pages <= 1) { $('#opportunity-pagination').empty(); return; }
    $('#opportunity-pagination').html(`<button class="btn btn-sm btn-outline-secondary" ${page.current <= 1 ? 'disabled' : ''} onclick="loadOpportunities(${page.current - 1})">‹</button><span class="mx-2 text-muted">${page.current} / ${page.pages}</span><button class="btn btn-sm btn-outline-secondary" ${page.current >= page.pages ? 'disabled' : ''} onclick="loadOpportunities(${page.current + 1})">›</button>`);
}

function renderOpportunityCard(item) {
    const list = $(`#opportunity-board .crm-kanban-list[data-stage="${CSS.escape(item.stage)}"]`); if (!list.length) return;
    list.append(`<div class="crm-opportunity-card card bg-dark border-secondary mb-2 p-2" draggable="true" data-id="${item.id}" data-stage="${SES.escapeHtml(item.stage)}" data-version="${item.version || 1}" tabindex="0" role="button" onclick="editOpportunity(${item.id})" onkeydown="if(event.key==='Enter'||event.key===' '){event.preventDefault();editOpportunity(${item.id})}"><div class="fw-bold text-light">${SES.escapeHtml(item.title || '')}</div><div class="small text-muted">${SES.escapeHtml(item.customerName || '')}</div><div class="small text-info mt-1">${item.unitPrice == null ? '-' : `¥${Number(item.unitPrice).toLocaleString()}`} · <span data-opportunity-probability>${item.probability == null ? '-' : item.probability + '%'}</span></div></div>`);
}

function initOpportunityDragDrop() {
    $(document).on('dragstart', '.crm-opportunity-card', function (event) { this.classList.add('crm-dragging'); event.originalEvent.dataTransfer.setData('text/plain', this.dataset.id); this.dataset.originStage = this.dataset.stage; this.dataset.originIndex = $(this).index(); });
    $(document).on('dragend', '.crm-opportunity-card', function () { this.classList.remove('crm-dragging'); });
    $(document).on('dragover', '.crm-kanban-list', function (event) { event.preventDefault(); });
    // 画面の外にある列（失注など）へも落とせるように、盤面の左右の端へ近づけたら横へ送る（#1752）。
    $(document).on('dragover', '#opportunity-board', function (event) {
        const board = document.getElementById('opportunity-board');
        if (!board || !document.querySelector('.crm-opportunity-card.crm-dragging')) return;
        const step = opportunityAutoScrollStep(board.getBoundingClientRect(), event.originalEvent.clientX);
        if (step) board.scrollLeft += step;
    });
    $(document).on('drop', '.crm-kanban-list', function (event) { event.preventDefault(); const card = document.querySelector('.crm-opportunity-card.crm-dragging'); if (!card) return; const from = card.dataset.originStage; const to = this.dataset.stage; if (from === to) return; this.appendChild(card); changeOpportunityStage(card, from, to); });
}

/** ドラッグ中の横送りの量。画面に見えている盤面の端から OPPORTUNITY_SCROLL_EDGE px 以内だけ動かす。 */
const OPPORTUNITY_SCROLL_EDGE = 80;
function opportunityAutoScrollStep(rect, clientX) {
    const viewportWidth = window.innerWidth || rect.right;
    const left = Math.max(rect.left, 0);
    const right = Math.min(rect.right, viewportWidth);
    if (right - left < OPPORTUNITY_SCROLL_EDGE * 2) return 0;
    if (clientX >= right - OPPORTUNITY_SCROLL_EDGE) return 20;
    if (clientX <= left + OPPORTUNITY_SCROLL_EDGE) return -20;
    return 0;
}

function changeOpportunityStage(card, from, to) {
    if (to === '失注') {
        // 失注理由はブラウザ標準のpromptではなく画面内モーダルで必須入力させる（#543）。キャンセル時は元の列へ戻す。
        promptOpportunityLostReason().then(reason => {
            if (reason == null) { rollbackOpportunityCard(card, from, to); return; }
            submitOpportunityStageChange(card, from, to, reason);
        });
        return;
    }
    submitOpportunityStageChange(card, from, to, null);
}

function promptOpportunityLostReason() {
    return Swal.fire({
        title: SES.i18n.t('crm.opportunity.lostReasonPrompt'),
        input: 'textarea',
        inputAttributes: { maxlength: 500 },
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('crm.opportunity.lostReasonConfirm'),
        cancelButtonText: SES.i18n.t('common.cancel'),
        inputValidator: (value) => {
            if (!value || !value.trim()) return SES.i18n.t('error.opportunity.lostReasonRequired');
            if (value.trim().length > 500) return SES.i18n.t('error.opportunity.lostReasonTooLong');
            return undefined;
        },
        ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
    }).then(result => (result.isConfirmed ? result.value.trim() : null));
}

function submitOpportunityStageChange(card, from, to, lostReason) {
    // #760: 成功時は応答の最新version・確度をcardだけでなくwindow.crmOpportunitiesのitemと
    // カード表示にも反映する。itemが古いままだと直後の編集保存が版競合になり確度も古く出る。
    const oldVersion = Number(card.dataset.version || 1);
    // 移動成功後は2列とも表示済み件数がずれるが、「もっと見る」は表示済み件数を
    // offset代わりに先頭から再取得する方式（loadMoreOpportunities）なので、
    // ここで2列を再取得しなくても次の追加取得で重複・欠落しない。
    $.ajax({ url: `/api/crm/opportunities/${card.dataset.id}/stage`, method: 'PUT', contentType: 'application/json', data: JSON.stringify({ stage: to, version: oldVersion, lostReason: lostReason }) }).done(res => { if (res.code === 200) { const updated = res.data || {}; card.dataset.stage = to; card.dataset.version = updated.version; if (opportunityStageTotals[from] != null) opportunityStageTotals[from] = Math.max(0, opportunityStageTotals[from] - 1); if (opportunityStageTotals[to] != null) opportunityStageTotals[to] += 1; const item = (window.crmOpportunities || []).find(x => String(x.id) === String(card.dataset.id)); if (item) { item.stage = to; if (updated.version != null) item.version = updated.version; if (Object.prototype.hasOwnProperty.call(updated, 'probability')) item.probability = updated.probability; if (Object.prototype.hasOwnProperty.call(updated, 'probabilityOverrideReason')) item.probabilityOverrideReason = updated.probabilityOverrideReason; if (Object.prototype.hasOwnProperty.call(updated, 'lostReason')) item.lostReason = updated.lostReason; if (Object.prototype.hasOwnProperty.call(updated, 'stageChangedAt')) item.stageChangedAt = updated.stageChangedAt; } const probabilityLabel = card.querySelector ? card.querySelector('[data-opportunity-probability]') : null; if (probabilityLabel && Object.prototype.hasOwnProperty.call(updated, 'probability')) probabilityLabel.textContent = updated.probability == null ? '-' : updated.probability + '%'; updateOpportunityCounts(); renderOpportunityLoadMore(from); renderOpportunityLoadMore(to); } else { rollbackOpportunityCard(card, from, to); Toast.error(res.message); } }).fail(xhr => { rollbackOpportunityCard(card, from, to); Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('crm.opportunity.stageChangeFailed')); });
}

function rollbackOpportunityCard(card, from, to) { $(`#opportunity-board .crm-kanban-list[data-stage="${CSS.escape(from)}"]`).append(card); card.dataset.stage = from; updateOpportunityCounts(); renderOpportunityLoadMore(from); if (to) renderOpportunityLoadMore(to); }
function updateOpportunityCounts() { $('#opportunity-board .crm-kanban-column').each(function () { const stageName = $(this).attr('data-stage'); const total = opportunityStageTotals[stageName]; $(this).find('[data-count]').text(total != null ? total : '…'); const list = $(this).find('.crm-kanban-list'); list.find('[data-empty]').remove(); if (total === 0 && !list.find('.crm-opportunity-card').length) list.append(`<div class="small text-muted text-center py-3" data-empty>${SES.escapeHtml(SES.i18n.t('common.noData', 'データがありません'))}</div>`); }); }
function openOpportunityModal(item) { window._editingOpportunityId = item ? item.id : null; $('#opportunity-form')[0].reset(); $('#opportunity-id').val(item ? item.id : ''); $('#opportunity-version').val(item ? item.version : ''); $('#opportunity-count').val(item && item.requiredCount || 1); $('#opportunity-probability').val(item && item.probability != null ? item.probability : 20); setOpportunityOwner(item && item.ownerUserId); $('#opportunity-create-proposal').toggleClass('d-none', !item); renderOpportunityStageControls(item); if (item) { $('#opportunity-customer').val(item.customerId); $('#opportunity-title').val(item.title); $('#opportunity-month').val(item.expectedStartMonth || ''); $('#opportunity-duration').val(item.durationMonths || ''); $('#opportunity-price').val(item.unitPrice ?? ''); $('#opportunity-amount').val(item.expectedAmount ?? ''); $('#opportunity-next-action').val(item.nextActionDate || ''); $('#opportunity-competitor').val(item.competitor || ''); $('#opportunity-override-reason').val(item.probabilityOverrideReason || ''); } bootstrap.Modal.getOrCreateInstance(document.getElementById('opportunityModal')).show(); }
function editOpportunity(id) { const item = (window.crmOpportunities || []).find(x => x.id === id); if (item) openOpportunityModal(item); }
function openOpportunityProposal() { if (window._editingOpportunityId) window.location.href = `/proposal/kanban?sourceOpportunityId=${window._editingOpportunityId}`; }
function saveOpportunity() { const form = document.getElementById('opportunity-form'); if (form && !form.reportValidity()) return; const id = $('#opportunity-id').val(); const data = { customerId: Number($('#opportunity-customer').val()), title: $('#opportunity-title').val(), expectedStartMonth: $('#opportunity-month').val() || null, durationMonths: $('#opportunity-duration').val() ? Number($('#opportunity-duration').val()) : null, requiredCount: Number($('#opportunity-count').val() || 1), unitPrice: $('#opportunity-price').val() ? Number($('#opportunity-price').val()) : null, expectedAmount: $('#opportunity-amount').val() ? Number($('#opportunity-amount').val()) : null, probability: $('#opportunity-probability').val() ? Number($('#opportunity-probability').val()) : null, ownerUserId: $('#opportunity-owner').val() ? Number($('#opportunity-owner').val()) : null, nextActionDate: $('#opportunity-next-action').val() || null, competitor: $('#opportunity-competitor').val() || null, probabilityOverrideReason: $('#opportunity-override-reason').val() || null, version: id ? Number($('#opportunity-version').val()) : null }; const existing = id ? (window.crmOpportunities || []).find(x => String(x.id) === String(id)) : null;
    SES.pastDate.confirm([{ label: SES.i18n.t('crm.opportunity.nextAction'), value: data.nextActionDate, before: existing && existing.nextActionDate }], () => $.ajax({ url: id ? `/api/crm/opportunities/${id}` : '/api/crm/opportunities', method: id ? 'PUT' : 'POST', contentType: 'application/json', data: JSON.stringify(data) }).done(res => { if (res.code === 200) { Toast.success(SES.i18n.t('success.save')); bootstrap.Modal.getInstance(document.getElementById('opportunityModal')).hide(); loadOpportunities(); } else Toast.error(res.message); }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.saveFailed')))); }

// サーバーの遷移表（OpportunityServiceImpl の ALLOWED_TRANSITIONS と ROLLBACK_STAGES）と一致させる。
// 遷移できるかの最終判定はサーバーが行う。ここは編集の窓の選択肢を出すためだけに使う（#1594）。
const OPPORTUNITY_NEXT_STAGES = {
    '見込': ['要件確認', '失注'],
    '要件確認': ['提案準備', '失注', '見込'],
    '提案準備': ['見積提出', '失注', '要件確認'],
    '見積提出': ['交渉', '失注', '提案準備'],
    '交渉': ['受注', '失注', '見積提出'],
    '受注': [],
    '失注': []
};

function renderOpportunityStageControls(item) {
    const next = item ? (OPPORTUNITY_NEXT_STAGES[item.stage] || []) : [];
    const terminal = !!item && !next.length;
    $('#opportunity-stage-area').toggleClass('d-none', !item);
    $('#opportunity-delete').toggleClass('d-none', !item);
    // 受注・失注の商機は内容を変えられない（サーバーも拒否する）ので、保存を押させない。
    $('#opportunity-save').prop('disabled', terminal);
    if (!item) return;
    $('#opportunity-stage-current').text(SES.i18n.e('opportunityStage', item.stage));
    $('#opportunity-stage-controls').toggleClass('d-none', terminal);
    $('#opportunity-stage-next').html(next.map(stage =>
        `<option value="${SES.escapeHtml(stage)}">${SES.escapeHtml(SES.i18n.e('opportunityStage', stage))}</option>`).join(''));
    $('#opportunity-stage-note').text(SES.i18n.t(terminal ? 'crm.opportunity.stage.terminalNote' : 'crm.opportunity.stage.note'));
}

// 編集の窓からの段階の変更。窓に入力した内容は保存しないので、先に保存するよう案内に書く。
function changeStageFromModal() {
    const item = (window.crmOpportunities || []).find(x => String(x.id) === String(window._editingOpportunityId));
    const to = $('#opportunity-stage-next').val();
    if (!item || !to) return;
    const ask = to === '失注' ? promptOpportunityLostReason().then(reason => ({ ok: reason != null, reason }))
        : to === '受注' ? Swal.fire({
            title: SES.i18n.t('crm.opportunity.stage.wonTitle'), text: SES.i18n.t('crm.opportunity.stage.wonText'),
            icon: 'question', showCancelButton: true,
            confirmButtonText: SES.i18n.t('crm.opportunity.stage.change'), cancelButtonText: SES.i18n.t('common.cancel')
        }).then(result => ({ ok: !!result.isConfirmed, reason: null }))
        : Promise.resolve({ ok: true, reason: null });
    ask.then(answer => {
        if (!answer.ok) return;
        const button = $('#opportunity-stage-change').prop('disabled', true);
        $.ajax({
            url: `/api/crm/opportunities/${item.id}/stage`, method: 'PUT', contentType: 'application/json',
            data: JSON.stringify({ stage: to, version: Number(item.version || 1), lostReason: answer.reason })
        }).done(res => {
            if (res.code !== 200) { Toast.error(res.message); return; }
            Toast.success(SES.i18n.t('crm.opportunity.stage.changed'));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('opportunityModal')).hide();
            loadOpportunities();
        }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('crm.opportunity.stageChangeFailed')))
            .always(() => button.prop('disabled', false));
    });
}

function deleteOpportunity() {
    const item = (window.crmOpportunities || []).find(x => String(x.id) === String(window._editingOpportunityId));
    if (!item) return;
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle'), text: SES.i18n.t('crm.opportunity.deleteText'), icon: 'warning',
        showCancelButton: true, confirmButtonColor: '#dc3545',
        confirmButtonText: SES.i18n.t('common.delete'), cancelButtonText: SES.i18n.t('common.cancel')
    }).then(result => {
        if (!result.isConfirmed) return;
        $.ajax({ url: `/api/crm/opportunities/${item.id}?version=${Number(item.version || 1)}`, method: 'DELETE' }).done(res => {
            if (res.code !== 200) { Toast.error(res.message); return; }
            Toast.success(SES.i18n.t('success.delete'));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('opportunityModal')).hide();
            loadOpportunities();
        }).fail(xhr => Toast.error((xhr.responseJSON || {}).message || SES.i18n.t('error.deleteFailed')));
    });
}
