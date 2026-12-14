// Integration Hub inboundイベント/DLQ管理画面

$(document).ready(function() {
    loadInboundEvents(1);
});

function loadInboundEvents(page = 1) {
    const data = {
        current: page,
        size: 25,
        status: $('#statusFilter').val(),
        providerName: $('#providerFilter').val()
    };
    $.ajax({
        url: '/api/integration-hub/inbound-events',
        method: 'GET',
        data: data,
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderInboundEvents(res.data.records || []);
                renderInboundPagination(res.data);
            } else {
                Toast.error(SES.i18n.t('integrationHub.inbound.toast.loadFailed', '受信イベントの取得に失敗しました'));
            }
        },
        error: function() { Toast.error(SES.i18n.t('common.msg.networkError', '通信エラーが発生しました')); }
    });
}

// 状態の表示名は integrationHub.inbound.status.* から引く（#568。言語切替に追従させる）。
// keyは連結せず値ごとに書く（値域を画面の中で閉じ、keyの欠落をテストで拾えるようにする）。
const INBOUND_STATUS_META = {
    RECEIVED: { cls: 'status-secondary', key: 'integrationHub.inbound.status.RECEIVED' },
    PROCESSING: { cls: 'status-primary', key: 'integrationHub.inbound.status.PROCESSING' },
    PROCESSED: { cls: 'status-success', key: 'integrationHub.inbound.status.PROCESSED' },
    DUPLICATE: { cls: 'status-info', key: 'integrationHub.inbound.status.DUPLICATE' },
    CONFLICT: { cls: 'status-warning', key: 'integrationHub.inbound.status.CONFLICT' },
    DLQ: { cls: 'status-danger', key: 'integrationHub.inbound.status.DLQ' }
};

function inboundStatusLabel(status) {
    if (!status) return '-';
    const meta = Object.prototype.hasOwnProperty.call(INBOUND_STATUS_META, status) ? INBOUND_STATUS_META[status] : null;
    return meta ? SES.i18n.t(meta.key) : status;
}

/**
 * 処理結果コードの表示名（#567）。内部コードは画面に出さず、表示名だけを出してコードはtitle（ツールチップ）に残す。
 * 未知のコードは汎用の「その他の結果」にする（ERR_DUPLICATE 等の生コードを本文に露出しない）。
 */
const INBOUND_RESULT_KEYS = {
    ERR_DLQ: 'integrationHub.inbound.result.ERR_DLQ',
    ERR_CONFLICT: 'integrationHub.inbound.result.ERR_CONFLICT',
    ERR_VALIDATION: 'integrationHub.inbound.result.ERR_VALIDATION',
    ERR_AUTH: 'integrationHub.inbound.result.ERR_AUTH',
    ERR_DUPLICATE: 'integrationHub.inbound.result.ERR_DUPLICATE',
    ERR_RECEIVED: 'integrationHub.inbound.result.ERR_RECEIVED',
    OK: 'integrationHub.inbound.result.OK',
    SUCCESS: 'integrationHub.inbound.result.SUCCESS',
    DUPLICATE_IGNORED: 'integrationHub.inbound.result.DUPLICATE_IGNORED',
    INBOUND_ACCEPTED: 'integrationHub.inbound.result.INBOUND_ACCEPTED',
    INBOUND_PROCESSING_FAILED: 'integrationHub.inbound.result.INBOUND_PROCESSING_FAILED',
    PAYLOAD_HASH_CONFLICT: 'integrationHub.inbound.result.PAYLOAD_HASH_CONFLICT'
};

function inboundResultLabel(code) {
    if (!code) return '-';
    if (Object.prototype.hasOwnProperty.call(INBOUND_RESULT_KEYS, code)) {
        return SES.i18n.t(INBOUND_RESULT_KEYS[code]);
    }
    return SES.i18n.t('integrationHub.inbound.result.unknown', 'その他の結果');
}

function renderInboundEvents(records) {
    const tbody = $('#inbound-event-table-body').empty();
    if (!records.length) {
        tbody.append('<tr><td colspan="6" class="text-center text-muted py-4">' + SES.escapeHtml(SES.i18n.t('common.msg.noData', 'データがありません')) + '</td></tr>');
        return;
    }
    records.forEach(function(event) {
        const dlq = event.status === 'DLQ';
        const replayLabel = SES.escapeHtml(SES.i18n.t('integrationHub.inbound.replay', '再実行'));
        const replay = dlq
            ? `<button class="btn btn-sm btn-outline-primary text-nowrap js-replay-inbound" data-reference="${SES.escapeHtml(event.reference || '')}" title="Replay">${replayLabel}</button>`
            : '<span class="text-muted small">-</span>';
        const meta = INBOUND_STATUS_META[event.status] || { cls: 'status-secondary' };
        const statusBadge = `<span class="status-badge ${meta.cls} text-nowrap" title="${SES.escapeHtml(event.status || '')}">${SES.escapeHtml(inboundStatusLabel(event.status))}</span>`;
        const receivedText = event.receivedAt ? String(event.receivedAt).replace('T', ' ').substring(0, 16) : '-';
        const resultHtml = event.resultCode
            ? `<span title="${SES.escapeHtml(event.resultCode)}">${SES.escapeHtml(inboundResultLabel(event.resultCode))}</span>`
            : '-';
        tbody.append(`<tr>
            <td class="ps-4 text-muted small text-nowrap">${SES.escapeHtml(receivedText)}</td>
            <td class="small text-nowrap">${SES.escapeHtml(event.clientId || '-')}</td>
            <td><div>${SES.escapeHtml(event.providerName || '-')}</div><div class="text-muted small font-monospace">${SES.escapeHtml(event.providerEventId || '-')}</div></td>
            <td class="text-nowrap">${statusBadge}</td>
            <td class="small">${resultHtml}</td>
            <td class="text-end pe-4 text-nowrap">${replay}</td>
        </tr>`);
    });
    tbody.find('.js-replay-inbound').on('click', function() {
        replayInboundEvent($(this).attr('data-reference') || '');
    });
}

function replayInboundEvent(reference) {
    Swal.fire({
        title: SES.i18n.t('integrationHub.inbound.replayConfirm.title', '失敗イベントを再実行しますか？'),
        text: SES.i18n.t('integrationHub.inbound.replayConfirm.text', '元イベントは変更されず、現在のスコープで再検証・再実行します。'),
        input: 'text',
        inputLabel: SES.i18n.t('integrationHub.inbound.replayConfirm.reasonLabel', '理由コード（例: INCIDENT_RECOVERY）'),
        inputPlaceholder: 'INCIDENT_RECOVERY',
        inputAttributes: { maxlength: 64, autocapitalize: 'characters' },
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('integrationHub.inbound.replay', '再実行'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
        inputValidator: value => /^[A-Z][A-Z0-9_]{0,63}$/.test(value || '')
            ? undefined
            : SES.i18n.t('integrationHub.inbound.replayConfirm.reasonInvalid', '大文字の理由コードを入力してください')
    }).then(function(result) {
        if (!result.isConfirmed) return;
        $.ajax({
             url: '/api/integration-hub/inbound-events/' + encodeURIComponent(reference) + '/replay',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({reasonCode: result.value}),
            success: function(res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('integrationHub.inbound.toast.replayed', '再実行を記録しました'));
                    loadInboundEvents(1);
                } else { Toast.error(SES.i18n.t('integrationHub.inbound.toast.replayFailed', '再実行に失敗しました')); }
            },
            error: function() { Toast.error(SES.i18n.t('integrationHub.inbound.toast.replayFailed', '再実行に失敗しました')); }
        });
    });
}

function renderInboundPagination(pageData) {
    const container = $('#inbound-event-pagination').empty();
    const total = Number(pageData.total || 0);
    const current = Number(pageData.current || 1);
    const size = Number(pageData.size || 25);
    const pages = Math.ceil(total / size);
    container.append(`<span class="text-muted small">${SES.escapeHtml(SES.i18n.t('integrationHub.inbound.pageSummary', [total, current]))}</span>`);
    if (pages > 1) {
        const nav = $('<nav><ul class="pagination pagination-sm mb-0"></ul></nav>');
        nav.attr('aria-label', SES.i18n.t('integrationHub.inbound.pagesAria', '受信イベントのページ'));
        const ul = nav.find('ul');
        for (let i = 1; i <= pages; i++) {
            if (i > 3 && i < pages - 2 && Math.abs(i - current) > 1) continue;
            const link = $(`<li class="page-item ${i === current ? 'active' : ''}"><a class="page-link bg-dark border-secondary text-light" href="#">${i}</a></li>`);
            link.on('click', function(e) { e.preventDefault(); loadInboundEvents(i); });
            ul.append(link);
        }
        container.append(nav);
    }
}
