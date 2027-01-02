/* 会計帳簿 共通ヘルパー */
window.GL = (function () {
    'use strict';

    function esc(s) {
        if (s === null || s === undefined) return '';
        return String(s)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    function yen(v) {
        if (v === null || v === undefined || v === '') return '0';
        const n = Number(v);
        if (Number.isNaN(n)) return esc(v);
        return n.toLocaleString('ja-JP');
    }

    function t(key, fallback) {
        return (window.SES && SES.i18n && typeof SES.i18n.t === 'function')
            ? SES.i18n.t(key, fallback) : fallback;
    }

    // 法人未割当（#1655）: 請求書画面と同じ案内を出し、不正な legalEntityId の依頼を送らない
    let legalEntityNoticeShown = false;
    function legalEntityNotice() {
        return t('error.legalEntity.notAssigned',
            '組織に法人が割り当てられていません。管理者は組織管理の「全ての組織に法人を割り当てる」を行ってから、もう一度操作してください');
    }

    function hasInvalidLegalEntityId(url, o) {
        if (/[?&]legalEntityId=(?:null|undefined|NaN)?(?:&|$)/.test(String(url))) return true;
        if (o.json && typeof o.json === 'object' && 'legalEntityId' in o.json
                && !o.json.legalEntityId) return true;
        if (window.FormData && o.data instanceof FormData && o.data.has('legalEntityId')) {
            const v = o.data.get('legalEntityId');
            if (!v || v === 'null' || v === 'undefined' || v === 'NaN') return true;
        }
        return false;
    }

    function headers() {
        const h = {};
        if (window.SES && SES.csrf && typeof SES.csrf.header === 'function') {
            // header() は {'X-XSRF-TOKEN': token} の形で返す（#1850）
            Object.assign(h, SES.csrf.header());
        }
        return h;
    }

    // 更新系の二重送信の防止（GL-R16）。同じ操作が終わるまで次を送らず、先に送った結果をそのまま返す
    const inFlight = new Map();
    let lastPressed = null;
    document.addEventListener('click', function (ev) {
        const btn = ev.target && ev.target.closest ? ev.target.closest('button') : null;
        // 確認の窓（Swal）のボタンは閉じると消えるので、窓を開いた元のボタンを覚えたままにする
        if (btn && !btn.closest('.swal2-container')) lastPressed = btn;
    }, true);

    function requestKeyOf(method, url, o) {
        let body = '';
        if (o.json !== undefined) {
            // 依頼番号は送るたびに変わりうるので、同じ操作かどうかの判定には使わない
            body = JSON.stringify(o.json, function (k, v) { return k === 'requestKey' ? undefined : v; });
        } else if (window.FormData && o.data instanceof FormData) {
            const parts = [];
            o.data.forEach(function (v, k) {
                parts.push(k + '=' + (v instanceof File ? [v.name, v.size, v.lastModified].join('/') : v));
            });
            body = parts.join('&');
        } else if (o.data !== undefined) {
            body = JSON.stringify(o.data);
        }
        return method + ' ' + url + ' ' + body;
    }

    function api(url, opts) {
        const o = opts || {};
        if (hasInvalidLegalEntityId(url, o)) {
            return $.Deferred().reject({
                message: legalEntityNotice(), legalEntityNotAssigned: true
            }).promise();
        }
        const method = String(o.method || 'GET').toUpperCase();
        if (method === 'GET') return send(url, o);
        const key = requestKeyOf(method, url, o);
        if (inFlight.has(key)) return inFlight.get(key);
        const btn = lastPressed && lastPressed.isConnected && !lastPressed.disabled ? lastPressed : null;
        if (btn) btn.disabled = true;
        const request = send(url, o);
        inFlight.set(key, request);
        request.always(function () {
            inFlight.delete(key);
            if (btn) btn.disabled = false;
        });
        return request;
    }

    /** 即時確定の依頼番号。同じ入力を送り直す間は同じ番号を使う。 */
    function newRequestKey() {
        if (window.crypto && typeof crypto.randomUUID === 'function') return crypto.randomUUID();
        return Date.now().toString(36) + '-' + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2);
    }

    function send(url, o) {
        const req = {
            url: url,
            type: o.method || 'GET',
            dataType: 'json',
            headers: Object.assign({}, headers(), o.headers || {})
        };
        if (o.json !== undefined) {
            req.contentType = 'application/json; charset=UTF-8';
            req.data = JSON.stringify(o.json);
        } else if (o.data !== undefined) {
            req.data = o.data;
        }
        if (o.processData !== undefined) req.processData = o.processData;
        if (o.contentType !== undefined) req.contentType = o.contentType;
        return $.ajax(req).then(function (res) {
            if (res && res.code === 200) return res.data;
            const msg = (res && res.message) ? res.message : SES.i18n.t('gl.js.operationFailed');
            return $.Deferred().reject({ message: msg, res: res }).promise();
        }, function (xhr) {
            const msg = (xhr.responseJSON && xhr.responseJSON.message)
                ? xhr.responseJSON.message
                : SES.i18n.t('gl.js.commError', [xhr.status]);
            return $.Deferred().reject({ message: msg, status: xhr.status }).promise();
        });
    }

    function notifyError(err) {
        // 法人未割当の案内は画面上部の帯で既に出しているので、同じ文の通知を重ねない
        if (err && err.legalEntityNotAssigned && legalEntityNoticeShown) return;
        const msg = (err && err.message) ? err.message : SES.i18n.t('gl.js.errorOccurred');
        if (window.Toast && Toast.error) {
            Toast.error(msg);
        } else if (window.Swal) {
            Swal.fire({ icon: 'error', title: SES.i18n.t('gl.js.errorTitle'), text: msg });
        } else {
            window.alert(msg);
        }
    }

    function notifyOk(msg) {
        if (window.Toast && Toast.success) {
            Toast.success(msg);
        }
    }

    function notifyWarn(msg) {
        if (window.Toast && Toast.warning) {
            Toast.warning(msg);
        } else if (window.Swal) {
            Swal.fire({ icon: 'warning', title: SES.i18n.t('gl.js.warningTitle'), text: msg });
        } else {
            window.alert(msg);
        }
    }

    function loadLegalEntities(selectSelector, onChange) {
        return api('/api/general-ledger/legal-entities').then(function (list) {
            const $sel = $(selectSelector);
            $sel.empty();
            $('#glLegalEntityNotice').remove();
            legalEntityNoticeShown = false;
            if (!list || list.length === 0) {
                $sel.append('<option value="">'
                    + esc(t('gl.js.noLegalEntity', '（法人未割当）')) + '</option>');
                $sel.prop('disabled', true);
                const banner = '<div id="glLegalEntityNotice" class="alert alert-warning" role="alert">'
                    + '<i class="bi bi-exclamation-triangle me-2" aria-hidden="true"></i>'
                    + esc(legalEntityNotice()) + '</div>';
                // 「ラベル＋入力欄」の組（.gl-control）の外側にある見出しの下へ出す
                const $group = $sel.parent();
                const grouped = typeof $group.hasClass === 'function' && $group.hasClass('gl-control');
                const $header = grouped ? $group.parent().parent() : $group.parent();
                if ($header.length) { $header.after(banner); } else { $sel.after(banner); }
                legalEntityNoticeShown = true;
                return null;
            }
            $sel.prop('disabled', false);
            const stored = window.sessionStorage.getItem('gl_legal_entity_id');
            let initial = list[0].legalEntityId;
            list.forEach(function (e) {
                if (stored && String(e.legalEntityId) === String(stored)) {
                    initial = e.legalEntityId;
                }
                $sel.append('<option value="' + esc(e.legalEntityId) + '">' + esc(e.name) + ' (#' + esc(e.legalEntityId) + ')</option>');
            });
            $sel.val(String(initial));
            $sel.off('change.gl').on('change.gl', function () {
                const v = $(this).val();
                if (v) window.sessionStorage.setItem('gl_legal_entity_id', v);
                if (onChange) onChange(Number(v));
            });
            return Number(initial);
        });
    }

    /** 会計期間の表示名（#1727）。どの画面でも「第1期 [未確定] (2026-04-01〜2027-03-31)」の形にそろえる。 */
    function periodLabel(p) {
        return p.name + (p.status ? ' [' + label('periodStatus', p.status) + ']' : '')
            + ' (' + p.startDate + '〜' + p.endDate + ')';
    }

    /** 会計期間が1件も無いときの選択肢。 */
    function noPeriodOption() {
        return '<option value="">' + esc(t('gl.js.noPeriod', '（会計期間未登録）')) + '</option>';
    }

    /** 案内文のあとに、設定先の画面へのリンクを付ける（#1727）。開けない利用者には文だけを出す。 */
    function noticeHtml(text, menuKey, href, labelKey, fallback) {
        return esc(text) + (canOpenMenu(menuKey)
            ? ' <a class="alert-link" href="' + href + '">' + esc(t(labelKey, fallback)) + '</a>' : '');
    }

    /** 税区分コードの表示名。名前を先に出し、コードは後ろに付ける（#1724・#1728）。 */
    function taxCodeLabel(taxCodes, code) {
        if (!code) return '—';
        const found = (taxCodes || []).find(function (x) { return x.code === code; });
        return found && found.name ? found.name + ' (' + code + ')' : code;
    }

    /* 縦積みにする一覧（.gl-stack）のセルへ、列の見出しを data-label で入れる。行は後から入るため変化を見る。 */
    function labelStackCells(table) {
        const heads = Array.prototype.map.call(table.querySelectorAll('thead th'), function (th) { return th.textContent.trim(); });
        table.querySelectorAll('tbody > tr').forEach(function (tr) {
            let column = 0; // 合計の行は先頭が複数の列にまたがるため、セルの順番ではなく列の位置で見出しを当てる（#1907）
            Array.prototype.forEach.call(tr.children, function (td) {
                if (heads[column] && !td.hasAttribute('colspan') && td.getAttribute('data-label') !== heads[column]) {
                    td.setAttribute('data-label', heads[column]);
                }
                column += Number(td.getAttribute('colspan')) || 1;
            });
        });
    }
    if (typeof MutationObserver === 'function' && typeof document.querySelectorAll === 'function') {
        document.querySelectorAll('table.gl-stack').forEach(function (table) {
            new MutationObserver(function () { labelStackCells(table); }).observe(table.tBodies[0], { childList: true });
            labelStackCells(table);
        });
    }

    /** 出力（画面遷移・ダウンロード）用。法人が無ければ案内を出して false を返す。 */
    function requireEntityId(entityId) {
        if (entityId) return true;
        notifyWarn(legalEntityNotice());
        return false;
    }

    function currentEntityId() {
        const v = $('#glLegalEntitySelect').val();
        return v ? Number(v) : null;
    }

    function today() {
        const d = new Date();
        const m = String(d.getMonth() + 1).padStart(2, '0');
        const day = String(d.getDate()).padStart(2, '0');
        return d.getFullYear() + '-' + m + '-' + day;
    }

    function currentMonth() {
        return today().slice(0, 7);
    }

    // 内部の値の表示名（#1657）。表や選択肢に TAXABLE・OPEN などをそのまま出さない。
    // 値は [message key, 日本語の初期値]。知らない値はそのまま返す（新しい値が増えても空にしない）。
    const LABELS = {
        taxPayerType: {
            TAXABLE: ['gl.setting.taxable', '課税事業者'],
            EXEMPT: ['gl.setting.exempt', '免税事業者']
        },
        taxAccountingMethod: {
            EXCLUSIVE: ['gl.setting.exclusive', '税抜経理'],
            INCLUSIVE: ['gl.setting.inclusive', '税込経理']
        },
        taxRoundingMode: {
            DOWN: ['gl.setting.roundingDown', '切捨'],
            HALF_UP: ['gl.setting.roundingHalfUp', '四捨五入'],
            UP: ['gl.setting.roundingUp', '切上']
        },
        periodStatus: {
            OPEN: ['gl.label.periodStatus.OPEN', '未確定'],
            CLOSED: ['gl.label.periodStatus.CLOSED', '締め済み'],
            FINALIZED: ['gl.label.periodStatus.FINALIZED', '確定済み']
        },
        accountCategory: {
            ASSET: ['gl.label.accountCategory.ASSET', '資産'],
            LIABILITY: ['gl.label.accountCategory.LIABILITY', '負債'],
            EQUITY: ['gl.label.accountCategory.EQUITY', '純資産'],
            REVENUE: ['gl.label.accountCategory.REVENUE', '収益'],
            EXPENSE: ['gl.label.accountCategory.EXPENSE', '費用']
        },
        displaySection: {
            CURRENT_ASSET: ['gl.label.displaySection.CURRENT_ASSET', '流動資産'],
            FIXED_ASSET: ['gl.label.displaySection.FIXED_ASSET', '固定資産'],
            DEFERRED_ASSET: ['gl.label.displaySection.DEFERRED_ASSET', '繰延資産'],
            CURRENT_LIABILITY: ['gl.label.displaySection.CURRENT_LIABILITY', '流動負債'],
            FIXED_LIABILITY: ['gl.label.displaySection.FIXED_LIABILITY', '固定負債'],
            EQUITY: ['gl.label.displaySection.EQUITY', '純資産'],
            REVENUE: ['gl.label.displaySection.REVENUE', '収益'],
            COST_OF_SALES: ['gl.label.displaySection.COST_OF_SALES', '売上原価'],
            SGA: ['gl.label.displaySection.SGA', '販売費及び一般管理費'],
            NON_OPERATING_INCOME: ['gl.label.displaySection.NON_OPERATING_INCOME', '営業外収益'],
            NON_OPERATING_EXPENSE: ['gl.label.displaySection.NON_OPERATING_EXPENSE', '営業外費用'],
            EXTRAORDINARY_INCOME: ['gl.label.displaySection.EXTRAORDINARY_INCOME', '特別利益'],
            EXTRAORDINARY_EXPENSE: ['gl.label.displaySection.EXTRAORDINARY_EXPENSE', '特別損失'],
            INCOME_TAX: ['gl.label.displaySection.INCOME_TAX', '法人税等']
        },
        normalBalance: {
            DEBIT: ['gl.label.normalBalance.DEBIT', '借方'],
            CREDIT: ['gl.label.normalBalance.CREDIT', '貸方']
        },
        subledgerType: {
            NONE: ['gl.label.subledgerType.NONE', 'なし'],
            PARTNER: ['gl.label.subledgerType.PARTNER', '取引先'],
            BANK_ACCOUNT: ['gl.label.subledgerType.BANK_ACCOUNT', '銀行口座'],
            EMPLOYEE: ['gl.label.subledgerType.EMPLOYEE', '従業員'],
            FIXED_ASSET: ['gl.label.subledgerType.FIXED_ASSET', '固定資産']
        },
        entryType: {
            NORMAL: ['gl.label.entryType.NORMAL', '通常'],
            OPENING: ['gl.label.entryType.OPENING', '開始残高'],
            CLOSING_ADJ: ['gl.label.entryType.CLOSING_ADJ', '決算整理'],
            CARRY_FORWARD: ['gl.label.entryType.CARRY_FORWARD', '損益振替'],
            REVERSAL: ['gl.label.entryType.REVERSAL', '取消'],
            CORRECTION: ['gl.label.entryType.CORRECTION', '訂正']
        },
        bankDirection: {
            DEPOSIT: ['gl.bank.deposit', '入金'],
            WITHDRAWAL: ['gl.bank.withdrawal', '出金'],
            BOTH: ['gl.label.bankDirection.BOTH', '入出金どちらも']
        },
        sourceType: {
            MANUAL: ['gl.label.sourceType.MANUAL', '手入力'],
            INVOICE: ['gl.entry.sourceInvoice', '請求書'],
            INVOICE_PAYMENT: ['gl.label.sourceType.INVOICE_PAYMENT', '入金'],
            INVOICE_RETURN: ['gl.label.sourceType.INVOICE_RETURN', '返還請求書'],
            INVOICE_PAYMENT_TRANSFER: ['gl.label.sourceType.INVOICE_PAYMENT_TRANSFER', '入金振替'],
            BP_PAYMENT: ['gl.entry.sourceBpPayment', 'BP支払'],
            EXPENSE_REQUEST: ['gl.entry.sourceExpense', '経費'],
            BANK_STATEMENT_LINE: ['gl.label.sourceType.BANK_STATEMENT_LINE', '銀行明細'],
            YEAR_END_TAX_SETTLEMENT: ['gl.label.sourceType.YEAR_END_TAX_SETTLEMENT', '消費税精算'],
            YEAR_END_INCOME_TAX: ['gl.label.sourceType.YEAR_END_INCOME_TAX', '法人税等'],
            DIVIDEND: ['gl.label.sourceType.DIVIDEND', '配当'],
            FIXED_ASSET_DEPRECIATION: ['gl.label.sourceType.FIXED_ASSET_DEPRECIATION', '減価償却'],
            FIXED_ASSET_DISPOSAL: ['gl.label.sourceType.FIXED_ASSET_DISPOSAL', '固定資産の除売却'],
            DEFERRAL_TRANSFER: ['gl.label.sourceType.DEFERRAL_TRANSFER', '前払費用の振替'],
            ACCOUNT: ['gl.label.sourceType.ACCOUNT', '勘定科目'],
            RECURRING_TEMPLATE: ['gl.label.sourceType.RECURRING_TEMPLATE', '定型仕訳'],
            TRANSFER: ['gl.label.sourceType.TRANSFER', '口座間振替'],
            GL_ENTRY: ['gl.label.sourceType.GL_ENTRY', '既存仕訳']
        },
        pendingStatus: {
            PENDING: ['gl.label.pendingStatus.PENDING', '停止中'],
            RESOLVED: ['gl.label.pendingStatus.RESOLVED', '解消済'],
            IGNORED: ['gl.label.pendingStatus.IGNORED', '無視済']
        },
        fixedAssetStatus: {
            ACTIVE: ['gl.fa.js.status.ACTIVE', '稼働中'],
            FULLY_DEPRECIATED: ['gl.fa.js.status.FULLY_DEPRECIATED', '償却済'],
            SOLD: ['gl.fa.js.status.SOLD', '売却済'],
            RETIRED: ['gl.fa.js.status.RETIRED', '除却済']
        },
        deferralStatus: {
            ACTIVE: ['gl.label.deferralStatus.ACTIVE', '振替中'],
            COMPLETED: ['gl.label.deferralStatus.COMPLETED', '振替完了'],
            CANCELLED: ['gl.label.deferralStatus.CANCELLED', '取消済']
        },
        deferralLineStatus: {
            PLANNED: ['gl.label.deferralLineStatus.PLANNED', '予定'],
            DRAFT: ['gl.fa.js.hist.DRAFT', '下書き'],
            POSTED: ['gl.fa.js.hist.POSTED', '確定済'],
            SKIPPED: ['gl.label.deferralLineStatus.SKIPPED', '見送り']
        },
        postingEventType: {
            INVOICE_SENT: ['gl.label.postingEventType.INVOICE_SENT', '請求書の送付'],
            INVOICE_RETURN_SENT: ['gl.label.postingEventType.INVOICE_RETURN_SENT', '返還請求書の送付'],
            INVOICE_PAYMENT_RECEIVED: ['gl.label.postingEventType.INVOICE_PAYMENT_RECEIVED', '入金'],
            BP_PAYMENT_ACCRUED: ['gl.label.postingEventType.BP_PAYMENT_ACCRUED', 'BP支払の計上'],
            BP_PAYMENT_PAID: ['gl.label.postingEventType.BP_PAYMENT_PAID', 'BP支払の支払'],
            EXPENSE_APPROVED: ['gl.label.postingEventType.EXPENSE_APPROVED', '経費の承認'],
            EXPENSE_PAID: ['gl.label.postingEventType.EXPENSE_PAID', '経費の支払'],
            BANK_STATEMENT_LINE: ['gl.label.postingEventType.BANK_STATEMENT_LINE', '銀行明細']
        },
        closingEventType: {
            MONTH_CLOSE: ['gl.label.closingEventType.MONTH_CLOSE', '月次締め'],
            MONTH_REOPEN: ['gl.label.closingEventType.MONTH_REOPEN', '月次締めの取消'],
            PERIOD_FINALIZE: ['gl.label.closingEventType.PERIOD_FINALIZE', '期の確定'],
            PERIOD_REOPEN: ['gl.label.closingEventType.PERIOD_REOPEN', '期の確定取消'],
            TAX_FILED_RECORD: ['gl.label.closingEventType.TAX_FILED_RECORD', '申告済の記録']
        },
        etaxRowKind: {
            '1': ['gl.label.etaxRowKind.1', '金額'],
            '2': ['gl.label.etaxRowKind.2', '文'],
            T: ['gl.label.etaxRowKind.T', '見出し']
        }
    };

    function label(group, value) {
        if (value === null || value === undefined || value === '') return '';
        const entry = LABELS[group] && LABELS[group][value];
        return entry ? t(entry[0], entry[1]) : String(value);
    }

    /** 取込日時などの表示（#1657）。2027-01-05T10:22:19.916 を 2027-01-05 10:22:19 にする。 */
    function dateTime(value) {
        return value ? String(value).replace('T', ' ').slice(0, 19) : '';
    }

    /** 会計の登録・変更・削除ができるか（#1656）。閲覧専用では書き込みボタンを CSS で隠す。 */
    function canWrite() {
        return !(document.body && document.body.dataset
            && document.body.dataset.glCanWrite === 'false');
    }

    function canOpenMenu(menuKey) {
        return Boolean(window.SES && SES.menu && typeof SES.menu.can === 'function' && SES.menu.can(menuKey));
    }

    function positiveId(v) {
        const n = Number(v);
        return Number.isSafeInteger(n) && n > 0 ? n : null;
    }

    /** 帳簿・一覧の行から確定仕訳の詳細へ移るリンク先（#1676）。法人は遷移先の初期選択にだけ使い、閲覧可否は詳細APIの法人scopeで判定する。 */
    function entryUrl(entryId, legalEntityId) {
        const id = positiveId(entryId);
        if (!id) return null;
        const entity = positiveId(legalEntityId);
        return '/general-ledger/entries?entryId=' + id + (entity ? '&legalEntityId=' + entity : '');
    }

    function entryLink(entryId, label, legalEntityId) {
        const url = entryUrl(entryId, legalEntityId);
        const text = esc(label === null || label === undefined ? '' : label);
        // 仕訳画面を開けるメニューを持つ利用者にだけリンクにし、それ以外は番号の文字だけ残す
        return url && canOpenMenu('general-ledger') ? '<a href="' + url + '">' + text + '</a>' : text;
    }

    /** 元の業務データへのリンク。開けるメニューを持つ利用者にだけ出す（範囲外の画面へ誘導しない）。 */
    function sourceLink(sourceType, sourceId) {
        const id = positiveId(sourceId);
        if (!id) return '';
        if (['INVOICE', 'INVOICE_PAYMENT', 'INVOICE_RETURN'].indexOf(sourceType) >= 0 && canOpenMenu('invoice')) {
            return ' <a href="/invoice?highlight=' + id + '" class="small">['
                + esc(SES.i18n.t('gl.entry.sourceInvoice', '請求書')) + ']</a>';
        }
        if (sourceType === 'EXPENSE_REQUEST' && canOpenMenu('expenseManagement')) {
            return ' <a href="/expenses?openId=' + id + '" class="small">['
                + esc(SES.i18n.t('gl.entry.sourceExpense', '経費')) + ']</a>';
        }
        return '';
    }

    /** skipType: 種別を文字で出している所では、同じ意味の印を重ねない（#1724）。 */
    function entryBadges(e, skipType) {
        const out = [];
        if (e.lateEntryFlag === 1) out.push('<span class="badge bg-warning text-dark">' + esc(SES.i18n.t('gl.js.badge.late')) + '</span>');
        if (e.priorMonthFlag === 1) out.push('<span class="badge bg-info text-dark">' + esc(SES.i18n.t('gl.js.badge.priorMonth')) + '</span>');
        if (e.reversed) out.push('<span class="badge bg-secondary">' + esc(SES.i18n.t('gl.js.badge.reversed')) + '</span>');
        if (!skipType && e.entryType === 'REVERSAL') out.push('<span class="badge bg-danger">' + esc(SES.i18n.t('gl.js.badge.reversal')) + '</span>');
        if ((!skipType && e.entryType === 'CORRECTION') || (e.entryType === 'CLOSING_ADJ' && e.originalEntryId)) out.push('<span class="badge bg-primary">' + esc(SES.i18n.t('gl.js.badge.correction')) + '</span>');
        if (!skipType && e.entryType === 'CLOSING_ADJ') out.push('<span class="badge bg-dark">' + esc(SES.i18n.t('gl.js.badge.closingAdj')) + '</span>');
        if (!skipType && e.entryType === 'OPENING') out.push('<span class="badge bg-success">' + esc(SES.i18n.t('gl.js.badge.opening')) + '</span>');
        return out.join(' ');
    }

    return {
        esc: esc,
        yen: yen,
        api: api,
        newRequestKey: newRequestKey,
        notifyError: notifyError,
        notifyOk: notifyOk,
        notifyWarn: notifyWarn,
        loadLegalEntities: loadLegalEntities,
        currentEntityId: currentEntityId,
        requireEntityId: requireEntityId,
        legalEntityNotice: legalEntityNotice,
        today: today,
        currentMonth: currentMonth,
        canOpenMenu: canOpenMenu,
        entryUrl: entryUrl,
        entryLink: entryLink,
        sourceLink: sourceLink,
        canWrite: canWrite,
        label: label,
        dateTime: dateTime,
        entryBadges: entryBadges,
        periodLabel: periodLabel,
        noPeriodOption: noPeriodOption,
        noticeHtml: noticeHtml,
        taxCodeLabel: taxCodeLabel
    };
})();
