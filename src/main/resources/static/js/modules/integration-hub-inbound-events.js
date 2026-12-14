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
                Toast.error('Inboundイベントの取得に失敗しました');
            }
        },
        error: function() { Toast.error('通信に失敗しました'); }
    });
}

const INBOUND_STATUS_META = {
    RECEIVED: { label: '受信済', cls: 'status-secondary' },
    PROCESSING: { label: '処理中', cls: 'status-primary' },
    PROCESSED: { label: '処理済', cls: 'status-success' },
    DUPLICATE: { label: '重複', cls: 'status-info' },
    CONFLICT: { label: '競合', cls: 'status-warning' },
    DLQ: { label: '失敗 (DLQ)', cls: 'status-danger' }
};

/**
 * 処理結果コードの表示名（#567）。内部コードは画面に出さず、表示名だけを出してコードはtitle（ツールチップ）に残す。
 * 未知のコードは汎用の「その他の結果」にする（ERR_DUPLICATE 等の生コードを本文に露出しない）。
 */
const INBOUND_RESULT_CODE_PATTERN = /^[A-Z0-9_]{1,64}$/;

function inboundResultLabel(code) {
    if (!code) return '-';
    if (INBOUND_RESULT_CODE_PATTERN.test(code)) {
        const key = 'integrationHub.inbound.result.' + code;
        const label = SES.i18n.t(key);
        if (label && label !== key) return label;
    }
    return SES.i18n.t('integrationHub.inbound.result.unknown', 'その他の結果');
}

function renderInboundEvents(records) {
    const tbody = $('#inbound-event-table-body').empty();
    if (!records.length) {
        tbody.append('<tr><td colspan="6" class="text-center text-muted py-4">データがありません</td></tr>');
        return;
    }
    records.forEach(function(event) {
        const dlq = event.status === 'DLQ';
        const replay = dlq
            ? `<button class="btn btn-sm btn-outline-primary text-nowrap js-replay-inbound" data-reference="${SES.escapeHtml(event.reference || '')}" title="Replay">再実行</button>`
            : '<span class="text-muted small">-</span>';
        const meta = INBOUND_STATUS_META[event.status] || { label: event.status || '-', cls: 'status-secondary' };
        const statusBadge = `<span class="status-badge ${meta.cls} text-nowrap" title="${SES.escapeHtml(event.status || '')}">${SES.escapeHtml(meta.label)}</span>`;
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
        title: '失敗イベントを再実行しますか？',
        text: '元イベントは変更されず、現在のスコープで再検証・再実行します。',
        input: 'text',
        inputLabel: '理由コード（例: INCIDENT_RECOVERY）',
        inputPlaceholder: 'INCIDENT_RECOVERY',
        inputAttributes: { maxlength: 64, autocapitalize: 'characters' },
        showCancelButton: true,
        confirmButtonText: '再実行',
        cancelButtonText: 'キャンセル',
        inputValidator: value => /^[A-Z][A-Z0-9_]{0,63}$/.test(value || '') ? undefined : '大文字の理由コードを入力してください'
    }).then(function(result) {
        if (!result.isConfirmed) return;
        $.ajax({
             url: '/api/integration-hub/inbound-events/' + encodeURIComponent(reference) + '/replay',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({reasonCode: result.value}),
            success: function(res) {
                if (res.code === 200) {
                    Toast.success('再実行を記録しました');
                    loadInboundEvents(1);
                } else { Toast.error('再実行に失敗しました'); }
            },
            error: function() { Toast.error('再実行に失敗しました'); }
        });
    });
}

function renderInboundPagination(pageData) {
    const container = $('#inbound-event-pagination').empty();
    const total = Number(pageData.total || 0);
    const current = Number(pageData.current || 1);
    const size = Number(pageData.size || 25);
    const pages = Math.ceil(total / size);
    container.append(`<span class="text-muted small">全 ${total} 件 / ${current}ページ</span>`);
    if (pages > 1) {
        const nav = $('<nav aria-label="Inbound event pages"><ul class="pagination pagination-sm mb-0"></ul></nav>');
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
