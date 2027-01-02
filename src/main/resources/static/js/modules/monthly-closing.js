// 月次締めチェックリスト（monthly-closing-checklist / P3）
let closingSummary = null;
let closingRequest = 0; // 遅れて届いた前の月の応答で上書きしない

// 実績・検収の状態はDBに日本語値で保存されるため、表示時に既存の表示名キーで翻訳する（#597）。
// 未知の値はそのまま出し、状態を黙って消さない。
function workRecordStatusLabel(status) {
    return status ? SES.i18n.t('workRecord.status.' + status, status) : '';
}
function acceptanceStatusLabel(status) {
    return status ? SES.i18n.t('acceptance.status.' + status, status) : '';
}

document.addEventListener('DOMContentLoaded', () => {
    // 既定=前月
    const now = new Date();
    const prev = new Date(now.getFullYear(), now.getMonth() - 1, 1);
    document.getElementById('closingMonth').value = SES.util.getLocalDateString(prev).slice(0, 7);

    document.getElementById('btnLoadClosing').addEventListener('click', loadClosing);
    // 締め完了/解除ボタンは権限のないロール（HR等）には描画されないためnullガードする（R3R-08）。
    const btnConfirm = document.getElementById('btnConfirmClosing');
    if (btnConfirm) btnConfirm.addEventListener('click', confirmClosing);
    const btnReopen = document.getElementById('btnReopenClosing');
    if (btnReopen) btnReopen.addEventListener('click', reopenClosing);
    loadClosing();
});

function loadClosing() {
    const month = document.getElementById('closingMonth').value;
    if (!month) return;
    const requested = ++closingRequest;
    fetch('/api/monthly-closing/summary?month=' + encodeURIComponent(month))
        .then(res => res.json()).then(data => {
            if (requested !== closingRequest) return;
            if (data.code !== 200) {
                (window.Toast || SES.toast).error(data.message);
                showClosingLoadError(data.message);
                return;
            }
            closingSummary = data.data;
            renderCards();
        }).catch(error => {
            if (requested !== closingRequest) return;
            console.error(error);
            showClosingLoadError();
        });
}

/** 確認項目を読めなかった時は、失敗と「もう一度」を出し、確かめないまま締めを申請させない（#1881）。 */
function showClosingLoadError(reason) {
    closingSummary = null;
    ['closedBanner', 'diffWarning', 'accountingConnectionWarning', 'btnReopenClosing'].forEach(id => {
        const el = document.getElementById(id);
        if (el) el.classList.add('d-none');
    });
    const confirmBtn = document.getElementById('btnConfirmClosing');
    if (confirmBtn) confirmBtn.disabled = true;
    document.getElementById('closingDetail').innerHTML = '';
    SES.listLoadError.show('#closingCards', 1, loadClosing, reason);
}

function card(titleKey, count, items, linkFn, severity) {
    const zero = count === 0;
    let colorClass = 'status-badge status-success';
    if (!zero) {
        colorClass = severity === 'danger' ? 'status-badge status-danger' : 'status-badge status-warning';
    }
    const div = document.createElement('div');
    div.className = 'col-6 col-md-4 col-xl-3';
    div.innerHTML =
        `<div class="card h-100" style="cursor:pointer">
            <div class="card-body text-center d-flex flex-column justify-content-center align-items-center py-3">
                <div class="small text-muted mb-2">${SES.escapeHtml(SES.i18n.t(titleKey))}</div>
                <span class="${colorClass} fs-5 px-3 py-1">${count}</span>
            </div>
        </div>`;
    // titleKeyは既知の定数だが、クリックハンドラはdata属性経由で安全に紐付ける
    div.querySelector('.card').addEventListener('click', () => showClosingDetail(titleKey));
    return div;
}

function renderCards() {
    const s = closingSummary;
    const cards = document.getElementById('closingCards');
    cards.innerHTML = '';
    cards.appendChild(card('closing.item.unentered', s.unenteredCount, null, null, 'warning'));
    cards.appendChild(card('closing.item.unconfirmed', s.unconfirmedCount, null, null, 'warning'));
    cards.appendChild(card('closing.item.unbilled', s.unbilledCount, null, null, 'warning'));
    cards.appendChild(card('closing.item.unpaidBp', s.unpaidBpCount, null, null, 'warning'));
    cards.appendChild(card('closing.item.overdue', s.overdueCount, null, null, 'danger'));
    // (g) 未検収件数（R4.2）: 締めは妨げない（overdueと同じ扱い）
    cards.appendChild(card('closing.item.unaccepted', s.unacceptedCount, null, null, 'warning'));
    cards.appendChild(card('closing.item.compliance', s.complianceCount, null, null, 'danger'));

    const confirmBtn = document.getElementById('btnConfirmClosing');
    if (confirmBtn) confirmBtn.disabled = !s.readyToClose || s.closed || !!s.accountingConnectionMissing;
    const connectionWarning = document.getElementById('accountingConnectionWarning');
    if (connectionWarning) connectionWarning.classList.toggle('d-none', !s.accountingConnectionMissing || !!s.closed);

    const banner = document.getElementById('closedBanner');
    const reopenBtn = document.getElementById('btnReopenClosing');
    if (s.closed) {
        banner.classList.remove('d-none');
        banner.textContent = SES.i18n.t('closing.status.closed', [s.closedByName || '', (s.closedAt || '').replace('T', ' ')]);
        if (reopenBtn) reopenBtn.classList.remove('d-none');
    } else {
        banner.classList.add('d-none');
        if (reopenBtn) reopenBtn.classList.add('d-none');
    }

    const diff = document.getElementById('diffWarning');
    const hasRemaining = s.unenteredCount + s.unconfirmedCount + s.unbilledCount + s.unpaidBpCount > 0;
    diff.classList.toggle('d-none', !(s.closed && hasRemaining));

    document.getElementById('closingDetail').innerHTML = '';
}

/** 明細の操作ボタン。行き先の画面を開けない閲覧者には出さない（#1508）。 */
function closingAction(menuKey, href, labelKey) {
    return SES.menu.can(menuKey)
        ? `<a href="${href}" class="btn btn-sm btn-outline-primary">${SES.escapeHtml(SES.i18n.t(labelKey))}</a>` : '-';
}

function showClosingDetail(key) {
    const s = closingSummary;
    const month = encodeURIComponent(s.month);
    let rows = [];
    let headers = [];
    // 数値列（金額・残高・実績時間）の列番号。見出し・セルとも右寄せにする（#941）。
    let numericCols = [];
    const h = (k) => SES.i18n.t(k);
    if (key === 'closing.item.unentered') {
        headers = [h('closing.detail.contractNo'), h('closing.detail.engineer'), h('closing.detail.project'), h('closing.detail.action')];
        rows = s.unenteredWork.map(r => [r.contractNo, r.engineerName, r.projectName, closingAction('work-record', `/work-record?month=${month}`, 'closing.detail.openWorkRecord')]);
    } else if (key === 'closing.item.unconfirmed') {
        headers = [h('closing.detail.contractNo'), h('closing.detail.engineer'), h('closing.detail.project'), h('closing.detail.status'), h('closing.detail.hours'), h('closing.detail.action')];
        numericCols = [4];
        rows = s.unconfirmedRecords.map(r => [r.contractNo, r.engineerName, r.projectName, workRecordStatusLabel(r.status), r.actualHours, closingAction('work-record', `/work-record?month=${month}`, 'closing.detail.openWorkRecord')]);
    } else if (key === 'closing.item.unbilled') {
        headers = [h('closing.detail.customerEngineer'), h('closing.detail.project'), h('closing.detail.amount'), h('closing.detail.action')];
        let html = `<h5>${SES.escapeHtml(SES.i18n.t(key))}</h5>`;
        if (!s.unbilledConfirmed || s.unbilledConfirmed.length === 0) {
            html += `<p class="text-muted">${SES.escapeHtml(h('closing.detail.empty'))}</p>`;
        }
        (s.unbilledConfirmed || []).forEach(g => {
            html += `<h6>${SES.escapeHtml(g.customerName)} (${SES.escapeHtml(h('closing.detail.subtotal'))}: ¥${Number(g.subtotal || 0).toLocaleString()})</h6>`;
            html += `<div class="table-responsive"><table class="table table-sm table-bordered"><thead><tr>`;
            headers.forEach((hdr, i) => html += `<th${i === 2 ? ' class="text-end tabular-nums text-nowrap"' : ''}>${SES.escapeHtml(hdr)}</th>`);
            html += `</tr></thead><tbody>`;
            g.items.forEach(r => {
                html += `<tr>
                    <td>${SES.escapeHtml(r.engineerName)}</td>
                    <td>${SES.escapeHtml(r.projectName)}</td>
                    <td class="text-end tabular-nums text-nowrap">¥${Number(r.billingAmount || 0).toLocaleString()}</td>
                    <td>${closingAction('invoice', `/invoice?month=${month}&customerId=${encodeURIComponent(g.customerId)}`, 'closing.detail.createInvoice')}</td>
                </tr>`;
            });
            html += `</tbody></table></div>`;
        });
        document.getElementById('closingDetail').innerHTML = html;
        return;
    } else if (key === 'closing.item.unpaidBp') {
        headers = [h('closing.detail.engineer'), h('closing.detail.project'), h('closing.detail.amount'), h('closing.detail.action')];
        numericCols = [2];
        rows = s.unpaidBp.map(r => [r.engineerName, r.projectName, r.amount == null ? '-' : '¥' + Number(r.amount).toLocaleString(), closingAction('invoice', `/invoice?tab=bp-payment&month=${month}`, 'closing.detail.openPayment')]);
    } else if (key === 'closing.item.overdue') {
        headers = [h('closing.detail.invoiceNo'), h('closing.detail.customer'), h('closing.detail.balance'), h('closing.detail.dueDate'), h('closing.detail.action')];
        numericCols = [2];
        rows = s.overdueInvoices.map(r => [r.invoiceNo, r.customerName, '¥' + Number(r.balance || 0).toLocaleString(), r.dueDate, closingAction('invoice', `/invoice?invoiceId=${encodeURIComponent(r.invoiceId)}`, 'closing.detail.remind')]);
    } else if (key === 'closing.item.unaccepted') {
        headers = [h('closing.detail.contractNo'), h('closing.detail.engineer'), h('closing.detail.project'), h('closing.detail.workMonth'), h('closing.detail.status'), h('closing.detail.action')];
        rows = (s.unaccepted || []).map(r => [r.contractNo, r.engineerName, r.projectName, r.workMonth, acceptanceStatusLabel(r.status), closingAction('acceptance', `/acceptance?month=${month}`, 'closing.detail.openAcceptance')]);
    } else if (key === 'closing.item.compliance') {
        // 該当リスク列は最終列(操作)より前のため showClosingDetail の共通ループでエスケープされる。
        // 生HTML(<br>等)は差し込まずプレーンテキストで連結する。
        headers = [h('closing.detail.contractNo'), h('closing.detail.engineer'), h('closing.detail.project'), h('closing.detail.risk'), h('closing.detail.action')];
        rows = s.complianceFindings.map(r => [r.contractNo, r.engineerName, r.projectName,
            (r.findings || []).map(f => f.message).join(' / '),
            closingAction('compliance', `/compliance`, 'closing.detail.openDetail')]);
    }
    let html = `<h5>${SES.escapeHtml(SES.i18n.t(key))}</h5><div class="table-responsive"><table class="table table-sm table-bordered"><thead><tr>`;
    headers.forEach((hdr, i) => html += `<th${numericCols.includes(i) ? ' class="text-end tabular-nums text-nowrap"' : ''}>${SES.escapeHtml(hdr)}</th>`);
    html += '</tr></thead><tbody>';
    if (rows.length === 0) {
        html += `<tr><td colspan="${headers.length}" class="text-center text-muted">${SES.escapeHtml(h('closing.detail.empty'))}</td></tr>`;
    }
    rows.forEach(r => {
        html += '<tr>';
        for (let i = 0; i < r.length - 1; i++) {
            html += `<td${numericCols.includes(i) ? ' class="text-end tabular-nums text-nowrap"' : ''}>${SES.escapeHtml(String(r[i] == null ? '' : r[i]))}</td>`;
        }
        html += `<td>${r[r.length - 1]}</td></tr>`;
    });
    html += '</tbody></table></div>';
    document.getElementById('closingDetail').innerHTML = html;
}

async function confirmClosing() {
    const month = document.getElementById('closingMonth').value;
    const result = await Swal.fire({
        title: SES.i18n.t('closing.confirm.title'),
        text: SES.i18n.t('closing.confirm.text', [month]),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('closing.btn.confirmRequest'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    });
    if (!result.isConfirmed) return;
    const button = document.getElementById('btnConfirmClosing');
    if (button) button.disabled = true;
    fetch('/api/monthly-closing/confirm', {
        method: 'POST',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify({ month })
    }).then(res => res.json()).then(data => {
        if (data.code === 200) { SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。')); loadClosing(); }
        else (window.Toast || SES.toast).error(data.message);
    }).catch(e => {
        console.error(e);
        (window.Toast || SES.toast).error(SES.i18n.t('closing.error.network', '通信エラーが発生しました'));
    }).finally(() => { if (button) button.disabled = false; });
}

async function reopenClosing() {
    const month = document.getElementById('closingMonth').value;
    // 締め解除は理由必須（#1146）。承認画面に理由が残る。
    const result = await Swal.fire({
        title: SES.i18n.t('closing.reopen.title'),
        text: SES.i18n.t('closing.reopen.text', [month]),
        input: 'textarea',
        inputLabel: SES.i18n.t('closing.reopen.reason', '解除理由'),
        inputPlaceholder: SES.i18n.t('closing.reopen.reasonPlaceholder', '解除する理由を入力してください'),
        inputAttributes: { maxlength: 500 },
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('closing.btn.reopenRequest'),
        cancelButtonText: SES.i18n.t('common.btn.cancel'),
        preConfirm: (value) => {
            if (!value || !value.trim()) {
                Swal.showValidationMessage(SES.i18n.t('closing.reopen.reasonRequired', '解除理由を入力してください'));
                return false;
            }
            return value.trim();
        }
    });
    if (!result.isConfirmed) return;
    const button = document.getElementById('btnReopenClosing');
    if (button) button.disabled = true;
    fetch('/api/monthly-closing/reopen', {
        method: 'POST',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify({ month, reason: result.value })
    }).then(res => res.json()).then(data => {
        if (data.code === 200) { SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。')); loadClosing(); }
        else (window.Toast || SES.toast).error(data.message);
    }).catch(e => {
        console.error(e);
        (window.Toast || SES.toast).error(SES.i18n.t('closing.error.network', '通信エラーが発生しました'));
    }).finally(() => { if (button) button.disabled = false; });
}
