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

    function api(url, opts) {
        const o = opts || {};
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
            const msg = (res && res.message) ? res.message : '操作に失敗しました';
            return $.Deferred().reject({ message: msg, res: res }).promise();
        }, function (xhr) {
            const msg = (xhr.responseJSON && xhr.responseJSON.message)
                ? xhr.responseJSON.message
                : ('通信エラー (' + xhr.status + ')');
            return $.Deferred().reject({ message: msg, status: xhr.status }).promise();
        });
    }

    function notifyError(err) {
        const msg = (err && err.message) ? err.message : 'エラーが発生しました';
        if (window.Toast && Toast.error) {
            Toast.error(msg);
        } else if (window.Swal) {
            Swal.fire({ icon: 'error', title: 'エラー', text: msg });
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
            Swal.fire({ icon: 'warning', title: '注意', text: msg });
        } else {
            window.alert(msg);
        }
    }

    function loadLegalEntities(selectSelector, onChange) {
        return api('/api/general-ledger/legal-entities').then(function (list) {
            const $sel = $(selectSelector);
            $sel.empty();
            if (!list || list.length === 0) {
                $sel.append('<option value="">（法人未割当）</option>');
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

    function entryBadges(e) {
        const out = [];
        if (e.lateEntryFlag === 1) out.push('<span class="badge bg-warning text-dark">遅入力</span>');
        if (e.priorMonthFlag === 1) out.push('<span class="badge bg-info text-dark">前月分</span>');
        if (e.reversed) out.push('<span class="badge bg-secondary">取消済</span>');
        if (e.entryType === 'REVERSAL') out.push('<span class="badge bg-danger">取消</span>');
        if (e.entryType === 'CORRECTION') out.push('<span class="badge bg-primary">訂正</span>');
        if (e.entryType === 'CLOSING_ADJ') out.push('<span class="badge bg-dark">決算整理</span>');
        if (e.entryType === 'OPENING') out.push('<span class="badge bg-success">開始残高</span>');
        return out.join(' ');
    }

    return {
        esc: esc,
        yen: yen,
        api: api,
        notifyError: notifyError,
        notifyOk: notifyOk,
        notifyWarn: notifyWarn,
        loadLegalEntities: loadLegalEntities,
        currentEntityId: currentEntityId,
        today: today,
        currentMonth: currentMonth,
        canOpenMenu: canOpenMenu,
        entryBadges: entryBadges
    };
})();
