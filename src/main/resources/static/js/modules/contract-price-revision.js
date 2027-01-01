// 契約単価改定履歴（contract-price-history / P6）
$(function () {
    // 編集モーダル表示時: 改定エリアは既存契約かつ原価閲覧権限（canViewCost）のある
    // 利用者だけに出す（#684。原価入力が必須の改定を権限なしに見せると403になる）。
    // 履歴の有無による単価欄の読み取り専用化は、権限によらず既存契約で確認する。
    $('#contractModal').on('shown.bs.modal', function () {
        const id = $('#cont-id').val();
        if (id) {
            $('#priceRevisionArea').toggle(window.contractCanViewCost === true);
            refreshPriceRevisionState(id);
        } else {
            $('#priceRevisionArea').hide();
            $('#cont-sellingPrice, #cont-costPrice').prop('readonly', false);
        }
    });
});

function refreshPriceRevisionState(contractId) {
    fetch(`/api/contracts/${contractId}/price-revisions`)
        .then(res => res.json()).then(data => {
            if (data.code !== 200) return;
            const list = data.data || [];
            const hasHistory = list.length > 0;
            // 履歴がある契約は単価直接編集を禁止し「単価改定」経由に一本化する。
            $('#cont-sellingPrice, #cont-costPrice').prop('readonly', hasHistory);
            const d = new Date();
            const nowMonth = d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0');
            const hasReserved = list.some(h => h.applyFromMonth > nowMonth);
            $('#reservedBadge').toggle(hasReserved);
        });
}

// 遡及改定警告を初期化する（別契約のmodalへ旧warningが残らないようにする / R3R-30）。
function hidePriceRevWarning() {
    const el = document.getElementById('priceRevWarning');
    if (el) el.classList.add('d-none');
}

function openPriceRevisionModal() {
    const id = $('#cont-id').val();
    // ボタンを隠すだけに頼らず、権限なしでは原価入力モーダルも開かない（#684）。
    if (!id || window.contractCanViewCost !== true) return;
    // modal open時に必ず警告を初期化する。
    hidePriceRevWarning();
    loadPriceRevisions(id);
    new bootstrap.Modal(document.getElementById('priceRevisionModal')).show();
}

function loadPriceRevisions(contractId) {
    // 履歴load開始時に警告を初期化する。
    hidePriceRevWarning();
    fetch(`/api/contracts/${contractId}/price-revisions`)
        .then(res => res.json()).then(data => {
            if (data.code !== 200) { hidePriceRevWarning(); return; }
            const tbody = document.querySelector('#priceRevTable tbody');
            tbody.innerHTML = '';
            const d = new Date();
            const nowMonth = d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0');
            (data.data || []).forEach(h => {
                const future = h.applyFromMonth > nowMonth;
                const tr = document.createElement('tr');
                tr.innerHTML = `
                    <td>${SES.escapeHtml(h.applyFromMonth)}</td>
                    <td class="text-end tabular-nums">￥${Number(h.sellingPrice).toLocaleString()}</td>
                    <td class="text-end tabular-nums">${h.costPrice != null ? '￥' + Number(h.costPrice).toLocaleString() : '---'}</td>
                    <td>${h.reason ? SES.escapeHtml(h.reason) : ''}</td>
                    <td>${future ? `<button class="btn btn-sm btn-outline-danger" onclick="deletePriceRevision(${contractId}, '${h.applyFromMonth}')">×</button>` : ''}</td>`;
                tbody.appendChild(tr);
            });
            if (!(data.data || []).length) tbody.innerHTML = SES.emptyRowHtml(5);
        }).catch(() => hidePriceRevWarning());
}

function submitPriceRevision() {
    const contractId = $('#cont-id').val();
    const form = document.getElementById('priceRevForm');
    const body = {
        applyFromMonth: form.applyFromMonth.value,
        sellingPrice: form.sellingPrice.value ? Number(form.sellingPrice.value) : null,
        costPrice: form.costPrice.value ? Number(form.costPrice.value) : null,
        reason: form.reason.value || null
    };
    if (!body.applyFromMonth) return;
    return fetch(`/api/contracts/${contractId}/price-revisions`, {
        method: 'POST',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify(body)
    }).then(res => res.json()).then(data => {
        if (data.code !== 200) { Toast.error(data.message || SES.i18n.t('common.msg.saveFail')); return; }
        const warning = false;
        SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
        form.reset();
        loadPriceRevisions(contractId);
        refreshPriceRevisionState(contractId);
    }).catch(error => {
        console.error(error);
        Toast.error(SES.i18n.t('common.msg.networkError'));
    });
}

function deletePriceRevision(contractId, month) {
    SES.util.confirm(
        SES.i18n.t('contract.priceRevision.deleteConfirm', [month],
            '「' + month + '」からの単価改定予約を削除しますか？'),
        function () { deletePriceRevisionConfirmed(contractId, month); },
        { title: SES.i18n.t('common.deleteConfirmTitle', '削除確認'),
          confirmButtonText: SES.i18n.t('common.delete', '削除'),
          confirmButtonColor: '#dc3545' });
}

function deletePriceRevisionConfirmed(contractId, month) {
    return fetch(`/api/contracts/${contractId}/price-revisions/${month}`, {
        method: 'DELETE', headers: SES.csrf.header()
    }).then(res => res.json()).then(data => {
        if (data.code === 200) { loadPriceRevisions(contractId); refreshPriceRevisionState(contractId); }
        else Toast.error(data.message || SES.i18n.t('common.msg.saveFail'));
    }).catch(error => {
        console.error(error);
        Toast.error(SES.i18n.t('common.msg.networkError'));
    });
}
