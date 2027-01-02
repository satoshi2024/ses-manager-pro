// 要員ポータル（経費申請 / engineer-self-service-portal-v2 B1）
document.addEventListener('DOMContentLoaded', () => {
    const form = document.getElementById('searchForm');
    if (form) form.addEventListener('submit', (e) => { e.preventDefault(); loadExpenses(1); });
    document.getElementById('expenseModal').addEventListener('hidden.bs.modal', () => {
        document.getElementById('expense-form').reset();
        document.getElementById('expense-id').value = '';
        document.getElementById('expenseModalTitle').textContent = SES.i18n.t('my.expense.new', '経費を登録');
        syncReceiptMetaVisibility();
    });
    document.getElementById('expense-has-reg')?.addEventListener('change', syncReceiptMetaVisibility);
    document.getElementById('expense-category')?.addEventListener('change', syncReceiptMetaVisibility);
    document.getElementById('expense-amount')?.addEventListener('input', syncReceiptMetaVisibility);
    document.getElementById('receiptModal').addEventListener('hidden.bs.modal', () => {
        document.getElementById('receipt-file').value = '';
        setReceiptPhoto(null);
        receiptUpload = null;
        setReceiptUploading(false);
    });
    initReceiptCamera();
    // #640: 経費日は当日まで（サーバーでも同じ検証を行う）。サーバーの今日は Asia/Tokyo
    // 基準のため、ブラウザの現地日付ではなく Asia/Tokyo の今日で max を決める。
    const tokyo = Object.fromEntries(new Intl.DateTimeFormat('en-US', {
        timeZone: 'Asia/Tokyo', year: 'numeric', month: '2-digit', day: '2-digit'
    }).formatToParts(new Date()).map(part => [part.type, part.value]));
    document.getElementById('expense-date').max = `${tokyo.year}-${tokyo.month}-${tokyo.day}`;
    // 圏外下書きが同期送信されたら一覧を読み直す（#1241追加指摘と同型）。モーダルの入力は触らない。
    window.addEventListener('ses:pwa-synced', event => {
        const screens = (event.detail && event.detail.screens) || [];
        if (screens.includes('expense')) loadExpenses(expensePage.current);
    });
    loadExpenses(1);
});

let expensePage = { current: 1, size: 10, total: 0 };
// 行データはインラインhandlerへ埋め込まず、idをキーにJS Mapで保持する（保存型XSS対策）。
let expenseRowMap = new Map();

const STATUS_BADGE = {
    '下書き': 'bg-secondary',
    '申請中': 'bg-info',
    '承認済': 'bg-primary',
    '会計連携済': 'bg-accent-blue',
    '支払済': 'bg-success'
};

// 通知から開いた時（?openId=）は対象の行を示す。後ろのページにある時は順に送る（#991）。
let expenseFocusDone = false;
function focusExpense() {
    if (expenseFocusDone || !new URLSearchParams(window.location.search).has('openId')) return;
    const button = document.querySelector(`#expense-table-body [data-action="detail"][data-id="${SES.focusTarget.id('openId')}"]`);
    if (!button && expensePage.current * expensePage.size < expensePage.total) {
        loadExpenses(expensePage.current + 1);
        return;
    }
    expenseFocusDone = true;
    SES.focusTarget.row(button ? button.closest('tr') : null);
}

function loadExpenses(page) {
    expensePage.current = page || 1;
    const status = document.getElementById('searchStatus').value || '';
    SES.api.get('/api/my/expenses', { status: status, current: expensePage.current, size: expensePage.size })
        .then(data => {
            expensePage = {
                current: data.current, size: data.size, total: data.total
            };
            renderExpenses(data.records || []);
            renderPagination();
            focusExpense();
        })
        .catch(() => { /* SES.apiが共通トーストを表示 */ });
}

function renderExpenses(rows) {
    const body = document.getElementById('expense-table-body');
    body.innerHTML = '';
    expenseRowMap.clear();
    if (rows.length === 0) {
        body.innerHTML = '<tr><td colspan="7" class="text-center py-4 text-muted">' + SES.escapeHtml(SES.i18n.t('my.expense.empty', '経費申請はありません')) + '</td></tr>';
        return;
    }
    rows.forEach(row => {
        expenseRowMap.set(String(row.id), row);
        const tr = document.createElement('tr');
        const statusText = displayStatus(row);
        const receiptCell = receiptCellHtml(row);
        // data-label はスマホ幅のカード化（#942）で見出しの代わりに出すラベル。
        // ボタンの生成条件・data-action は従来どおり（表示だけの追加）。
        tr.innerHTML = `
            <td class="ps-4" data-label="${SES.escapeHtml(SES.i18n.t('my.expense.no', '経費番号'))}">${SES.escapeHtml(row.expenseNo || ('EX-' + row.id))}</td>
            <td data-label="${SES.escapeHtml(SES.i18n.t('my.expense.date', '発生日'))}">${SES.escapeHtml(row.expenseDate || '-')}</td>
            <td data-label="${SES.escapeHtml(SES.i18n.t('my.expense.category', '科目'))}">${SES.escapeHtml(categoryLabel(row.category))}</td>
            <td class="text-end" data-label="${SES.escapeHtml(SES.i18n.t('my.expense.amount', '金額(円)'))}">${SES.escapeHtml(SES.util.formatCurrency(row.amount))}</td>
            <td data-label="${SES.escapeHtml(SES.i18n.t('my.expense.receipt', '領収書'))}"><div class="my-expense-receipt">${receiptCell}</div></td>
            <td data-label="${SES.escapeHtml(SES.i18n.t('common.status', '状態'))}"><div class="my-expense-status"><span class="badge ${expenseStatusBadgeClass(row)}">${SES.escapeHtml(statusText)}</span>${approvalCommentHtml(row)}</div></td>
            <td class="text-end pe-4" data-label="${SES.escapeHtml(SES.i18n.t('common.actions', '操作'))}"><div class="my-expense-actions">${actionCellHtml(row)}</div></td>`;
        body.appendChild(tr);
    });
    body.querySelectorAll('[data-action]').forEach(btn => {
        btn.addEventListener('click', () => handleAction(btn.dataset.action, btn.dataset.id));
    });
    body.querySelectorAll('[data-download-receipt]').forEach(link => {
        link.addEventListener('click', (e) => {
            e.preventDefault();
            SES.api.download('/api/my/expenses/' + encodeURIComponent(link.dataset.downloadReceipt) + '/receipt', 'receipt.pdf');
        });
    });
}

// 科目の内部値（日本語）を表示言語へ変換する。未知の値はそのまま表示する（#476）。
function categoryLabel(category) {
    const keys = {
        '交通費': 'my.expense.category.transport',
        '立替経費': 'my.expense.category.reimbursement',
        '研修費': 'my.expense.category.training'
    };
    if (!category) return '-';
    return keys[category] ? SES.i18n.t(keys[category], category) : category;
}

// 差戻し・競合・却下・取下げはapproval engineのstatusを導出して表示する（leaveと同じ扱い。#645）。
// 却下・取下げも経費の行は申請中のままなので、見ないと「申請中」のままに見えた。
function displayStatus(row) {
    if (row.status === '申請中') {
        if (row.approvalStatus === 'returned') return SES.i18n.t('my.expense.status.returned', '差戻し');
        if (row.approvalStatus === 'conflict') return SES.i18n.t('my.expense.status.conflict', '競合');
        if (row.approvalStatus === 'rejected') return SES.i18n.t('my.expense.status.rejected', '却下');
        if (row.approvalStatus === 'withdrawn') return SES.i18n.t('my.expense.status.withdrawn', '取下げ');
    }
    return SES.i18n.t('my.expense.status.' + row.status, row.status);
}

// #734: 却下・差戻しの理由を一覧でも読めるようにする（承認画面は要員が開けない）。
function approvalCommentHtml(row) {
    if (!row.approvalComment) return '';
    return `<div class="small text-muted mt-1">${SES.escapeHtml(SES.i18n.t('my.expense.approvalComment', '却下・差戻しの理由'))}: ${SES.escapeHtml(row.approvalComment)}</div>`;
}

function expenseStatusBadgeClass(row) {
    if (row.status === '申請中' && (row.approvalStatus === 'rejected' || row.approvalStatus === 'conflict')) return 'bg-danger';
    if (row.status === '申請中' && row.approvalStatus === 'returned') return 'bg-warning text-dark';
    if (row.status === '申請中' && row.approvalStatus === 'withdrawn') return 'bg-secondary';
    return STATUS_BADGE[row.status] || 'bg-secondary';
}

// #645: 却下・取下げは編集して下書きへ戻し、出し直せる。
function isTerminalApproval(row) {
    return row.status === '申請中' && (row.approvalStatus === 'rejected' || row.approvalStatus === 'withdrawn');
}

function receiptCellHtml(row) {
    // #1136: 差戻しは直して再申請できるため、領収書の差替えも出す。
    const canAttach = ['下書き', '申請中'].includes(row.status)
        && !['conflict', 'rejected', 'withdrawn'].includes(row.approvalStatus);
    const attachBtn = canAttach
        ? `<button type="button" class="btn btn-sm btn-outline-primary me-1" data-action="receipt" data-id="${SES.escapeHtml(String(row.id))}" aria-label="${SES.escapeHtml(SES.i18n.t('my.expense.receipt.attach', '添付'))}" title="${SES.escapeHtml(SES.i18n.t('my.expense.receipt.attach', '添付'))}"><i class="bi bi-paperclip"></i><span class="btn-label"> ${SES.escapeHtml(SES.i18n.t('my.expense.receipt.attach', '添付'))}</span></button>` : '';
    const downloadLink = row.receiptDocumentId
        ? `<a href="#" class="btn btn-sm btn-outline-info" data-download-receipt="${SES.escapeHtml(String(row.id))}" aria-label="${SES.escapeHtml(SES.i18n.t('my.expense.receipt.download', 'ダウンロード'))}" title="${SES.escapeHtml(SES.i18n.t('my.expense.receipt.download', 'ダウンロード'))}"><i class="bi bi-download"></i><span class="btn-label"> ${SES.escapeHtml(SES.i18n.t('my.expense.receipt.download', 'ダウンロード'))}</span></a>` : '';
    // #1137: 同じ領収書ファイルが他の経費でも使われていれば一覧でも注意する（申請は止めない）。
    const duplicateWarning = row.receiptDuplicateCount > 0
        ? `<div class="small text-warning mt-1">${SES.escapeHtml(SES.i18n.t('my.expense.receipt.duplicateWarning', [row.receiptDuplicateCount], '同じ領収書が他の経費 ' + row.receiptDuplicateCount + ' 件でも使われています'))}</div>` : '';
    return attachBtn + downloadLink + duplicateWarning;
}

function actionCellHtml(row) {
    const buttons = [`<button type="button" class="btn btn-sm btn-outline-info me-1" data-action="detail" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('my.expense.detail', '詳細'))}</button>`];
    if (row.status === '下書き') {
        buttons.push(`<button type="button" class="btn btn-sm btn-outline-secondary me-1" data-action="edit" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('common.edit', '編集'))}</button>`);
        buttons.push(`<button type="button" class="btn btn-sm btn-primary me-1" data-action="submit" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('my.expense.submit', '申請'))}</button>`);
        buttons.push(`<button type="button" class="btn btn-sm btn-outline-danger me-1" data-action="delete" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('common.delete', '削除'))}</button>`);
    } else if (isTerminalApproval(row)) {
        // 学習計画費用は計画が正本で本人編集も400になるため出さない（#852）
        if (!row.learningPlanManaged) {
            buttons.push(`<button type="button" class="btn btn-sm btn-outline-secondary me-1" data-action="edit" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('common.edit', '編集'))}</button>`);
        }
    } else if (row.approvalStatus === 'returned' || row.approvalStatus === 'conflict') {
        // #1136: 差戻しは編集してから再申請できる（学習計画費用は計画が正本のため出さない）。
        if (row.approvalStatus === 'returned' && !row.learningPlanManaged) {
            buttons.push(`<button type="button" class="btn btn-sm btn-outline-secondary me-1" data-action="edit" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('common.edit', '編集'))}</button>`);
        }
        buttons.push(`<button type="button" class="btn btn-sm btn-primary me-1" data-action="resubmit" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('my.expense.resubmit', '再申請'))}</button>`);
        if (row.approvalStatus === 'returned' && !row.learningPlanManaged) {
            buttons.push(withdrawButtonHtml(row));
        }
    } else if (row.status === '申請中' && !row.learningPlanManaged) {
        // #852: 申請中は本人が取り下げられる（承認待ちのまま滞留させない）。
        // 学習計画費用はサーバーが400で拒否するためボタンを出さない。
        buttons.push(withdrawButtonHtml(row));
    }
    return buttons.join('');
}

function withdrawButtonHtml(row) {
    return `<button type="button" class="btn btn-sm btn-outline-warning" data-action="withdraw" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('my.expense.withdraw', '取下げ'))}</button>`;
}

function handleAction(action, id) {
    if (action === 'detail') openDetailModal(id);
    else if (action === 'edit') openEditModal(id);
    else if (action === 'receipt') openReceiptModal(id);
    else if (action === 'submit') submitExpense(id);
    else if (action === 'resubmit') resubmitExpense(id);
    else if (action === 'delete') deleteExpense(id);
    else if (action === 'withdraw') withdrawExpense(id);
}

function renderPagination() {
    const info = document.getElementById('expense-page-info');
    const nav = document.getElementById('expense-pagination');
    if (!info || !nav) return;
    const totalPages = expensePage.total === 0 ? 0 : Math.ceil(expensePage.total / expensePage.size);
    const from = expensePage.total === 0 ? 0 : (expensePage.current - 1) * expensePage.size + 1;
    const to = Math.min(expensePage.current * expensePage.size, expensePage.total);
    info.textContent = SES.pagination.infoText(expensePage.total, from, to);
    let html = '';
    for (let p = 1; p <= totalPages; p++) {
        const active = p === expensePage.current ? 'active' : '';
        html += `<li class="page-item ${active}"><a class="page-link bg-dark border-secondary text-light" href="#" data-page="${p}">${p}</a></li>`;
    }
    nav.innerHTML = html;
    nav.querySelectorAll('[data-page]').forEach(a => {
        a.addEventListener('click', (e) => { e.preventDefault(); loadExpenses(Number(a.dataset.page)); });
    });
}

function openDetailModal(id) {
    const row = findRow(id);
    if (!row) return;
    document.getElementById('detail-expense-no').textContent = row.expenseNo || ('EX-' + row.id);
    document.getElementById('detail-expense-date').textContent = row.expenseDate || '-';
    document.getElementById('detail-expense-amount').textContent = SES.util.formatCurrency(row.amount);
    document.getElementById('detail-expense-status').textContent = displayStatus(row);
    document.getElementById('detail-expense-description').textContent = row.description || '-';
    // 承認・却下した人、日時、コメント（#1593。承認画面を開けない要員のため）。
    const decision = row.approvalDecision || {};
    const rejected = decision.action === 'REJECT' || decision.action === 'RETURN';
    document.getElementById('detail-expense-approver').textContent = decision.approverName || '-';
    document.getElementById('detail-expense-decided-at').textContent = decision.actedAt
        ? String(decision.actedAt).replace('T', ' ').slice(0, 16) : '-';
    document.getElementById('detail-expense-approval-comment-label').textContent = decision.action && !rejected
        ? SES.i18n.t('my.expense.decisionComment', '承認コメント')
        : SES.i18n.t('my.expense.approvalComment', '却下・差戻しの理由');
    document.getElementById('detail-expense-approval-comment').textContent = decision.comment || row.approvalComment || '-';
    document.getElementById('detail-expense-paid-at').textContent = row.paidAt
        ? String(row.paidAt).replace('T', ' ').slice(0, 16) : '-';
    new bootstrap.Modal(document.getElementById('expenseDetailModal')).show();
}

function syncReceiptMetaVisibility() {
    const hasReg = document.getElementById('expense-has-reg')?.value || '';
    const regWrap = document.getElementById('expense-reg-no-wrap');
    if (regWrap) regWrap.classList.toggle('d-none', hasReg !== '1');
    const cat = document.getElementById('expense-category')?.value || '';
    const amt = Number(document.getElementById('expense-amount')?.value || 0);
    const hint = document.getElementById('expense-transit-hint');
    if (hint) hint.classList.toggle('d-none', !(cat === '交通費' && amt >= 30000));
}

function openEditModal(id) {
    const row = findRow(id);
    if (!row) return;
    document.getElementById('expense-id').value = row.id;
    document.getElementById('expense-date').value = row.expenseDate || '';
    document.getElementById('expense-category').value = row.category || '';
    document.getElementById('expense-amount').value = row.amount || '';
    document.getElementById('expense-description').value = row.description || '';
    const cp = document.getElementById('expense-counterparty');
    if (cp) cp.value = row.counterpartyName || '';
    const hr = document.getElementById('expense-has-reg');
    if (hr) hr.value = (row.hasInvoiceReg === 1 || row.hasInvoiceReg === 0) ? String(row.hasInvoiceReg) : '';
    const rn = document.getElementById('expense-reg-no');
    if (rn) rn.value = row.invoiceRegNo || '';
    syncReceiptMetaVisibility();
    document.getElementById('expenseModalTitle').textContent = SES.i18n.t('my.expense.edit', '経費を編集');
    new bootstrap.Modal(document.getElementById('expenseModal')).show();
}

// 行データをidで引く（render時にMapへ格納済み）。
function findRow(id) {
    return expenseRowMap.get(String(id));
}

const EXPENSE_MAX_AMOUNT = 10000000;

function expenseAmountError(value) {
    const amount = Number(value);
    if (!Number.isFinite(amount) || amount <= 0) return SES.i18n.t('error.expense.invalidAmount', '金額は1円以上で入力してください');
    if (!Number.isInteger(amount)) return SES.i18n.t('error.expense.amountInteger', '金額は1円単位の整数で入力してください（小数は使えません）');
    if (amount > EXPENSE_MAX_AMOUNT) return SES.i18n.t('error.expense.amountTooLarge', '金額が上限（10,000,000円）を超えています');
    return null;
}

function saveExpense() {
    const id = document.getElementById('expense-id').value;
    const hasRegRaw = document.getElementById('expense-has-reg')?.value || '';
    const body = {
        expenseDate: document.getElementById('expense-date').value || null,
        category: document.getElementById('expense-category').value,
        amount: document.getElementById('expense-amount').value,
        description: document.getElementById('expense-description').value || null,
        counterpartyName: document.getElementById('expense-counterparty')?.value.trim() || null,
        hasInvoiceReg: hasRegRaw === '' ? null : Number(hasRegRaw),
        invoiceRegNo: hasRegRaw === '1' ? (document.getElementById('expense-reg-no')?.value.trim() || null) : null
    };
    if (!body.expenseDate || !body.category || !body.amount) {
        SES.toast.error(SES.i18n.t('my.expense.required', '必須項目を入力してください'));
        return;
    }
    // 上限・小数は送る前に理由を示す（#1841・#1842）。サーバーでも同じ検証を行う
    const amountError = expenseAmountError(body.amount);
    if (amountError) {
        SES.toast.error(amountError);
        document.getElementById('expense-amount').focus?.();
        return;
    }
    const row = id ? findRow(id) : null;
    const payload = Object.assign({}, body, id ? { id: Number(id) } : {});
    // 圏外下書き（pwaQueue）は要員だけが使う。社内の利用者はそのまま保存する（#1757）
    const request = !SES.pwaQueue ? (id
        ? SES.api.put('/api/my/expenses/' + encodeURIComponent(id), body)
        : SES.api.post('/api/my/expenses', body)) : SES.pwaQueue.request({
        screen: 'expense', method: id ? 'PUT' : 'POST',
        path: id ? '/api/my/pwa/expenses/drafts/' + encodeURIComponent(id) : '/api/my/pwa/expenses/drafts',
        month: body.expenseDate ? body.expenseDate.slice(0, 7) : null,
        baseVersion: Number(row?.version || 0),
        resourceKey: id ? `expense:${id}` : `expense:new:${Date.now()}`,
        payload
    });
    request.then(result => {
        if (result && result.conflict) {
            SES.toast.error(SES.i18n.t('error.pwa.conflict', 'サーバー側で変更がありました。下部の競合内容を確認してください'));
            return;
        }
        if (result && (result.skipped || result.paused || result.expired)) {
            SES.toast.error(SES.i18n.t('pwa.notConfirmed', '保存できたか確認できませんでした。一覧を確認し、無ければもう一度操作してください'));
            loadExpenses(expensePage.current);
            return;
        }
        bootstrap.Modal.getInstance(document.getElementById('expenseModal')).hide();
        if (result && result.queued) {
            SES.toast.info(SES.i18n.t('pwa.queued', '端末に保存しました。オンライン復帰後に同期します'));
        } else {
            // 領収書が無いと申請できないことを、申請の時ではなく保存した時に知らせる（#1602）。
            if (row && row.receiptDocumentId) SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
            else SES.toast.info(SES.i18n.t('my.expense.savedNeedsReceipt', '下書きを保存しました。申請するには、一覧から領収書を添付してください'));
            loadExpenses(expensePage.current);
        }
    }).catch(error => {
        if (!SES.pwaQueue) return; // SES.api が共通の表示をしている
        // pwaQueue経由はSES.apiの共通トーストを通らないため、入力エラーをここで表示する（#475）。
        // モーダルは閉じず入力を残し、修正して再保存できるようにする。
        SES.toast.error(SES.errorText(error, SES.i18n.t('common.error', '処理に失敗しました')));
    });
}

function openReceiptModal(id) {
    document.getElementById('receiptModal').dataset.expenseId = id;
    new bootstrap.Modal(document.getElementById('receiptModal')).show();
}

// #1878: カメラで撮った写真。ファイルの欄へ入れ直せない端末があるため、欄とは別に持って送る。
let receiptPhoto = null;

function setReceiptPhoto(photo) {
    receiptPhoto = photo;
    const label = document.getElementById('receipt-photo-name');
    label.textContent = photo
        ? SES.i18n.t('my.expense.receipt.photoSelected', [photo.name], '撮った写真を添付します: ' + photo.name) : '';
    label.classList.toggle('d-none', !photo);
}

// スマートフォンではカメラを直接起動して撮れるようにする。capture に対応しないブラウザー（PC）では
// 同じファイル選択の画面が開くだけなので、ボタンは隠したままにする。
function initReceiptCamera() {
    if (!('capture' in HTMLInputElement.prototype)) return;
    const camera = document.getElementById('receipt-camera');
    const fileInput = document.getElementById('receipt-file');
    const button = document.getElementById('receipt-camera-btn');
    button.classList.remove('d-none');
    button.addEventListener('click', () => {
        camera.value = ''; // 同じ名前で撮り直しても change が起きるようにする
        camera.click();
    });
    camera.addEventListener('change', () => {
        const photo = camera.files && camera.files[0];
        if (!photo) return; // 撮らずに戻った時は、選択済みのファイルを残す
        // 送るのは最後に選んだ1つだけ。撮った写真を使えない時も、前の選択を残すと取り違えて送るため消す。
        fileInput.value = '';
        const error = receiptFileError(photo, SES.i18n.t('my.expense.receipt.photoTooLarge',
            '写真が10MBを超えています。カメラの設定で写真のサイズ（画素数）を小さくして、撮り直してください'));
        setReceiptPhoto(error ? null : photo);
        if (error) SES.toast.error(error);
    });
    fileInput.addEventListener('change', () => {
        if (fileInput.files && fileInput.files[0]) setReceiptPhoto(null);
    });
}

// 送信中は選び直せないようにする（終わると窓が閉じ、選び直したファイルが消えるため）。
function setReceiptUploading(uploading) {
    document.getElementById('receipt-progress').classList.toggle('d-none', !uploading);
    ['receipt-upload-btn', 'receipt-camera-btn', 'receipt-file'].forEach(id => {
        document.getElementById(id).disabled = uploading;
    });
}

// 送る前の検査。問題が無ければ null。サーバー側でも同じ検証を行う。
function receiptFileError(file, tooLargeMessage) {
    // 許可形式（PDF/PNG/JPEG）以外を弾く（#474）。
    const receiptTypes = { pdf: 'application/pdf', png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg' };
    const extension = (file.name.split('.').pop() || '').toLowerCase();
    if (!receiptTypes[extension] || (file.type && file.type !== receiptTypes[extension])) {
        return SES.i18n.t('my.expense.receipt.invalidType', '領収書はPDF・PNG・JPEG形式のファイルを選択してください');
    }
    // #1135: 上限（サーバーの max-file-size=10MB）超過は送る前に理由と上限を示す。
    if (file.size > 10 * 1024 * 1024) return tooLargeMessage;
    return null;
}

// 今開いている添付の窓から始めた送信。窓を閉じると null に戻る。
let receiptUpload = null;

function uploadReceipt() {
    const id = document.getElementById('receiptModal').dataset.expenseId;
    const fileInput = document.getElementById('receipt-file');
    const file = receiptPhoto || (fileInput.files && fileInput.files[0]);
    if (!file) {
        SES.toast.error(SES.i18n.t('my.expense.receipt.selectFile', 'ファイルを選択してください'));
        return;
    }
    const error = receiptFileError(file, SES.i18n.t('my.expense.receipt.tooLarge', 'ファイルは10MB以下にしてください'));
    if (error) {
        SES.toast.error(error);
        return;
    }
    const upload = receiptUpload = {};
    setReceiptUploading(true);
    // 送信中に窓を閉じて別の添付を始めていたら、その窓の表示・選んだ写真・送信には触れない。
    const finish = () => {
        if (receiptUpload !== upload) return false;
        receiptUpload = null;
        setReceiptUploading(false);
        return true;
    };
    const formData = new FormData();
    formData.append('file', file);
    fetch('/api/my/expenses/' + encodeURIComponent(id) + '/receipt', {
        method: 'POST',
        headers: SES.csrf.header(),
        body: formData
    }).then(async res => {
        // #1135: 413等の応答はJSONでないことがあり、res.json()の失敗を握り潰すと
        // 何も知らせずに終わる。本文をテキストで読み、JSONでなければ状態で判定する。
        const text = await res.text();
        let data = null;
        try { data = JSON.parse(text); } catch (e) { /* 非JSON応答は下で状態から判定 */ }
        return { res, data };
    }).then(({ res, data }) => {
        const stillOpen = finish();
        if (data && data.code === 200) {
            if (stillOpen) bootstrap.Modal.getInstance(document.getElementById('receiptModal')).hide();
            SES.toast.success(SES.i18n.t('my.expense.receipt.attached', '領収書を添付しました'));
            // #1137: 同じ領収書が他の経費でも使われていれば添付時点で注意する（止めはしない）。
            const duplicateCount = data.data && data.data.receiptDuplicateCount;
            if (duplicateCount > 0) {
                SES.toast.warning(SES.i18n.t('my.expense.receipt.duplicateWarning', [duplicateCount],
                    '同じ領収書が他の経費 ' + duplicateCount + ' 件でも使われています'));
            }
            loadExpenses(expensePage.current);
        } else if (res.status === 413 || (data && data.code === 413)) {
            SES.toast.error(SES.i18n.t('my.expense.receipt.tooLarge', 'ファイルは10MB以下にしてください'));
        } else {
            SES.toast.error((data && data.message) || SES.i18n.t('common.error', '処理に失敗しました'));
        }
    }).catch(() => {
        finish();
        SES.toast.error(SES.i18n.t('common.error', '処理に失敗しました'));
    });
}

function submitExpense(id) {
    Swal.fire({
        title: SES.i18n.t('my.expense.submit', '申請'),
        text: SES.i18n.t('my.expense.submit.confirm', 'この経費を承認申請します。よろしいですか？'),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.ok', 'OK'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.api.post('/api/my/expenses/' + encodeURIComponent(id) + '/submit', {})
            .then(() => {
                SES.toast.success(SES.i18n.t('my.expense.submitted', '申請しました'));
                loadExpenses(expensePage.current);
            }).catch(() => { /* SES.apiが共通トーストを表示 */ });
    });
}

function resubmitExpense(id) {
    Swal.fire({
        title: SES.i18n.t('my.expense.resubmit', '再申請'),
        text: SES.i18n.t('my.expense.resubmit.confirm', 'この経費を再申請します。よろしいですか？'),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.ok', 'OK'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.api.post('/api/my/expenses/' + encodeURIComponent(id) + '/resubmit', {})
            .then(() => {
                SES.toast.success(SES.i18n.t('my.expense.resubmitted', '再申請しました'));
                loadExpenses(expensePage.current);
            }).catch(() => { /* SES.apiが共通トーストを表示 */ });
    });
}

function withdrawExpense(id) {
    Swal.fire({
        title: SES.i18n.t('my.expense.withdraw', '取下げ'),
        text: SES.i18n.t('my.expense.withdraw.confirm', 'この経費申請を取り下げますか？'),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.ok', 'OK'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.api.post('/api/my/expenses/' + encodeURIComponent(id) + '/withdraw', {})
            .then(() => {
                SES.toast.success(SES.i18n.t('my.expense.withdraw.done', '取り下げました'));
                loadExpenses(expensePage.current);
            }).catch(() => { /* SES.apiが共通トーストを表示 */ });
    });
}

function deleteExpense(id) {
    Swal.fire({
        title: SES.i18n.t('common.delete', '削除'),
        text: SES.i18n.t('my.expense.delete.confirm', 'この下書きを削除しますか？'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#d33',
        confirmButtonText: SES.i18n.t('common.delete', '削除'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.api.delete('/api/my/expenses/' + encodeURIComponent(id))
            .then(() => {
                SES.toast.success(SES.i18n.t('common.deleted', '削除しました'));
                loadExpenses(expensePage.current);
            }).catch(() => { /* SES.apiが共通トーストを表示 */ });
    });
}
