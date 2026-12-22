/**
 * NF07 保存ポリシー画面（/privacy/policies。#987）。
 *
 * - 登録は system の外で署名した envelope と署名を貼り付けて送るだけで、画面は鍵を扱わない。
 * - 鍵（trust anchor）の準備ができていない間は登録・有効化・取下げの API が404になるため、readiness を見てボタンを出さない。
 * - 失敗の理由は common.js の共通処理がサーバーの文言で出す。
 */
(function () {
    'use strict';

    var STATUS_STYLE = { CANDIDATE: 'info', CURRENT: 'success', SUPERSEDED: 'secondary', REVOKED: 'secondary' };
    var ready = false;
    var page = 1;
    var rowsById = {};

    function t() {
        return SES.i18n.t.apply(SES.i18n, arguments);
    }

    function esc(value) {
        return SES.escapeHtml(value === null || value === undefined ? '' : String(value));
    }

    function elementLabel(id) {
        return id ? t('privacyDataElement.' + String(id).replace(':', '.'), t('privacyDataElement.unknown')) : '-';
    }

    function networkError(xhr) {
        if (!xhr || !xhr.status) {
            SES.toast.error(t('privacyPolicy.loadFailed'));
        }
    }

    /** 鍵の準備の状態を先に読む（状態が分からない間は操作を出さない）。 */
    function refresh() {
        $.get('/api/privacy/policies/readiness').done(function (res) {
            ready = !!(res.code === 200 && res.data && res.data.registrationOpen);
            $('#privacy-policy-register').toggleClass('d-none', !ready);
            $('#privacy-policy-not-ready').toggleClass('d-none', ready);
        }).fail(function () {
            ready = false;
            $('#privacy-policy-register').addClass('d-none');
        }).always(function () {
            load(page);
        });
    }

    function load(target) {
        page = target;
        $.get('/api/privacy/policies', { current: page, size: 20 }).done(function (res) {
            if (res.code === 200) {
                render(res.data || {});
            } else {
                SES.toast.error(res.message || t('privacyPolicy.loadFailed'));
            }
        }).fail(function (xhr) {
            $('#privacy-policy-body').html('<tr><td colspan="7" class="text-center text-muted py-4">'
                + esc(t('privacyPolicy.loadFailed')) + '</td></tr>');
            networkError(xhr);
        });
    }

    function render(data) {
        rowsById = {};
        $('#privacy-policy-body').html((data.records || []).map(function (row) {
            rowsById[row.id] = row;
            var actions = ready && row.registrationStatus === 'CANDIDATE'
                ? '<button type="button" class="btn btn-primary btn-sm text-nowrap ms-1 mb-1" data-action="activate" data-id="' + esc(row.id) + '">' + esc(t('privacyPolicy.activate')) + '</button>'
                + '<button type="button" class="btn btn-outline-secondary btn-sm text-nowrap ms-1 mb-1" data-action="withdraw" data-id="' + esc(row.id) + '">' + esc(t('privacyPolicy.withdraw')) + '</button>'
                : '';
            return '<tr><td class="text-break">' + esc(row.policyId) + '</td><td class="text-nowrap">' + esc(row.policyRevision)
                + '</td><td>' + esc(elementLabel(row.dataElementId)) + '<div class="text-secondary small text-break">'
                + esc([row.moduleCode, row.dataElementId, row.targetAction, row.targetProvider].join(' / ')) + '</div></td>'
                + '<td><span class="status-badge status-' + (STATUS_STYLE[row.registrationStatus] || 'secondary') + ' text-nowrap">'
                + esc(t('privacyPolicy.status.' + row.registrationStatus, row.registrationStatus)) + '</span></td>'
                + '<td class="text-nowrap">' + esc((row.registeredAt || '-').substring(0, 10)) + '</td>'
                + '<td class="text-nowrap">' + esc((row.activatedAt || '-').substring(0, 10)) + '</td>'
                + '<td class="text-end">' + actions + '</td></tr>';
        }).join('') || '<tr><td colspan="7" class="text-center text-muted py-4">' + esc(t('privacyPolicy.empty')) + '</td></tr>');

        var pages = data.pages || 1;
        var pager = $('#privacy-policy-pager').empty();
        if (pages > 1) {
            pager.append(pageButton(t('common.page.prev'), page - 1, page > 1),
                $('<span class="small text-muted mx-2">').text(page + ' / ' + pages),
                pageButton(t('common.page.next'), page + 1, page < pages));
        }
    }

    function pageButton(label, target, enabled) {
        return $('<button type="button" class="btn btn-outline-secondary btn-sm">').text(label)
            .prop('disabled', !enabled).on('click', function () { load(target); });
    }

    function register(event) {
        event.preventDefault();
        // 貼り付けで入る改行・空白は base64 の一部ではないため取り除く。
        var body = {
            envelope: $('#privacy-policy-envelope').val().replace(/\s+/g, ''),
            signature: $('#privacy-policy-signature').val().replace(/\s+/g, '')
        };
        if (!body.envelope || !body.signature) {
            SES.toast.error(t('privacyPolicy.required'));
            return;
        }
        var button = $('#privacy-policy-submit').prop('disabled', true);
        post('/api/privacy/policies', body, t('privacyPolicy.registered'), function () {
            bootstrap.Modal.getOrCreateInstance(document.getElementById('privacy-policy-modal')).hide();
        }).always(function () { button.prop('disabled', false); });
    }

    function post(url, body, doneMessage, onDone) {
        return $.ajax({
            url: url, method: 'POST', contentType: 'application/json', data: JSON.stringify(body || {})
        }).done(function (res) {
            if (res.code !== 200) {
                SES.toast.error(res.message);
                return;
            }
            SES.toast.success(doneMessage);
            if (onDone) { onDone(); }
            refresh();
        }).fail(function (xhr) {
            networkError(xhr);
            // 他の管理者の操作や鍵の失効で状態が変わったときは、いまの状態を出し直す。
            if (xhr && (xhr.status === 404 || xhr.status === 409)) { refresh(); }
        });
    }

    function confirm(title, text, confirmText) {
        return Swal.fire({
            title: title, text: text, icon: 'warning', showCancelButton: true,
            confirmButtonText: confirmText, cancelButtonText: t('common.cancel')
        });
    }

    /** いま有効な版を確かめてから有効にする。確認の後に替わっていればサーバーが409で止める。 */
    function activate(row) {
        $.get('/api/privacy/policies/' + encodeURIComponent(row.id) + '/current').done(function (res) {
            if (res.code !== 200) {
                SES.toast.error(res.message);
                return;
            }
            var current = res.data;
            confirm(t('privacyPolicy.activateConfirm', row.policyId, row.policyRevision),
                current ? t('privacyPolicy.activateReplace', current.policyRevision) : t('privacyPolicy.activateFirst'),
                t('privacyPolicy.activate')).then(function (result) {
                if (result.isConfirmed) {
                    post('/api/privacy/policies/' + encodeURIComponent(row.id) + '/activate',
                        { expectedCurrentId: current ? current.id : null }, t('privacyPolicy.activated'));
                }
            });
        }).fail(networkError);
    }

    function withdraw(row) {
        confirm(t('privacyPolicy.withdrawConfirm', row.policyId, row.policyRevision),
            t('privacyPolicy.withdrawText'), t('privacyPolicy.withdraw')).then(function (result) {
            if (result.isConfirmed) {
                post('/api/privacy/policies/' + encodeURIComponent(row.id) + '/withdraw', {}, t('privacyPolicy.withdrawn'));
            }
        });
    }

    $(function () {
        $('#privacy-policy-register').on('click', function () {
            $('#privacy-policy-envelope, #privacy-policy-signature').val('');
            bootstrap.Modal.getOrCreateInstance(document.getElementById('privacy-policy-modal')).show();
        });
        $('#privacy-policy-form').on('submit', register);
        $('#privacy-policy-body').on('click', 'button[data-action]', function () {
            var row = rowsById[$(this).data('id')];
            if (!row) { return; }
            if ($(this).data('action') === 'activate') { activate(row); } else { withdraw(row); }
        });
        refresh();
    });
}());
