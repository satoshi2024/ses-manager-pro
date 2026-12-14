// 受信デジタルインボイス一覧（#409: 詳細・絞り込み・0件表示・多言語対応）
document.addEventListener('DOMContentLoaded', function() {
    document.getElementById('inboundSearchForm')?.addEventListener('submit', function(e) {
        e.preventDefault();
        loadInboundInvoices(1);
    });
    loadInboundInvoices(1);
});

function inboundStatusLabel(status) {
    switch (status) {
        case 'PENDING_REVIEW': return SES.i18n.t('inboundInvoice.status.pendingReview', 'レビュー待ち');
        case 'ACCEPTED': return SES.i18n.t('inboundInvoice.status.accepted', '承認済み');
        case 'REJECTED_AUTO': return SES.i18n.t('inboundInvoice.status.rejectedAuto', '自動差戻し');
        case 'REJECTED_MANUAL': return SES.i18n.t('inboundInvoice.status.rejectedManual', '差戻し済み');
        default: return status || '-';
    }
}

function inboundMatchLabel(matchStatus) {
    switch (matchStatus) {
        case 'MATCHED': return SES.i18n.t('inboundInvoice.match.matched', '照合済み');
        case 'UNMATCHED': return SES.i18n.t('inboundInvoice.match.unmatched', '未照合');
        default: return matchStatus || '-';
    }
}

function loadInboundInvoices(page = 1) {
    const status = document.getElementById('inboundStatusFilter')?.value || '';
    let url = `/api/inbound-invoices?current=${page}&size=10`;
    if (status) url += `&status=${encodeURIComponent(status)}`;
    SES.api.get(url).then(pageData => {
        if (!pageData) return;
        const tbody = document.querySelector('#inboundInvoiceTable tbody');
        tbody.innerHTML = '';
        if (SES.pagination) {
            SES.pagination.render('pagination', pageData.current, pageData.pages, p => loadInboundInvoices(p));
        }
        if (!pageData.records || pageData.records.length === 0) {
            const tr = document.createElement('tr');
            const td = document.createElement('td');
            td.colSpan = 6;
            td.className = 'text-center text-muted';
            td.textContent = SES.i18n.t('inboundInvoice.empty', '該当する受信インボイスはありません');
            tr.appendChild(td);
            tbody.appendChild(tr);
            return;
        }
        pageData.records.forEach(inv => {
            const tr = document.createElement('tr');
            tr.innerHTML = `
                <td>${SES.escapeHtml(inv.messageId || '-')}</td>
                <td>${SES.escapeHtml(inv.providerMessageId || '-')}</td>
                <td>${SES.escapeHtml(inv.receivedAt ? String(inv.receivedAt).replace('T', ' ') : '-')}</td>
                <td><span class="badge bg-${getStatusColor(inv.status)}">${SES.escapeHtml(inboundStatusLabel(inv.status))}</span></td>
                <td>${SES.escapeHtml(inboundMatchLabel(inv.matchStatus))}</td>
                <td><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                    <button type="button" class="btn btn-sm btn-outline-info" onclick="showInboundDetail(${inv.id})">${SES.escapeHtml(SES.i18n.t('inboundInvoice.btn.detail', '詳細'))}</button>
                    ${inv.status === 'PENDING_REVIEW' ? `
                        <button type="button" class="btn btn-sm btn-success" onclick="reviewInvoice(${inv.id}, 'ACCEPT')">${SES.escapeHtml(SES.i18n.t('inboundInvoice.btn.approve', '承認'))}</button>
                        <button type="button" class="btn btn-sm btn-danger" onclick="reviewInvoice(${inv.id}, 'REJECT')">${SES.escapeHtml(SES.i18n.t('inboundInvoice.btn.reject', '差戻し'))}</button>
                    ` : ''}
                </div></td>
            `;
            tbody.appendChild(tr);
        });
    }).catch(error => {
        console.error(error);
        SES.toast.error(error.message || SES.i18n.t('inboundInvoice.error.loadFailed', '受信請求書の取得に失敗しました'));
    });
}

function showInboundDetail(id) {
    SES.api.get(`/api/inbound-invoices/${encodeURIComponent(id)}`).then(d => {
        const row = (label, value) =>
            `<tr><th class="text-start">${SES.escapeHtml(label)}</th><td class="text-start">${SES.escapeHtml(value == null || value === '' ? '-' : String(value))}</td></tr>`;
        let html = '<table class="table table-sm"><tbody>'
            + row(SES.i18n.t('inboundInvoice.table.invoiceNumber', '請求書番号'), d.invoiceNumber)
            + row(SES.i18n.t('inboundInvoice.detail.supplier', '発行元'), d.supplierName)
            + row(SES.i18n.t('inboundInvoice.detail.amount', '請求金額'),
                d.amount == null ? null : '￥' + Number(d.amount).toLocaleString())
            + row(SES.i18n.t('inboundInvoice.detail.issueDate', '発行日'), d.issueDate)
            + row(SES.i18n.t('inboundInvoice.table.status', 'ステータス'), inboundStatusLabel(d.status))
            + row(SES.i18n.t('inboundInvoice.table.matchStatus', '照合状態'), inboundMatchLabel(d.matchStatus))
            + '</tbody></table>';
        if (d.xmlAvailable) {
            html += `<a class="btn btn-sm btn-outline-info" href="/api/digital-invoices/${encodeURIComponent(d.id)}/xml" target="_blank" rel="noopener noreferrer">${SES.escapeHtml(SES.i18n.t('inboundInvoice.detail.xmlDownload', 'XMLをダウンロード'))}</a>`;
        }
        Swal.fire({
            title: SES.i18n.t('inboundInvoice.detail.title', '受信インボイス詳細'),
            html: html,
            confirmButtonText: SES.i18n.t('common.ok', 'OK'),
            ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
        });
    }).catch(error => {
        console.error(error);
        SES.toast.error(error.message || SES.i18n.t('inboundInvoice.error.detailFailed', '受信インボイス詳細の取得に失敗しました'));
    });
}

function getStatusColor(status) {
    switch(status) {
        case 'PENDING_REVIEW': return 'warning';
        case 'ACCEPTED': return 'success';
        case 'REJECTED_AUTO':
        case 'REJECTED_MANUAL': return 'danger';
        default: return 'secondary';
    }
}

function reviewInvoice(id, action) {
    const actionText = action === 'ACCEPT'
        ? SES.i18n.t('inboundInvoice.btn.approve', '承認')
        : SES.i18n.t('inboundInvoice.btn.reject', '差戻し');
    Swal.fire({
        title: SES.i18n.t('common.title.confirm', '確認'),
        text: SES.i18n.t('inboundInvoice.confirm.review', 'このインボイスを{action}しますか？').replace('{action}', actionText),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: actionText,
        cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
        ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
    }).then(result => {
        if (result.isConfirmed) {
            SES.api.post(`/api/inbound-invoices/${encodeURIComponent(id)}/review?action=${encodeURIComponent(action)}`).then(() => {
                SES.toast.success(SES.i18n.t('inboundInvoice.toast.reviewed', '{action}しました').replace('{action}', actionText));
                return loadInboundInvoices(1);
            }).catch(error => {
                console.error(error);
                SES.toast.error(error.message || SES.i18n.t('inboundInvoice.error.reviewFailed', 'レビュー処理に失敗しました'));
            });
        }
    });
}
