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

    function headers() {
        const h = {};
        if (window.SES && SES.csrf && typeof SES.csrf.header === 'function') {
            const csrf = SES.csrf.header();
            if (csrf && csrf.headerName && csrf.token) {
                h[csrf.headerName] = csrf.token;
            }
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
            if (!list || list.length === 0) {
                $sel.append('<option value="">' + esc(SES.i18n.t('gl.js.noLegalEntity')) + '</option>');
                return null;
            }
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

    function entryBadges(e) {
        const out = [];
        if (e.lateEntryFlag === 1) out.push('<span class="badge bg-warning text-dark">' + esc(SES.i18n.t('gl.js.badge.late')) + '</span>');
        if (e.priorMonthFlag === 1) out.push('<span class="badge bg-info text-dark">' + esc(SES.i18n.t('gl.js.badge.priorMonth')) + '</span>');
        if (e.reversed) out.push('<span class="badge bg-secondary">' + esc(SES.i18n.t('gl.js.badge.reversed')) + '</span>');
        if (e.entryType === 'REVERSAL') out.push('<span class="badge bg-danger">' + esc(SES.i18n.t('gl.js.badge.reversal')) + '</span>');
        if (e.entryType === 'CORRECTION' || (e.entryType === 'CLOSING_ADJ' && e.originalEntryId)) out.push('<span class="badge bg-primary">' + esc(SES.i18n.t('gl.js.badge.correction')) + '</span>');
        if (e.entryType === 'CLOSING_ADJ') out.push('<span class="badge bg-dark">' + esc(SES.i18n.t('gl.js.badge.closingAdj')) + '</span>');
        if (e.entryType === 'OPENING') out.push('<span class="badge bg-success">' + esc(SES.i18n.t('gl.js.badge.opening')) + '</span>');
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
        today: today,
        currentMonth: currentMonth,
        canOpenMenu: canOpenMenu,
        entryUrl: entryUrl,
        entryLink: entryLink,
        sourceLink: sourceLink,
        entryBadges: entryBadges
    };
})();
