/**
 * 会計・支払連携モジュール (accounting-integration.js / A1)
 * 4言語 i18n 対応 (ja, en, zh_CN, ko) & DOM XSS 完全サニタイズ
 */
window.AccountingIntegration = (function () {
    function toKebab(str) {
        return str.replace(/([a-z0-9]|(?=[A-Z]))([A-Z])/g, '$1-$2').toLowerCase();
    }

    /**
     * 単一翻訳源 (messages*.properties) から HTML data 属性経由でローカライズ文字列を取得 (R1-P1-11)
     */
    function t(key) {
        let el = $('#i18n-data');
        if (el.length) {
            let val = el.attr('data-' + toKebab(key));
            if (val) return val;
        }
        return key;
    }

    /**
     * XSS対策: 任意文字列をHTMLとして安全にエスケープする (P1-10)。
     */
    function escapeHtml(str) {
        if (str === null || str === undefined) return '';
        return String(str)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#x27;');
    }

    let currentConnId = null;

    /** マッピング登録モーダルで自動入力した内部キー（#1605。手入力・既存値表示では null）。 */
    let autoInternalCode = null;

    /** 一覧から選んで自動入力した外部システムID・名称（#1674。手入力・既存値表示では null）。 */
    let autoExternalId = null;
    let autoExternalCode = null;

    const OBJECT_TYPE_LABELS = {
        CUSTOMER_PARTNER: '顧客取引先',
        BP_PARTNER: 'BP取引先',
        ACCOUNT_SALES: '売上勘定科目',
        ACCOUNT_PURCHASE: '仕入勘定科目',
        ACCOUNT_EXPENSE: '経費勘定科目',
        ACCOUNT_BANK_FEE: '振込手数料の勘定科目（入金消込の差額）',
        TAX_BANK_FEE: '振込手数料の税区分（入金消込の差額）',
        TAX_SALES_10: '売上税区分 (10%)',
        TAX_SALES_8: '売上税区分 (8%)',
        TAX_SALES_0: '売上税区分 (0%)',
        TAX_PURCHASE_10: '仕入税区分 (10%)',
        TAX_PURCHASE_8: '仕入税区分 (軽減8%)',
        TAX_PURCHASE_0: '仕入税区分 (0%)',
        TAX_PURCHASE_10_T80: '仕入税区分 (10%・未登録・控除80%)',
        TAX_PURCHASE_10_T70: '仕入税区分 (10%・未登録・控除70%)',
        TAX_PURCHASE_10_T50: '仕入税区分 (10%・未登録・控除50%)',
        TAX_PURCHASE_10_T30: '仕入税区分 (10%・未登録・控除30%)',
        SECTION: '部門',
        CUSTOMER: '顧客取引先（旧種別）',
        ACCOUNT_OUTSOURCING: '外注費勘定科目',
        TAX_EXPENSE_10: '経費税区分 (10%)',
        COST_CENTER: '原価部門'
    };

    const JOB_STATUS_LABELS = {
        SUCCEEDED: '成功',
        RUNNING: '実行中',
        RETRYABLE: '再試行待ち',
        FAILED: '失敗',
        CANCELLED: '取消済',
        PENDING: '待機中',
        INIT: '開始'
    };

    const JOB_TYPE_LABELS = {
        SALES_INVOICE_SYNC: '売上請求連携',
        INVOICE_EXPORT: '請求書連携',
        SALES_INVOICE_CANCEL: '売上取消連携',
        BP_PURCHASE_SYNC: 'BP仕入連携',
        PURCHASE_DEAL_SYNC: 'BP仕入連携',
        EXPENSE_DEAL_SYNC: '要員経費連携',
        PAYMENT_SYNC: '支払実績同期',
        DEPOSIT_RECONCILE_SYNC: '入金消込の反映'
    };

    const TARGET_TYPE_LABELS = {
        INVOICE: '請求書',
        BP_PAYMENT: 'BP支払',
        EXPENSE: '経費',
        EXPENSE_REQUEST: '経費',
        DEPOSIT: '入金',
        BANK_DEPOSIT: '入金'
    };

    function objectTypeLabel(code) {
        if (!code) return '-';
        return (window.SES && SES.i18n)
            ? SES.i18n.t('accounting.objectType.' + code, OBJECT_TYPE_LABELS[code] || code)
            : (OBJECT_TYPE_LABELS[code] || code);
    }

    /**
     * 内部キーの表示名（#1746）。固定キーは種別の表示名で示し、生コードを出さない。
     * 取引先キー（CUST-/BP-）は同種の行を見分けられるよう番号だけ添える。
     * 利用者が付けた任意コード（部門等）はそのまま出す。
     */
    function internalCodeLabel(objectType, code) {
        if (!code) return '-';
        let partner = String(code).match(/^(CUST|BP)-(.+)$/);
        if (partner) {
            let label = objectTypeLabel(objectType);
            return label === objectType ? code : label + ' #' + partner[2];
        }
        if (FIXED_INTERNAL_CODES[objectType] === code) {
            return (window.SES && SES.i18n)
                ? SES.i18n.t('accounting.internalCode.standard', [objectTypeLabel(objectType)],
                    objectTypeLabel(objectType) + '（標準）')
                : objectTypeLabel(objectType) + '（標準）';
        }
        return code;
    }

    function jobTypeLabel(code) {
        if (!code) return '-';
        return (window.SES && SES.i18n)
            ? SES.i18n.t('accounting.jobType.' + code, JOB_TYPE_LABELS[code] || code)
            : (JOB_TYPE_LABELS[code] || code);
    }

    function jobStatusLabel(code) {
        if (!code) return '-';
        // 一覧・詳細・イベント履歴で同じ表示名にする。翻訳が無い環境では既存の日本語表へ倒す。
        return (window.SES && SES.i18n)
            ? SES.i18n.t('accounting.jobStatus.' + code, JOB_STATUS_LABELS[code] || code)
            : (JOB_STATUS_LABELS[code] || code);
    }

    /** 月次照合の種別コード（SALES/EXPENSE等）を表示名にする。未知のコードはそのまま出す。 */
    function reconcileCategoryLabel(code) {
        if (!code) return '-';
        return (window.SES && SES.i18n)
            ? SES.i18n.t('accounting.reconcileCategory.' + code, code)
            : code;
    }

    /**
     * イベント詳細に保存された「状態遷移: FAILED」のような内部コード入りの文言を、
     * 遷移先の表示名で組み立て直す。それ以外は従来どおり安全メッセージとして翻訳する。
     */
    function localizeJobEventDetail(detail) {
        let matched = detail && String(detail).match(/^(?:状態遷移|Status transition|상태 전이|状态迁移): ([A-Z_]+)$/);
        if (!matched) return localizeJobMessage(detail);
        let label = jobStatusLabel(matched[1]);
        return (window.SES && SES.i18n)
            ? SES.i18n.t('accounting.jobEvent.transition', [label], '状態遷移: ' + label)
            : '状態遷移: ' + label;
    }

    function targetLabel(targetType, targetId) {
        let label = !targetType ? '-'
            : (window.SES && SES.i18n)
                ? SES.i18n.t('accounting.targetType.' + targetType, TARGET_TYPE_LABELS[targetType] || targetType)
                : (TARGET_TYPE_LABELS[targetType] || targetType);
        return targetId != null && targetId !== '' ? (label + ' #' + String(targetId)) : label;
    }

    function formatTimestamp(val) {
        if (!val) return '-';
        return String(val).replace('T', ' ').substring(0, 16);
    }

    function getJobModal() {
        let el = document.getElementById('jobDetailModal');
        return el ? bootstrap.Modal.getOrCreateInstance(el) : null;
    }

    function getMapModal() {
        let el = document.getElementById('mappingModal');
        return el ? bootstrap.Modal.getOrCreateInstance(el) : null;
    }

    function getIgnoreModal() {
        let el = document.getElementById('ignoreModal');
        return el ? bootstrap.Modal.getOrCreateInstance(el) : null;
    }

    /**
     * 送信ガードが参照する内部キーは種別ごとに固定（#1177）。
     * 部門（SECTION）・原価部門（COST_CENTER）等は固定キーが無いため定義しない。
     */
    const FIXED_INTERNAL_CODES = {
        CUSTOMER_PARTNER: 'CUST-', BP_PARTNER: 'BP-',
        ACCOUNT_SALES: 'SALES_DEFAULT', ACCOUNT_PURCHASE: 'PURCHASE_DEFAULT', ACCOUNT_EXPENSE: 'EXPENSE_DEFAULT',
        ACCOUNT_BANK_FEE: 'BANK_FEE_DEFAULT', TAX_BANK_FEE: 'TAX_BANK_FEE',
        TAX_SALES_10: 'TAX_10', TAX_SALES_8: 'TAX_8', TAX_SALES_0: 'TAX_0', TAX_PURCHASE_10: 'TAX_PURCHASE_10',
        TAX_PURCHASE_8: 'TAX_PURCHASE_8',
        TAX_PURCHASE_0: 'TAX_PURCHASE_0',
        TAX_PURCHASE_10_T80: 'TAX_PURCHASE_10_T80',
        TAX_PURCHASE_10_T70: 'TAX_PURCHASE_10_T70',
        TAX_PURCHASE_10_T50: 'TAX_PURCHASE_10_T50',
        TAX_PURCHASE_10_T30: 'TAX_PURCHASE_10_T30'
    };

    /**
     * マッピング登録モーダルの種別切替時に内部キー欄へ入れる値を決める（#1605）。
     * autoFilled は前回この関数が自動入力した値（手入力・既存値の表示では null）。
     * 現在値が自動入力のまま（または空欄）なら切替先の既定値へ差し替え、切替先に
     * 既定値が無ければ空欄にする（前の種別の CUST- 等を残さない）。
     * ユーザーが自分で入力・選択した値は、既定値と同じ文字列でも消さない。
     * @returns {{value: string, autoFilled: (string|null)}} 次の欄の値と自動入力値
     */
    function resolveInternalCodeOnTypeChange(current, autoFilled, objectType) {
        let value = current == null ? '' : String(current).trim();
        let userEdited = value !== '' && value !== autoFilled;
        if (userEdited) {
            return { value: value, autoFilled: null };
        }
        let next = FIXED_INTERNAL_CODES[objectType];
        return next !== undefined
            ? { value: next, autoFilled: next }
            : { value: '', autoFilled: null };
    }

    /**
     * マッピング登録モーダルの種別切替時に外部システムID・名称欄へ入れる値を決める（#1674）。
     * 一覧から選んで自動入力した値（autoFilled と一致）は前の種別の候補なので空欄にし、
     * ユーザーが自分で入力した値・既存マッピングの値は消さない（#1605 と同じ扱い）。
     * @returns {{value: string, autoFilled: (string|null)}} 次の欄の値と自動入力値
     */
    function resolveExternalOnTypeChange(current, autoFilled) {
        let value = current == null ? '' : String(current).trim();
        if (value !== '' && value === autoFilled) {
            return { value: '', autoFilled: null };
        }
        return { value: value, autoFilled: null };
    }

    /** 送信種別ごとのプレビューAPI・送信APIのパス片。 */
    const SEND_KINDS = {
        sales: { preview: 'sales-invoice', sync: 'sales-invoice' },
        purchase: { preview: 'bp-purchase', sync: 'bp-purchase' },
        expense: { preview: 'expense', sync: 'expense' }
    };

    /**
     * 連携ジョブの安全メッセージはmessage key（SafeErrorPolicyのallow-list）で保存される。
     * keyなら翻訳し、固定文言ならそのまま表示する。
     */
    function localizeJobMessage(message) {
        if (!message) return '-';
        return (window.SES && SES.i18n) ? SES.i18n.t(message, message) : message;
    }

    function previewKind() {
        let kind = $('#previewKind').val();
        return SEND_KINDS[kind] ? kind : 'sales';
    }

    function formatYen(value) {
        return '¥' + Number(value || 0).toLocaleString();
    }

    /** 送信プレビューの対象候補。売上は請求書一覧API、BP仕入・要員経費は送信候補API（管理者のみ）。 */
    function loadPreviewTargets() {
        let sel = $('#previewTargetId');
        if (!sel.length) return;
        let kind = previewKind();
        let current = sel.val();
        let placeholder = `<option value="">${escapeHtml(t('selectTarget'))}</option>`;
        let request = kind === 'sales'
            ? { url: '/api/invoices', data: { current: 1, size: 1000 } }
            : { url: '/api/accounting/send-candidates', data: { kind: kind } };
        $.ajax({ url: request.url, type: 'GET', data: request.data }).done(function (res) {
            if (!res || res.code !== 200 || kind !== previewKind()) return;
            let rows = kind === 'sales' ? ((res.data && res.data.records) || []) : (res.data || []);
            let options = rows.map(function (row) {
                let label;
                if (kind === 'sales') {
                    label = (row.invoiceNo || ('#' + row.id)) + (row.billingMonth ? ' / ' + row.billingMonth : '')
                        + (row.status ? ' / ' + row.status : '');
                } else {
                    label = [row.no, row.name, row.date, row.amount != null ? formatYen(row.amount) : null]
                        .filter(function (v) { return v; }).join(' / ');
                }
                return `<option value="${escapeHtml(String(row.id))}">${escapeHtml(label)}</option>`;
            }).join('');
            sel.html(placeholder + options);
            if (current && sel.find(`option[value="${current}"]`).length) sel.val(current);
        });
        // 失敗時の文言はcommon.jsの共通ハンドラが表示する
    }

    // === 接続設定 ===
    function loadConnections() {
        $.ajax({
            url: '/api/accounting/connections',
            type: 'GET'
        }).done(function (res) {
            let list = res.data || [];
            let container = $('#connectionsContainer').empty();
            let select = $('#mappingConnSelect').empty();

            if (list.length === 0) {
                container.html(`<div class="col-12 text-center text-muted py-4">${escapeHtml(t('noConnections'))}</div>`);
                return;
            }

            list.forEach(function (c, idx) {
                select.append(`<option value="${escapeHtml(String(c.id))}">${escapeHtml(c.provider)} (${escapeHtml(c.product)}) - ${escapeHtml(c.companyName || t('disconnected'))}</option>`);
                if (idx === 0) currentConnId = c.id;

                // #1183: freee連携が無効なら接続行が残っていても「接続中」と出さない
                let freeeDisabled = c.providerEnabled === false;
                let statusBadge = freeeDisabled ? `<span class="badge bg-dark">${escapeHtml(t('freeeDisabled'))}</span>` :
                    c.status === 'CONNECTED' ? `<span class="badge bg-success">${escapeHtml(t('connected'))}</span>` :
                    c.status === 'REAUTH_REQUIRED' ? `<span class="badge bg-warning text-dark">${escapeHtml(t('reauth'))}</span>` :
                        `<span class="badge bg-secondary">${escapeHtml(t('disconnected'))}</span>`;

                let cardHtml = `
                <div class="col-md-6">
                    <div class="card shadow-sm border-0 h-100">
                        <div class="card-body">
                            <div class="d-flex justify-content-between align-items-center mb-2">
                                <h6 class="card-title fw-bold mb-0">
                                    <i class="bi bi-link-45deg me-1"></i>${escapeHtml(c.provider.toUpperCase())} (${escapeHtml(c.product)})
                                </h6>
                                ${statusBadge}
                            </div>
                            <div class="small text-muted mb-2">
                                <div>${escapeHtml(t('companyOffice'))}: <strong>${escapeHtml(c.companyName || '-')}</strong> (ID: ${escapeHtml(String(c.externalCompanyId || '-'))})</div>
                                <div>${escapeHtml(t('validUntil'))}: ${escapeHtml(c.expiresAt ? c.expiresAt.replace('T', ' ') : '-')}</div>
                                <div>${escapeHtml(t('lastRefreshed'))}: ${escapeHtml(c.lastRefreshedAt ? c.lastRefreshedAt.replace('T', ' ') : '-')}</div>
                            </div>
                            ${connectionActions(c)}
                        </div>
                    </div>
                </div>`;
                container.append(cardHtml);
            });

            if (currentConnId) {
                loadMappings(currentConnId);
            }
        });
    }

    /** 管理者だけが使える操作（接続・マッピング登録/照合/編集/削除・ジョブ再試行/取消・照合除外・送信）の表示判定（#1668）。
     * 判定要素が無い（権限なし）場合は false に倒し、APIの403と表示を一致させる。 */
    function canManage() {
        return $('#accountingCanManage').length > 0;
    }

    /** 接続カードの操作ボタン。freee接続の認可は給与と同じOAuth callbackを target=accounting で使う。 */
    function connectionActions(c) {
        let html = '';
        let isFreee = String(c.provider || '').toLowerCase() === 'freee';
        let freeeDisabled = c.providerEnabled === false;
        if (isFreee && canManage() && !freeeDisabled) {
            let hasAuthorized = c.status === 'CONNECTED' || c.status === 'REAUTH_REQUIRED';
            let label = hasAuthorized ? t('btnFreeeReconnect') : t('btnFreeeConnect');
            let btnClass = c.status === 'CONNECTED' ? 'btn-outline-primary' : 'btn-primary';
            html += `<a class="btn btn-sm ${btnClass} me-2" href="/integrations/freee/authorize?target=accounting&connectionId=${encodeURIComponent(String(c.id))}">`
                + `<i class="bi bi-box-arrow-up-right me-1"></i>${escapeHtml(label)}</a>`;
        }
        if (c.status === 'CONNECTED' && !freeeDisabled) {
            html += `<button type="button" class="btn btn-sm btn-outline-secondary" data-health-conn-id="${escapeHtml(String(c.id))}">`
                + `<i class="bi bi-activity me-1"></i>${escapeHtml(t('btnConnectionTest'))}</button>`;
        }
        // #1183: 会計接続も画面で解除できる（管理者だけ。無効構成でもローカルtokenを消せる）
        if (isFreee && canManage() && (c.status === 'CONNECTED' || c.status === 'REAUTH_REQUIRED')) {
            html += `<button type="button" class="btn btn-sm btn-outline-danger" data-disconnect-conn-id="${escapeHtml(String(c.id))}">`
                + `<i class="bi bi-x-circle me-1"></i>${escapeHtml(t('btnFreeeDisconnect'))}</button>`;
        }
        return html ? `<div class="d-flex flex-wrap gap-1">${html}</div>` : '';
    }

    function testConnection(connectionId, $btn) {
        $btn.prop('disabled', true);
        $.ajax({
            url: '/api/accounting/connections/' + encodeURIComponent(connectionId) + '/health',
            type: 'GET'
        }).done(function (res) {
            if (res && res.code === 200 && res.data === true) {
                SES.toast.success(t('connectionHealthy'));
            } else {
                SES.toast.error(t('connectionUnhealthy'));
            }
        }).fail(function(err) {
            if (!err || !err.status) {
                SES.toast.error(t('connectionUnhealthy'));
            }
        }).always(function () {
            $btn.prop('disabled', false);
        });
    }

    /** 会計接続の解除（#1183）。確認後にDELETEし、一覧を読み直す。 */
    function disconnectConnection(connectionId, $btn) {
        Swal.fire({
            title: t('freeeDisconnectConfirmTitle'),
            text: t('freeeDisconnectConfirmText'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('btnFreeeDisconnect'),
            cancelButtonText: t('btnCancelLabel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            $btn.prop('disabled', true);
            $.ajax({
                url: '/api/accounting/connections/' + encodeURIComponent(connectionId),
                type: 'DELETE'
            }).done(function (res) {
                if (res && res.code === 200) {
                    SES.toast.success(t('freeeDisconnected'));
                    loadConnections();
                } else {
                    SES.toast.error((res && res.message) || t('freeeDisconnectFailed'));
                    $btn.prop('disabled', false);
                }
            }).fail(function () {
                $btn.prop('disabled', false);
            });
        });
    }

    /** OAuth callbackのredirect（?freee_connected=1 / ?freee_error=<kind>&reason=<message key>）を表示する。 */
    function showOAuthResult() {
        let params = new URLSearchParams(window.location.search);
        if (!params.has('freee_connected') && !params.has('freee_error')) {
            return;
        }
        let tabEl = document.getElementById('connections-tab');
        if (tabEl && window.bootstrap) {
            bootstrap.Tab.getOrCreateInstance(tabEl).show();
        }
        if (params.get('freee_connected') === '1') {
            SES.toast.success(t('freeeConnected'));
        } else {
            let kind = params.get('freee_error');
            let reason = params.get('reason');
            let text;
            if (reason && /^error\.(payroll|accounting)\.[A-Za-z]{1,60}$/.test(reason)) {
                text = SES.i18n.t(reason);
            } else if (kind === 'denied') {
                text = t('freeeDenied');
            } else if (kind === 'state') {
                text = t('freeeState');
            } else {
                text = SES.i18n.t('error.payroll.oauthFailed');
            }
            Swal.fire({ icon: 'error', title: t('freeeConnectFailed'), text: text });
        }
        window.history.replaceState(null, '', window.location.pathname);
    }

    // === マッピング一覧 ===
    function loadMappings(connectionId) {
        if (!connectionId) return;
        let objectType = $('#mappingTypeFilter').val();
        let url = `/api/accounting/mappings?connectionId=${connectionId}` + (objectType ? `&objectType=${objectType}` : '');

        $.ajax({
            url: url,
            type: 'GET'
        }).done(function (res) {
            let list = res.data || [];
            let tbody = $('#mappingsTbody').empty();

            if (list.length === 0) {
                tbody.html(`<tr><td colspan="6" class="text-center text-muted py-4">${escapeHtml(t('noMappings'))}</td></tr>`);
                return;
            }

            list.forEach(function (m) {
                let verifiedBadge = m.verifiedAt ?
                    `<span class="badge bg-success"><i class="bi bi-check2 me-1"></i>${escapeHtml(t('verified'))} (${escapeHtml(m.verifiedAt.substring(0, 10))})</span>` :
                    `<span class="badge bg-danger"><i class="bi bi-x me-1"></i>${escapeHtml(t('unverified'))}</span>`;

                let tr = `
                <tr>
                    <td><span class="badge bg-light text-dark border">${escapeHtml(objectTypeLabel(m.objectType))}</span></td>
                    <td class="fw-bold" title="${escapeHtml(m.internalCode)}">${escapeHtml(internalCodeLabel(m.objectType, m.internalCode))}</td>
                    <td class="font-monospace">${escapeHtml(m.externalId)}</td>
                    <td>${escapeHtml(m.externalCode || '-')}</td>
                    <td>${verifiedBadge}</td>
                    <td><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">${canManage() ? `<button class="btn btn-xs btn-outline-primary btn-verify-mapping" data-id="${m.id}" title="${escapeHtml(t('btnVerify'))}" aria-label="${escapeHtml(t('btnVerify'))}">
                            <i class="bi bi-check-circle" aria-hidden="true"></i>
                        </button>
                        <button class="btn btn-xs btn-outline-secondary btn-edit-mapping" data-id="${m.id}" title="${escapeHtml(t('btnEdit'))}" aria-label="${escapeHtml(t('btnEdit'))}">
                            <i class="bi bi-pencil" aria-hidden="true"></i>
                        </button>` : ''}
                        ${canManage() ? `<button class="btn btn-xs btn-outline-danger btn-delete-mapping" data-id="${m.id}" title="${escapeHtml(t('btnDelete'))}" aria-label="${escapeHtml(t('btnDelete'))}">
                            <i class="bi bi-trash" aria-hidden="true"></i>
                        </button>` : ''}
                    </div></td>
                </tr>`;
                tbody.append(tr);
            });

            $('.btn-verify-mapping').on('click', function () {
                let id = $(this).data('id');
                $.ajax({
                    url: '/api/accounting/mappings/' + id + '/verify',
                    type: 'POST'
                }).done(function () {
                    SES.toast.success(t('mappingVerified'));
                    loadMappings(connectionId);
                }).fail(function () {
                    // 失敗理由はcommon.jsの共通ハンドラがサーバー文言で表示する。
                    // 照合失敗時はサーバー側で未検証へ戻しているため、一覧を再取得して表示を合わせる。
                    loadMappings(connectionId);
                });
            });

            $('.btn-edit-mapping').on('click', function () {
                let id = $(this).data('id');
                let target = list.find(x => x.id === id);
                if (target) {
                    $('#modalMappingId').val(target.id);
                    $('#modalConnId').val(target.connectionId);
                    $('#modalObjectType').val(target.objectType);
                    $('#modalInternalCode').val(target.internalCode);
                    autoInternalCode = null;
                    autoExternalId = null;
                    autoExternalCode = null;
                    $('#modalExternalId').val(target.externalId);
                    $('#modalExternalCode').val(target.externalCode || '');
                    let modal = getMapModal();
                    if (modal) modal.show();
                    loadMappingOptions();
                }
            });

            $('.btn-delete-mapping').on('click', function () {
                let id = $(this).data('id');
                Swal.fire({
                    title: t('deleteMappingConfirmTitle'),
                    text: t('deleteMappingConfirmText'),
                    icon: 'warning',
                    showCancelButton: true,
                    confirmButtonText: t('btnDelete'),
                    cancelButtonText: t('btnCancelLabel')
                }).then(function (result) {
                    if (!result.isConfirmed) return;
                    $.ajax({
                        url: '/api/accounting/mappings/' + id,
                        type: 'DELETE'
                    }).done(function () {
                        SES.toast.success(t('mappingDeleted'));
                        loadMappings(connectionId);
                    });
                });
            });
        });
    }

    let mappingOptionsSeq = 0;

    /**
     * マッピング登録の候補（#1177）。内部キーは顧客・BP会社・固定キー、外部IDはfreeeマスタを
     * 名前で選べるようにする。候補が取れない種別・未接続では選択欄を隠して手入力へ倒す。
     * 種別切替や再表示で前の種別のエラー文言や遅延応答が残らないよう、開始時に既定案内へ戻し
     * 最新の問い合わせ番号（mappingOptionsSeq）の応答だけを反映する（#1613）。
     */
    function loadMappingOptions() {
        let seq = ++mappingOptionsSeq;
        let objectType = $('#modalObjectType').val();
        let connectionId = $('#modalConnId').val() || currentConnId;
        fillMappingOptions($('#modalInternalSelect'), [], null);
        fillMappingOptions($('#modalExternalSelect'), [], null);
        $('#modalExternalHint').text(t('manualEntryHint'));
        if (!canManage() || !objectType) return;
        $.ajax({
            url: '/api/accounting/mappings/internal-options?objectType=' + encodeURIComponent(objectType),
            type: 'GET'
        }).done(function (res) {
            if (seq !== mappingOptionsSeq || objectType !== $('#modalObjectType').val()) return;
            let options = (res && (res.code == null || res.code === 200) && Array.isArray(res.data)) ? res.data : [];
            fillMappingOptions($('#modalInternalSelect'), options, $('#modalInternalCode').val(), objectType);
        });
        if (!connectionId) return;
        $.ajax({
            url: '/api/accounting/mappings/external-options?connectionId=' + encodeURIComponent(connectionId)
                + '&objectType=' + encodeURIComponent(objectType),
            type: 'GET'
        }).done(function (res) {
            if (seq !== mappingOptionsSeq || objectType !== $('#modalObjectType').val()) return;
            let options = (res && (res.code == null || res.code === 200) && Array.isArray(res.data)) ? res.data : [];
            fillMappingOptions($('#modalExternalSelect'), options, $('#modalExternalId').val());
            $('#modalExternalHint').text(options.length === 0 ? t('externalOptionsUnavailable') : t('manualEntryHint'));
        }).fail(function () {
            if (seq !== mappingOptionsSeq || objectType !== $('#modalObjectType').val()) return;
            $('#modalExternalHint').text(t('externalOptionsUnavailable'));
        });
    }

    function fillMappingOptions($select, options, currentValue, objectType) {
        if (!options || options.length === 0) {
            $select.empty().hide();
            return;
        }
        let html = `<option value="">${escapeHtml(t('selectFromList'))}</option>` + options.map(function (o) {
            let label = o.label || o.value;
            if (objectType && label === o.value) label = internalCodeLabel(objectType, o.value);
            return `<option value="${escapeHtml(o.value)}">${escapeHtml(label)}</option>`;
        }).join('');
        $select.html(html).show();
        if (currentValue && $select.find(`option[value="${CSS.escape(currentValue)}"]`).length) {
            $select.val(currentValue);
        }
    }

    // === ジョブ一覧 ===
    function loadJobs(page) {
        page = page || 1;
        let status = $('#jobStatusFilter').val();
        let jobType = $('#jobTypeFilter').val();
        let url = `/api/accounting/jobs?current=${page}&size=20` +
            (status ? `&status=${status}` : '') +
            (jobType ? `&jobType=${jobType}` : '');

        $.ajax({
            url: url,
            type: 'GET'
        }).done(function (res) {
            let pageData = res.data;
            let list = pageData ? pageData.records || [] : [];
            let tbody = $('#jobsTbody').empty();

            if (list.length === 0) {
                tbody.html(`<tr><td colspan="8" class="text-center text-muted py-4">${escapeHtml(t('noJobs'))}</td></tr>`);
                renderJobsPagination(pageData);
                return;
            }

            list.forEach(function (j) {
                let statusBadge = j.status === 'SUCCEEDED' ? `<span class="badge bg-success">${escapeHtml(jobStatusLabel(j.status))}</span>` :
                    j.status === 'RUNNING' ? `<span class="badge bg-info text-dark">${escapeHtml(jobStatusLabel(j.status))}</span>` :
                        j.status === 'RETRYABLE' ? `<span class="badge bg-warning text-dark">${escapeHtml(jobStatusLabel(j.status))}</span>` :
                            j.status === 'FAILED' ? `<span class="badge bg-danger">${escapeHtml(jobStatusLabel(j.status))}</span>` :
                                j.status === 'CANCELLED' ? `<span class="badge bg-secondary">${escapeHtml(jobStatusLabel(j.status))}</span>` :
                                    `<span class="badge bg-primary">${escapeHtml(jobStatusLabel(j.status || 'PENDING'))}</span>`;
                // SESで入金消込を取り消したが、freeeに消込が残っている（可能性がある）反映ジョブ。freeeで手動の取消が必要。
                // 送信中取消で補償取消を登録できずfreeeに取引が残ったジョブも同じ要対応として示す
                if (j.errorCode === 'DEPOSIT_RECONCILE_ACTION_REQUIRED'
                        || j.errorCode === 'COMPENSATION_CANCEL_NOT_QUEUED') {
                    statusBadge += ` <span class="badge bg-warning text-dark">${escapeHtml(t('actionRequired'))}</span>`;
                }

                let actionBtns = `<button class="btn btn-sm btn-outline-secondary text-nowrap btn-job-detail" data-id="${j.id}" title="${escapeHtml(t('btnDetail'))}" aria-label="${escapeHtml(t('btnDetail'))}"><i class="bi bi-info-circle me-1" aria-hidden="true"></i>${escapeHtml(t('btnDetail'))}</button>`;
                if (canManage() && (j.status === 'RETRYABLE' || j.status === 'FAILED')) {
                    actionBtns += `<button class="btn btn-sm btn-outline-warning text-nowrap btn-job-retry" data-id="${j.id}" title="${escapeHtml(t('btnRetry'))}" aria-label="${escapeHtml(t('btnRetry'))}"><i class="bi bi-arrow-repeat me-1" aria-hidden="true"></i>${escapeHtml(t('btnRetry'))}</button>`;
                }
                // 送信済みfreee取引への操作（管理者のみ）。取消対象の妥当性（最新の送信か）はサーバーで確認する
                if (canManage() && j.status === 'SUCCEEDED' && j.externalId) {
                    if (j.jobType === 'SALES_INVOICE_SYNC') {
                        actionBtns += `<button class="btn btn-sm btn-outline-danger text-nowrap btn-cancel-deal" data-id="${j.id}" data-deal-id="${escapeHtml(j.externalId)}" title="${escapeHtml(t('btnCancelDeal'))}" aria-label="${escapeHtml(t('btnCancelDeal'))}"><i class="bi bi-trash3 me-1" aria-hidden="true"></i>${escapeHtml(t('btnCancelDealShort'))}</button>`;
                    } else if (j.jobType === 'BP_PURCHASE_SYNC' || j.jobType === 'PURCHASE_DEAL_SYNC') {
                        actionBtns += `<button class="btn btn-sm btn-outline-success text-nowrap btn-payment-sync" data-target-id="${j.targetId}" title="${escapeHtml(t('btnPaymentSync'))}" aria-label="${escapeHtml(t('btnPaymentSync'))}"><i class="bi bi-cash-coin me-1" aria-hidden="true"></i>${escapeHtml(t('btnPaymentSyncShort'))}</button>`;
                    }
                }
                // FAILEDの送信ジョブ（取引作成系）も取消せる。取消すとマッピング等を直して再送信できる（送付済み請求書の金額等は編集できない）（再送信時にfreeeの既存取引を確認する）。
                // 入金消込の反映ジョブも、freeeで既に消込済み等で失敗したものは取消せる（再試行しても結果は変わらない）
                let cancellableFailed = j.status === 'FAILED'
                    && (j.jobType === 'SALES_INVOICE_SYNC' || j.jobType === 'BP_PURCHASE_SYNC' || j.jobType === 'EXPENSE_DEAL_SYNC'
                        || j.jobType === 'DEPOSIT_RECONCILE_SYNC');
                if (canManage() && (j.status === 'PENDING' || j.status === 'RETRYABLE' || j.status === 'RUNNING' || cancellableFailed)) {
                    actionBtns += `<button class="btn btn-sm btn-outline-danger text-nowrap btn-job-cancel" data-id="${j.id}" title="${escapeHtml(t('btnCancel'))}" aria-label="${escapeHtml(t('btnCancel'))}"><i class="bi bi-x-circle me-1" aria-hidden="true"></i>${escapeHtml(t('btnCancel'))}</button>`;
                }

                let tr = `
                <tr>
                    <td class="font-monospace text-muted text-nowrap">#${j.id}</td>
                    <td class="text-nowrap"><span class="badge bg-body-secondary text-body border fw-normal">${escapeHtml(jobTypeLabel(j.jobType))}</span></td>
                    <td class="text-nowrap">${escapeHtml(targetLabel(j.targetType, j.targetId))}</td>
                    <td class="text-nowrap">${statusBadge}</td>
                    <td class="text-end tabular-nums text-nowrap">${j.attemptCount || 0}</td>
                    <td class="font-monospace small text-nowrap">${escapeHtml(j.externalId || '-')}</td>
                    <td class="small text-muted text-nowrap">${escapeHtml(formatTimestamp(j.createdAt))}</td>
                    <td class="text-end text-nowrap"><div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1">${actionBtns}</div></td>
                </tr>`;
                tbody.append(tr);
            });

            renderJobsPagination(pageData);

            $('.btn-job-detail').on('click', function () {
                let id = $(this).data('id');
                showJobDetail(id);
            });

            $('.btn-cancel-deal').on('click', function () {
                cancelSyncedDeal($(this).data('id'), String($(this).attr('data-deal-id')), page);
            });

            $('.btn-payment-sync').on('click', function () {
                syncBpPayment($(this).data('target-id'), page);
            });

            $('.btn-job-retry').on('click', function () {
                let id = $(this).data('id');
                $.ajax({
                    url: '/api/accounting/jobs/' + id + '/retry',
                    type: 'POST'
                }).done(function () {
                    SES.toast.success(t('retryRequested'));
                    loadJobs(page);
                });
            });

            $('.btn-job-cancel').on('click', function () {
                let id = $(this).data('id');
                // 誤操作で連携ジョブを取り消さないよう確認してから実行する（#605）
                Swal.fire({
                    title: t('cancelJobConfirmTitle'),
                    text: t('cancelJobConfirmText'),
                    icon: 'warning',
                    showCancelButton: true,
                    confirmButtonText: t('btnCancel'),
                    cancelButtonText: t('btnCancelLabel')
                }).then(function (result) {
                    if (!result.isConfirmed) return;
                    $.ajax({
                        url: '/api/accounting/jobs/' + id + '/cancel?reason=REASON_CLIENT_CANCEL',
                        type: 'POST'
                    }).done(function () {
                        SES.toast.success(t('cancelRequested'));
                        loadJobs(page);
                    });
                });
            });
        });
    }

    function renderJobsPagination(p) {
        if (!p || p.pages <= 1) {
            $('#jobsPagination').empty();
            return;
        }
        let total = p.total || 0;
        let current = p.current || 1;
        let pages = p.pages || 1;

        let html = `
            <span class="small text-muted">${current} / ${pages} (${total})</span>
            <div>
                <button class="btn btn-xs btn-outline-secondary me-1" ${current <= 1 ? 'disabled' : ''} id="btnPrevJobs">&laquo;</button>
                <button class="btn btn-xs btn-outline-secondary" ${current >= pages ? 'disabled' : ''} id="btnNextJobs">&raquo;</button>
            </div>
        `;
        $('#jobsPagination').html(html);

        $('#btnPrevJobs').on('click', function () { loadJobs(current - 1); });
        $('#btnNextJobs').on('click', function () { loadJobs(current + 1); });
    }

    function showJobDetail(jobId) {
        $.ajax({
            url: '/api/accounting/jobs/' + jobId,
            type: 'GET'
        }).done(function (res) {
            let data = res.data;
            if (!data) return;

            let j = data.job;
            let events = data.events || [];

            let html = `
                <div class="row g-2 small mb-3">
                    <div class="col-md-6"><strong>ID:</strong> #${j.id}</div>
                    <div class="col-md-6"><strong>${escapeHtml(t('status'))}:</strong> ${escapeHtml(jobStatusLabel(j.status))}</div>
                    <div class="col-md-6"><strong>${escapeHtml(t('jobType'))}:</strong> ${escapeHtml(jobTypeLabel(j.jobType))}</div>
                    <div class="col-md-6"><strong>${escapeHtml(t('target'))}:</strong> ${escapeHtml(targetLabel(j.targetType, j.targetId))}</div>
                    <div class="col-md-6"><strong>${escapeHtml(t('externalId'))}:</strong> ${escapeHtml(j.externalId || '-')}</div>
                    <div class="col-md-6"><strong>${escapeHtml(t('attemptCount'))}:</strong> ${j.attemptCount || 0}</div>
                    <div class="col-md-12"><strong>${escapeHtml(t('errorCode'))}:</strong> <span class="text-danger">${escapeHtml(j.errorCode || '-')}</span></div>
                    <div class="col-md-12"><strong>${escapeHtml(t('safeMessage'))}:</strong> <span class="text-danger">${escapeHtml(localizeJobMessage(j.errorMessageSafe))}</span></div>
                </div>
            `;
            // #1713: 失敗・再試行待ち・取消でも外部IDがある場合は、freeeに取引が残っていることを示す。
            // 入金消込の反映は外部IDが消込対象の取引そのもので、取引が残ること自体は異常ではないため除く。
            if (j.externalId && j.jobType !== 'DEPOSIT_RECONCILE_SYNC'
                    && (j.status === 'FAILED' || j.status === 'RETRYABLE' || j.status === 'CANCELLED')) {
                html += `<div class="alert alert-warning py-2 small" role="alert">${escapeHtml(t('dealRemainsInFreee'))}</div>`;
            }
            $('#jobDetailInfo').html(html);

            let eventTbody = $('#jobEventsTbody').empty();
            if (events.length === 0) {
                eventTbody.html('<tr><td colspan="3" class="text-center text-muted">' + escapeHtml(t('noJobEvents')) + '</td></tr>');
            } else {
                events.forEach(function (e) {
                    let tr = `
                    <tr>
                        <td class="small text-muted">${escapeHtml(e.occurredAt ? String(e.occurredAt).replace('T', ' ') : '-')}</td>
                        <td><span class="badge bg-light text-dark border">${escapeHtml(jobStatusLabel(e.fromStatus || 'INIT'))} &rarr; ${escapeHtml(jobStatusLabel(e.toStatus))}</span></td>
                        <td class="small">${escapeHtml(localizeJobEventDetail(e.safeDetail))}</td>
                    </tr>`;
                    eventTbody.append(tr);
                });
            }

            let modal = getJobModal();
            if (modal) modal.show();
        });
    }

    /** 種別ごとの標準DTOを、見出し・項目・明細行へ揃える。 */
    function previewSummary(kind, p) {
        if (kind === 'purchase') {
            return {
                title: 'BP-PAY-' + (p.bpPaymentId || ''),
                fields: [
                    [t('partnerName'), p.bpCompanyName],
                    [t('internalCode'), p.bpCompanyCode],
                    [t('partnerId'), p.partnerExternalId || '-'],
                    [t('issueDate'), p.issueDate || '-'],
                    [t('dueDate'), p.dueDate || '-'],
                    // 税抜・消費税・税込を並べ、原価の税込入力等を人が確かめられるようにする（#1565）
                    [t('subtotal'), formatYen(p.taxExclusiveAmount)],
                    [t('taxAmount'), formatYen(p.taxAmount)],
                    [t('total'), formatYen(p.amount), true]
                ],
                lines: [{ description: p.remarks, amount: p.amount, account: p.accountItemCode, tax: p.taxCode }]
            };
        }
        if (kind === 'expense') {
            return {
                title: p.expenseNo || ('EX-' + (p.expenseId || '')),
                fields: [
                    [t('category'), p.category || '-'],
                    [t('partnerId'), t('partnerNone')],
                    [t('issueDate'), p.expenseDate || '-'],
                    [t('total'), formatYen(p.amount), true]
                ],
                lines: [{ description: p.description || p.category, amount: p.amount, account: p.accountItemCode, tax: p.taxCode }]
            };
        }
        return {
            title: p.invoiceNo || ('#' + (p.invoiceId || '')),
            fields: [
                [t('customerName'), p.customerName],
                [t('customerCode'), p.customerCode],
                [t('partnerId'), p.partnerExternalId || '-'],
                [t('issueDate'), p.issueDate || '-'],
                [t('dueDate'), p.dueDate || '-'],
                [t('subtotal'), formatYen(p.subtotal)],
                [t('total'), formatYen(p.total), true]
            ],
            lines: (p.details || []).map(function (d) {
                return { description: d.description, amount: d.amount, account: d.accountItemCode, tax: d.taxCode };
            })
        };
    }

    function checkBadge(status) {
        if (status === 'OK') return `<span class="badge bg-success">${escapeHtml(t('checkOk'))}</span>`;
        if (status === 'UNVERIFIED') return `<span class="badge bg-warning text-dark">${escapeHtml(t('checkUnverified'))}</span>`;
        return `<span class="badge bg-danger">${escapeHtml(t('checkMissing'))}</span>`;
    }

    /**
     * 送信プレビューを描画する。dto は AccountingSendPreviewDto（payload / mappingChecks / connectionReady / sendable）。
     * 送信ボタンは管理者のみ。必要マッピングが揃わない・未接続のときは押せない（送信時のサーバーガードと同じ条件）。
     */
    function renderPreview(dto, kind, targetId) {
        let container = $('#previewResultContainer').empty();
        if (!dto || !dto.payload) {
            container.hide();
            return;
        }
        kind = SEND_KINDS[kind] ? kind : 'sales';
        let summary = previewSummary(kind, dto.payload);
        summary.fields.push([t('legalEntity'), dto.legalEntityId != null ? String(dto.legalEntityId) : t('legalEntityUnset')]);

        let fieldsHtml = summary.fields.map(function (f) {
            let value = f[2]
                ? `<span class="fs-6 fw-bold text-primary">${escapeHtml(f[1])}</span>`
                : escapeHtml(f[1] == null || f[1] === '' ? '-' : f[1]);
            return `<div class="col-md-4"><strong>${escapeHtml(f[0])}:</strong> ${value}</div>`;
        }).join('');

        let linesHtml = summary.lines.map(function (d) {
            return `<tr>
                <td>${escapeHtml(d.description || '-')}</td>
                <td class="text-end tabular-nums font-monospace">${escapeHtml(formatYen(d.amount))}</td>
                <td class="font-monospace">${escapeHtml(d.account || '-')}</td>
                <td class="font-monospace">${escapeHtml(d.tax || '-')}</td>
            </tr>`;
        }).join('');

        let checksHtml = (dto.mappingChecks || []).map(function (c) {
            return `<tr>
                <td class="font-monospace">${escapeHtml(objectTypeLabel(c.objectType))}</td>
                <td title="${escapeHtml(c.internalCode || '')}">${escapeHtml(internalCodeLabel(c.objectType, c.internalCode))}</td>
                <td class="font-monospace">${escapeHtml(c.externalId || '-')}</td>
                <td>${checkBadge(c.status)}</td>
            </tr>`;
        }).join('');

        // 送信できない理由はすべて並べる（1つ直しても次の理由で止まる、を避ける）
        let blockers = [];
        if (!dto.connectionReady) blockers.push(t('previewNotConnected'));
        if (dto.legalEntityStatus === 'MISSING') blockers.push(t('legalEntityMissing'));
        if (dto.legalEntityStatus === 'MISMATCH') blockers.push(t('legalEntityMismatch'));
        if ((dto.mappingChecks || []).some(function (c) { return c.status !== 'OK'; })) blockers.push(t('previewBlocked'));
        // レコード状態による送信不可（未送付の請求書等）。サーバーの送信ガードと同じ理由をプレビューで示す（#647）
        (dto.blockerMessageKeys || []).forEach(function (key) { blockers.push(localizeJobMessage(key)); });
        let alertHtml = blockers.map(function (msg) {
            return `<div class="alert alert-warning small py-2 mb-2">${escapeHtml(msg)}</div>`;
        }).join('');

        let sendHtml = canManage()
            ? `<button type="button" id="btnSendToFreee" class="btn btn-sm btn-success"
                       data-kind="${escapeHtml(kind)}" data-target-id="${escapeHtml(String(targetId))}"
                       ${dto.sendable ? '' : 'disabled'}>
                   <i class="bi bi-cloud-upload me-1"></i>${escapeHtml(t('btnSendToFreee'))}
               </button>`
            : '';

        container.html(`
            <div class="card shadow-sm border-0">
                <div class="card-header bg-white fw-bold d-flex flex-wrap justify-content-between align-items-center gap-2">
                    <span><i class="bi bi-file-earmark-text me-1"></i>${escapeHtml(t('previewHeader'))}: ${escapeHtml(summary.title)}</span>
                    ${sendHtml}
                </div>
                <div class="card-body">
                    ${alertHtml}
                    <div class="row g-2 small mb-3">${fieldsHtml}</div>
                    <div class="table-responsive mb-3">
                        <table class="table table-sm table-bordered mb-0">
                            <thead class="table-light">
                                <tr>
                                    <th>${escapeHtml(t('description'))}</th>
                                    <th class="text-end tabular-nums">${escapeHtml(t('amount'))}</th>
                                    <th>${escapeHtml(t('accountCode'))}</th>
                                    <th>${escapeHtml(t('taxCode'))}</th>
                                </tr>
                            </thead>
                            <tbody>${linesHtml}</tbody>
                        </table>
                    </div>
                    <div class="small fw-bold mb-1">${escapeHtml(t('mappingChecks'))}</div>
                    <div class="table-responsive">
                        <table class="table table-sm table-bordered mb-0">
                            <thead class="table-light">
                                <tr>
                                    <th>${escapeHtml(t('objectType'))}</th>
                                    <th>${escapeHtml(t('internalCode'))}</th>
                                    <th>${escapeHtml(t('externalIdLabel'))}</th>
                                    <th>${escapeHtml(t('status'))}</th>
                                </tr>
                            </thead>
                            <tbody>${checksHtml}</tbody>
                        </table>
                    </div>
                </div>
            </div>
        `).show();
    }

    /** 取消理由（機械可読コード。サーバー側の allow-list と同じ）と表示用i18nキー。 */
    const CANCEL_REASONS = {
        REASON_AMOUNT_CORRECTION: 'cancelReasonAmountCorrection',
        REASON_CLIENT_CANCEL: 'cancelReasonClientCancel',
        REASON_DUPLICATE: 'cancelReasonDuplicate',
        REASON_DISPUTE: 'cancelReasonDispute',
        REASON_OTHER: 'cancelReasonOther'
    };

    /** freee売上取引の取消（理由を選んで取消ジョブを登録する。freeeからの削除はWorkerが行う）。 */
    function cancelSyncedDeal(jobId, dealId, page) {
        let options = {};
        Object.keys(CANCEL_REASONS).forEach(function (code) { options[code] = t(CANCEL_REASONS[code]); });
        Swal.fire({
            title: t('cancelDealConfirmTitle'),
            text: t('cancelDealConfirmText') + ' (dealId: ' + dealId + ')',
            icon: 'warning',
            input: 'select',
            inputOptions: options,
            inputValue: 'REASON_AMOUNT_CORRECTION',
            showCancelButton: true,
            confirmButtonText: t('btnCancelDeal'),
            cancelButtonText: t('btnCancelLabel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            $.ajax({
                url: '/api/accounting/jobs/' + encodeURIComponent(jobId) + '/cancel-deal?reason=' + encodeURIComponent(result.value),
                type: 'POST'
            }).done(function (res) {
                if (res && res.code === 200) {
                    SES.toast.success(t('cancelDealQueued'));
                    loadJobs(page);
                } else if (res && res.message) {
                    SES.toast.error(res.message);
                }
            });
            // HTTPエラー時の文言はcommon.jsの共通ハンドラが表示する
        });
    }

    /** BP支払の支払実績同期（freeeで決済済みの仕入取引の支払額・支払日をSESへ反映するジョブを登録する）。 */
    function syncBpPayment(bpPaymentId, page) {
        Swal.fire({
            title: t('paymentSyncConfirmTitle'),
            text: t('paymentSyncConfirmText'),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: t('btnPaymentSync'),
            cancelButtonText: t('btnCancelLabel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            $.ajax({
                url: '/api/accounting/sync/payment/' + encodeURIComponent(bpPaymentId),
                type: 'POST'
            }).done(function (res) {
                if (res && res.code === 200) {
                    SES.toast.success(t('paymentSyncQueued'));
                    loadJobs(page);
                } else if (res && res.message) {
                    SES.toast.error(res.message);
                }
            });
        });
    }

    /** 送信ジョブを登録する（実際のfreee送信はWorkerが非同期に行う）。 */
    function sendToFreee(kind, targetId, $btn) {
        if (!SEND_KINDS[kind] || !targetId) return;
        Swal.fire({
            title: t('sendConfirmTitle'),
            text: t('sendConfirmText'),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: t('btnSendToFreee'),
            cancelButtonText: t('btnCancelLabel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            $btn.prop('disabled', true);
            $.ajax({
                url: '/api/accounting/sync/' + SEND_KINDS[kind].sync + '/' + encodeURIComponent(targetId),
                type: 'POST'
            }).done(function (res) {
                if (res && res.code === 200) {
                    SES.toast.success(t('sendQueued'));
                    loadJobs(1);
                } else {
                    $btn.prop('disabled', false);
                }
            }).fail(function () {
                // 失敗理由（ステータス不適格・月次締め・マッピング未照合など）は共通ハンドラが表示する
                $btn.prop('disabled', false);
            });
        });
    }

    /** 照合差異理由はサーバーが返す表示名キーで翻訳する。キーが無い旧応答は原文を出す。 */
    function reconcileReasonLabel(item) {
        if (item.discrepancyReasonKey && window.SES && SES.i18n) {
            return SES.i18n.t(item.discrepancyReasonKey, item.discrepancyReasonArgs || [],
                item.discrepancyReason || '-');
        }
        return item.discrepancyReason || item.ignoreReason || '-';
    }
    function reconcilePartnerLabel(item) {
        if (item.partnerNameKey && window.SES && SES.i18n) {
            return SES.i18n.t(item.partnerNameKey, item.partnerNameArgs || [], item.partnerName || '-');
        }
        return item.partnerName || '-';
    }

    // === 月次照合 ===
    // 月を変えて続けて実行すると応答順が入れ替わり、別の月の結果が選んだ月の見出しで出る（#1176）。
    // 最後に始めた問い合わせの応答だけを描画し、古い応答は捨てる。
    let reconciliationSeq = 0;
    function loadReconciliation() {
        let month = $('#reconciliationMonth').val();
        if (!month) return;
        let seq = ++reconciliationSeq;

        $.ajax({
            url: '/api/accounting/reconciliation?month=' + encodeURIComponent(month),
            type: 'GET'
        }).done(function (res) {
            if (seq !== reconciliationSeq || month !== $('#reconciliationMonth').val()) return;
            let data = res.data;
            if (!data) return;

            let resultMonth = data.month || month;
            let heading = (window.SES && SES.i18n)
                ? SES.i18n.t('accounting.reconcile.resultMonth', [resultMonth], resultMonth)
                : resultMonth;
            $('#reconcileResultMonth').text(heading).show();

            $('#reconcileSummaryCards').show();
            $('#reconcileTableCard').show();

            $('#summaryMatchedCount').text(data.matchedCount);
            $('#summaryInternalOnlyCount').text(data.internalOnlyCount);
            $('#summaryExternalOnlyCount').text(data.externalOnlyCount);
            $('#summaryMismatchCount').text(data.amountMismatchCount);
            $('#summaryIgnoredCount').text(data.ignoredCount);

            if (data.reconciliationSkipped) {
                // #650: freeeを使わない構成。差異0件・締可と誤読させず「対象外」と出す。
                $('#summaryClosingBadge').html(`<span class="badge bg-secondary fs-6">${escapeHtml(t('reconcileSkipped'))}</span>`);
                $('#reconcileTbody').html(`<tr><td colspan="8" class="text-center text-muted py-4">${escapeHtml(t('reconcileSkippedMsg'))}</td></tr>`);
                return;
            }
            // scope限定の照合は全社の締め可否を断言できないため、締可は出さない（#638）
            if (data.readyForClosing && !data.scopeLimited) {
                $('#summaryClosingBadge').html(`<span class="badge bg-success fs-6">${escapeHtml(t('ready'))}</span>`);
            } else {
                $('#summaryClosingBadge').html(`<span class="badge bg-danger fs-6">${escapeHtml(t('notReady'))}</span>`);
            }

            let tbody = $('#reconcileTbody').empty();
            let items = data.items || [];

            if (items.length === 0) {
                tbody.html(`<tr><td colspan="8" class="text-center text-muted py-4">${escapeHtml(t('noReconcile'))}</td></tr>`);
                return;
            }

            items.forEach(function (it) {
                let statusBadge = it.status === 'MATCHED' ? `<span class="badge bg-success">${escapeHtml(t('matched'))}</span>` :
                    it.status === 'INTERNAL_ONLY' ? `<span class="badge bg-warning text-dark">${escapeHtml(t('internalOnly'))}</span>` :
                        it.status === 'EXTERNAL_ONLY' ? `<span class="badge bg-secondary">${escapeHtml(t('externalOnly'))}</span>` :
                            it.status === 'AMOUNT_MISMATCH' ? `<span class="badge bg-danger">${escapeHtml(t('mismatch'))}</span>` :
                                `<span class="badge bg-light text-dark border">${escapeHtml(t('ignored'))}</span>`;

                let actionBtn = '';
                if (canManage() && it.status !== 'MATCHED' && it.status !== 'IGNORED') {
                    actionBtn = `<button class="btn btn-xs btn-outline-secondary btn-ignore-item"` +
                        ` data-month="${escapeHtml(month)}"` +
                        ` data-category="${escapeHtml(it.category)}"` +
                        ` data-ext-deal-id="${escapeHtml(it.externalDealId || '')}"` +
                        ` data-internal-id="${escapeHtml(String(it.internalId || ''))}"` +
                        ` data-label="${escapeHtml(it.internalNo || it.partnerName || it.externalDealId || '')}">` +
                        `${escapeHtml(t('btnIgnore'))}</button>`;
                }

                let tr = `
                <tr>
                    <td><span class="badge bg-light text-dark border">${escapeHtml(reconcileCategoryLabel(it.category))}</span></td>
                    <td><strong>${escapeHtml(it.internalNo || '-')}</strong><br><span class="small text-muted">${escapeHtml(reconcilePartnerLabel(it))}</span></td>
                    <td class="text-end tabular-nums text-nowrap">${it.internalAmount != null ? '&yen;' + escapeHtml(Number(it.internalAmount).toLocaleString()) : '-'}</td>
                    <td><code>${escapeHtml(it.externalDealId || '-')}</code><br><span class="small text-muted">${escapeHtml(it.externalRefNo || '-')}</span></td>
                    <td class="text-end tabular-nums text-nowrap">${it.externalAmount != null ? '&yen;' + escapeHtml(Number(it.externalAmount).toLocaleString()) : '-'}${it.externalSettled != null ? '<br><span class="small text-muted">' + escapeHtml((window.SES && SES.i18n) ? SES.i18n.t(it.externalSettled ? 'accounting.reconcile.settled' : 'accounting.reconcile.unsettled', it.externalSettled ? '決済済' : '未決済') : (it.externalSettled ? '決済済' : '未決済')) + '</span>' : ''}</td>
                    <td>${statusBadge}</td>
                    <td class="small text-danger">${escapeHtml(reconcileReasonLabel(it))}</td>
                    <td>${actionBtn}</td>
                </tr>`;
                tbody.append(tr);
            });

            $('.btn-ignore-item').on('click', function () {
                let month = $(this).data('month');
                let cat = $(this).data('category');
                let extId = $(this).data('ext-deal-id');
                let intId = $(this).data('internal-id');
                let label = $(this).data('label');

                $('#ignoreMonth').val(month);
                $('#ignoreCategory').val(cat);
                $('#ignoreExternalDealId').val(extId);
                $('#ignoreInternalId').val(intId);
                $('#ignoreTargetLabel').val(label);
                $('#ignoreReasonInput').val('');

                let modal = getIgnoreModal();
                if (modal) modal.show();
            });
        });
    }

    function init() {
        // JST (Asia/Tokyo) 基準の年月初期設定
        let nowJst = new Date(new Date().toLocaleString('en-US', { timeZone: 'Asia/Tokyo' }));
        let y = nowJst.getFullYear();
        let m = String(nowJst.getMonth() + 1).padStart(2, '0');
        $('#reconciliationMonth').val(`${y}-${m}`);

        // 初期ロード
        loadConnections();
        loadJobs(1);
        loadPreviewTargets();
        showOAuthResult();

        $('#previewKind').on('change', function () {
            $('#previewResultContainer').empty().hide();
            $('#previewTargetId').val('');
            loadPreviewTargets();
        });

        $('#previewResultContainer').on('click', '#btnSendToFreee', function () {
            let $btn = $(this);
            sendToFreee($btn.attr('data-kind'), $btn.attr('data-target-id'), $btn);
        });

        $('#connectionsContainer').on('click', 'button[data-health-conn-id]', function () {
            testConnection($(this).attr('data-health-conn-id'), $(this));
        });

        $('#connectionsContainer').on('click', 'button[data-disconnect-conn-id]', function () {
            disconnectConnection($(this).attr('data-disconnect-conn-id'), $(this));
        });

        // タブ切り替え時の自動ロード
        $('button[data-bs-toggle="tab"]').on('shown.bs.tab', function (e) {
            let target = $(e.target).attr('data-bs-target');
            if (target === '#mappings-panel') {
                let connId = currentConnId || $('#mappingConnSelect').val();
                if (connId) loadMappings(connId);
            } else if (target === '#connections-panel') {
                loadConnections();
            } else if (target === '#preview-panel') {
                loadPreviewTargets();
            } else if (target === '#reconciliation-panel') {
                loadReconciliation();
            }
        });

        // イベントバインド
        $('#searchForm').on('submit', function (e) { e.preventDefault(); loadJobs(1); });
        $('#btnRefreshJobs').on('click', function () { loadJobs(1); });

        $('#btnSearchMappings').on('click', function () {
            currentConnId = $('#mappingConnSelect').val();
            loadMappings(currentConnId);
        });

        $('#btnNewMapping').on('click', function () {
            if (!currentConnId) {
                SES.toast.warning(t('selectConn'));
                return;
            }
            $('#mappingForm')[0].reset();
            autoInternalCode = null;
            autoExternalId = null;
            autoExternalCode = null;
            $('#modalConnId').val(currentConnId);
            $('#modalObjectType').trigger('change');
            let modal = getMapModal();
            if (modal) modal.show();
            // 候補の取得は上の trigger('change') 側で行う
        });

        // 種別切替では自動入力した既定値だけを差し替える。切替先に既定値が無い種別
        // （部門等）では前の既定値を空欄にし、手入力値は残す（#1605）。
        // 一覧から選んだ外部システムID・名称も前の種別の候補なので同じく消す（#1674）。
        $('#modalObjectType').on('change', function () {
            let $code = $('#modalInternalCode');
            let resolved = resolveInternalCodeOnTypeChange($code.val(), autoInternalCode, $(this).val());
            $code.val(resolved.value);
            autoInternalCode = resolved.autoFilled;
            let extId = resolveExternalOnTypeChange($('#modalExternalId').val(), autoExternalId);
            $('#modalExternalId').val(extId.value);
            autoExternalId = extId.autoFilled;
            let extCode = resolveExternalOnTypeChange($('#modalExternalCode').val(), autoExternalCode);
            $('#modalExternalCode').val(extCode.value);
            autoExternalCode = extCode.autoFilled;
            loadMappingOptions();
        });

        // 手で書き換えたら自動入力ではなくなる（既定値と同じ文字列でも消さない）。
        $('#modalInternalCode').on('input', function () {
            if ($(this).val().trim() !== autoInternalCode) autoInternalCode = null;
        });

        $('#modalInternalSelect').on('change', function () {
            if ($(this).val()) {
                $('#modalInternalCode').val($(this).val());
                autoInternalCode = null;
            }
        });

        // 手で書き換えたら自動入力ではなくなる（候補と同じ文字列でも消さない）。
        $('#modalExternalId').on('input', function () {
            if ($(this).val().trim() !== autoExternalId) autoExternalId = null;
        });
        $('#modalExternalCode').on('input', function () {
            if ($(this).val().trim() !== autoExternalCode) autoExternalCode = null;
        });

        $('#modalExternalSelect').on('change', function () {
            let value = $(this).val();
            if (!value) return;
            $('#modalExternalId').val(value);
            autoExternalId = value;
            // 名称（"名前 (ID)" の名前部分）を外部コードへ入れる
            let label = $(this).find('option:selected').text();
            let suffix = ' (' + value + ')';
            if (label.endsWith(suffix)) {
                let name = label.substring(0, label.length - suffix.length);
                $('#modalExternalCode').val(name);
                autoExternalCode = name;
            }
        });

        $('#btnSaveMapping').on('click', function () {
            let payload = {
                connectionId: parseInt($('#modalConnId').val()),
                objectType: $('#modalObjectType').val(),
                internalCode: $('#modalInternalCode').val().trim(),
                externalId: $('#modalExternalId').val().trim(),
                externalCode: $('#modalExternalCode').val().trim()
            };
            if (!payload.objectType) {
                SES.toast.warning(t('objectTypeRequired'));
                return;
            }
            if (!payload.internalCode || !payload.externalId) {
                SES.toast.warning(t('keyAndIdRequired'));
                return;
            }
            $.ajax({
                url: '/api/accounting/mappings',
                type: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(payload)
            }).done(function (res) {
                // 一部のエラーはHTTP 200 + code!=200 で返るため、codeで判定する
                if (!res || res.code !== 200) {
                    SES.toast.error((res && res.message) || t('loadError'));
                    return;
                }
                // 保存だけでは照合済みにならない。未検証であることを明示する（#1177）
                SES.toast.warning(t('mappingSavedUnverified'));
                let modal = getMapModal();
                if (modal) modal.hide();
                loadMappings(currentConnId);
            }).fail(function (xhr) {
                // 通信失敗等で共通ハンドラが文言を出せない場合も、保存失敗を黙らせない。
                SES.toast.error((xhr.responseJSON && xhr.responseJSON.message) || t('loadError'));
            });
        });

        $('#btnRunPreview').on('click', function () {
            let kind = previewKind();
            let targetId = $('#previewTargetId').val();
            if (!targetId) {
                SES.toast.warning(t('selectTarget'));
                return;
            }
            $.ajax({
                url: '/api/accounting/preview/' + SEND_KINDS[kind].preview + '/' + encodeURIComponent(targetId),
                type: 'GET'
            }).done(function (res) {
                if (!res || res.code !== 200) {
                    $('#previewResultContainer').empty().hide();
                    SES.toast.error((res && res.message) || t('loadError'));
                    return;
                }
                renderPreview(res.data, kind, targetId);
            });
            // HTTPエラー時の文言はcommon.jsの共通ハンドラが表示する
        });

        $('#btnRunReconciliation').on('click', function () {
            loadReconciliation();
        });

        $('#btnCsvExport').on('click', function () {
            let month = $('#reconciliationMonth').val();
            if (!month) return;
            window.location.href = '/api/accounting/csv-export?month=' + encodeURIComponent(month);
        });

        $('#btnSaveIgnore').on('click', function () {
            let reason = $('#ignoreReasonInput').val().trim();
            if (!reason) {
                SES.toast.warning(t('inputIgnoreReason'));
                return;
            }

            let payload = {
                month: $('#ignoreMonth').val(),
                category: $('#ignoreCategory').val(),
                externalDealId: $('#ignoreExternalDealId').val(),
                internalId: $('#ignoreInternalId').val() ? parseInt($('#ignoreInternalId').val()) : null,
                reason: reason
            };

            $.ajax({
                url: '/api/accounting/reconciliation/ignore',
                type: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(payload)
            }).done(function () {
                SES.toast.success(t('ignoreSaved'));
                let modal = getIgnoreModal();
                if (modal) modal.hide();
                loadReconciliation();
            });
        });
    }

    return {
        t: t,
        escapeHtml: escapeHtml,
        loadJobs: loadJobs,
        loadMappings: loadMappings,
        loadMappingOptions: loadMappingOptions,
        loadConnections: loadConnections,
        loadReconciliation: loadReconciliation,
        showJobDetail: showJobDetail,
        renderPreview: renderPreview,
        resolveInternalCodeOnTypeChange: resolveInternalCodeOnTypeChange,
        resolveExternalOnTypeChange: resolveExternalOnTypeChange,
        init: init
    };
})();

$(document).ready(function () {
    if (window.AccountingIntegration && window.AccountingIntegration.init) {
        window.AccountingIntegration.init();
    }
});
