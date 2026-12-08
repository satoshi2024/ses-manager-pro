// 利用者管理の「シングルサインオン」タブ（templates/user/list.html。ENT-AUTH-F2）。接続先の登録と、利用者の IdP の利用者ID（sub）の
// 登録・解除を画面で行う（開発者の console で API を呼ばない）。対象が管理者の操作は、server が直前の確認（step-up）と理由を求める。
// 値は画面の要素の text だけに置く（HTML として組み立てない）。
(function (window, $) {
    'use strict';

    var PAGE_SIZE = 20;
    var ADMIN_ROLE = '管理者';
    /** 状態の表示（4言語）。値ごとの key を全て書く（値を連結して key を作らない）。 */
    var STATUS_KEYS = {
        APPROVED: 'user.sso.status.approved',
        QUARANTINED: 'user.sso.status.quarantined',
        PENDING_REVIEW: 'user.sso.status.pendingReview',
        REVOKED: 'user.sso.status.revoked'
    };
    var STATUS_BADGES = { APPROVED: 'bg-success', REVOKED: 'bg-secondary' };

    var loaded = false;
    var providers = [];
    var provider = null;
    var currentPage = 1;
    /** 一覧を絞り込む利用者（{id, label}）。 */
    var filterUser = null;
    /** 登録の modal で選んだ利用者。 */
    var selected = null;
    var searchTimer = null;
    var searchSequence = 0;

    function t(key, args) {
        return args ? SES.i18n.t(key, args) : SES.i18n.t(key);
    }

    function api() {
        return window.SesSecurity;
    }

    function time(value) {
        return value ? String(value).replace('T', ' ').slice(0, 16) : '';
    }

    function userLabel(username, realName) {
        if (!username) {
            return '-';
        }
        return realName ? realName + ' (' + username + ')' : username;
    }

    function enabled(item) {
        return !!item && Number(item.enabled) === 1;
    }

    /** server の業務の文言を出す。文言が無い時だけ、状態に応じた業務の文言にする。 */
    function failureMessage(result) {
        if (result && result.message) {
            return result.message;
        }
        if (result && result.code === 403) {
            return t('user.sso.error.forbidden');
        }
        if (result && result.code === 409) {
            return t('user.sso.error.conflict');
        }
        return t('common.msg.networkError');
    }

    function providerMessage(text, kind) {
        $('#sso-provider-message').removeClass('text-danger text-warning').addClass(kind || '').text(text || '');
    }

    // ---------- 接続先 ----------

    async function loadProviders() {
        var result = await api().call('GET', '/api/identity-providers');
        if (!result.ok) {
            providerMessage(failureMessage(result), 'text-danger');
            return;
        }
        providers = (result.data || []).filter(function (item) {
            return String(item.providerType || '').toUpperCase() === 'OIDC';
        });
        renderProviders();
    }

    function renderProviders() {
        var select = $('#sso-provider-select').empty();
        providerMessage('');
        if (!providers.length) {
            provider = null;
            $('#sso-provider, #sso-provider-select-group, #sso-links-card').addClass('d-none');
            $('#sso-provider-register').removeClass('d-none');
            return;
        }
        $('#sso-provider-register').addClass('d-none');
        var kept = provider ? providers.find(function (item) { return item.id === provider.id; }) : null;
        provider = kept || providers.find(enabled) || providers[0];
        providers.forEach(function (item) {
            $('<option></option>').val(String(item.id))
                .text(item.issuerUri + (enabled(item) ? '' : ' / ' + t('user.sso.provider.off'))).appendTo(select);
        });
        select.val(String(provider.id));
        $('#sso-provider-select-group').toggleClass('d-none', providers.length < 2);
        showProvider();
    }

    function showProvider() {
        $('#sso-provider').removeClass('d-none');
        $('#sso-provider-issuer').text(provider.issuerUri || '');
        $('#sso-provider-client').text(provider.clientId || '');
        $('#sso-provider-enabled').text(enabled(provider) ? t('user.sso.provider.on') : t('user.sso.provider.off'));
        // 停止中の接続先には登録できない（一覧と解除はできる）
        providerMessage(enabled(provider) ? '' : t('user.sso.provider.disabledNote'), 'text-warning');
        $('#sso-links-add').prop('disabled', !enabled(provider));
        $('#sso-links-card').removeClass('d-none');
        filterUser = null;
        loadLinks(1);
    }

    async function registerProvider() {
        var button = $('#sso-provider-register-button').prop('disabled', true);
        var result;
        try {
            result = await api().callWithStepUp('POST', '/api/identity-providers');
        } finally {
            button.prop('disabled', false);
        }
        if (result === null) {
            return;
        }
        if (!result.ok) {
            // 409: 同じ接続先の登録が、削除した状態で残っている（自動では戻さない。システムの担当者が直す）
            providerMessage(result.code === 409 ? t('user.sso.provider.conflict') : failureMessage(result), 'text-danger');
            return;
        }
        Toast.success(t('user.sso.provider.registered'));
        loadProviders();
    }

    // ---------- 利用者の登録の一覧 ----------

    async function loadLinks(page) {
        if (!provider) {
            return;
        }
        currentPage = page || 1;
        var target = provider.id;
        var query = '?current=' + currentPage + '&size=' + PAGE_SIZE
            + (filterUser ? '&userId=' + encodeURIComponent(filterUser.id) : '');
        var result = await api().call('GET', '/api/identity-providers/' + target + '/external-identities' + query);
        if (!provider || provider.id !== target) {
            return;
        }
        if (!result.ok || !result.data) {
            Toast.error(failureMessage(result));
            return;
        }
        renderLinks(result.data);
    }

    function renderLinks(data) {
        var body = $('#sso-links-body').empty();
        var records = data.records || [];
        if (!records.length) {
            body.append($('<tr></tr>').append($('<td colspan="7" class="text-center text-muted py-4"></td>')
                .text(t('common.msg.noData'))));
        }
        records.forEach(function (row) {
            body.append(linkRow(row));
        });
        var total = Number(data.total || 0);
        $('#sso-links-total').text(t('user.sso.links.total', [total]));
        SES.pagination.render('sso-links-pages', Number(data.current || 1), Math.max(1, Math.ceil(total / PAGE_SIZE)), loadLinks);
        $('#sso-links-filter').toggleClass('d-none', !filterUser)
            .text(filterUser ? t('user.sso.links.filtered', [filterUser.label]) : '');
        $('#sso-links-clear-filter').toggleClass('d-none', !filterUser);
    }

    function badge(parent, text, classes) {
        $('<span class="badge ms-1"></span>').addClass(classes).text(text).appendTo(parent);
    }

    function linkRow(row) {
        var tr = $('<tr></tr>');
        var label = userLabel(row.username, row.realName);
        var user = $('<td class="ps-4"></td>').appendTo(tr);
        $('<button type="button" class="btn btn-link btn-sm p-0 text-info text-start"></button>').text(label)
            .attr('title', t('user.sso.links.filterUser'))
            .on('click', function () {
                filterUser = { id: row.userId, label: label };
                loadLinks(1);
            }).appendTo(user);
        if (row.userDeleted) {
            badge(user, t('user.sso.deletedUser'), 'bg-dark');
        } else if (row.userStatus !== 1) {
            badge(user, t('user.status.inactive'), 'bg-dark');
        }
        if (row.role) {
            $('<div class="small text-muted"></div>').text(SES.i18n.e('userRole', row.role)).appendTo(user);
        }
        $('<td class="small text-break" translate="no"></td>').text(row.subject || '').appendTo(tr);
        $('<td class="small text-break"></td>').text(row.emailSnapshot || '-').appendTo(tr);
        var status = $('<td></td>').appendTo(tr);
        $('<span class="badge"></span>').addClass(STATUS_BADGES[row.reviewStatus] || 'bg-warning text-dark')
            .text(t(STATUS_KEYS[row.reviewStatus] || 'user.sso.status.unknown')).appendTo(status);
        $('<td class="small"></td>').text(time(row.linkedAt)).appendTo(tr);
        var reviewer = $('<td class="small"></td>').appendTo(tr);
        if (row.reviewerUsername) {
            reviewer.text(userLabel(row.reviewerUsername, row.reviewerRealName));
            $('<div class="text-muted"></div>').text(time(row.reviewedAt)).appendTo(reviewer);
        } else {
            reviewer.text('-');
        }
        var action = $('<td class="text-end pe-4 text-nowrap"></td>').appendTo(tr);
        if (row.reviewStatus !== 'APPROVED' && enabled(provider)) {
            // 解除済みは同じ利用者へも、誤りの訂正として別の利用者へも登録し直せる。保留中は承認し直す
            $('<button type="button" class="btn btn-sm btn-outline-info me-1"></button>')
                .text(row.reviewStatus === 'REVOKED' ? t('user.sso.relink') : t('user.sso.approve'))
                .on('click', function () { openModal(row); }).appendTo(action);
        }
        if (row.reviewStatus !== 'REVOKED') {
            if (row.self) {
                $('<span class="small text-muted"></span>').text(t('user.sso.self')).appendTo(action);
            } else {
                $('<button type="button" class="btn btn-sm btn-outline-danger"></button>').text(t('user.sso.revoke'))
                    .on('click', function () { revoke(row); }).appendTo(action);
            }
        }
        return tr;
    }

    // ---------- 解除 ----------

    async function revoke(row) {
        var answer = await Swal.fire({
            title: t('user.sso.revoke.title'),
            text: t('user.sso.revoke.text', [userLabel(row.username, row.realName)]),
            icon: 'warning',
            input: 'textarea',
            inputLabel: t('user.sso.revoke.reason'),
            inputAttributes: { maxlength: 200 },
            showCancelButton: true,
            confirmButtonColor: '#dc3545',
            confirmButtonText: t('user.sso.revoke'),
            cancelButtonText: t('common.btn.cancel'),
            inputValidator: function (value) {
                return value && value.trim() ? null : t('error.adminOperation.reasonRequired');
            }
        });
        if (!answer.isConfirmed || !provider) {
            return;
        }
        var result = await api().callWithStepUp('POST', '/api/identity-providers/' + provider.id + '/external-identities/'
            + encodeURIComponent(row.id) + '/revoke', { reason: answer.value.trim() });
        if (result === null) {
            return;
        }
        if (!result.ok) {
            Toast.error(failureMessage(result));
        } else {
            Toast.success(t('user.sso.revoke.done'));
        }
        loadLinks(currentPage);
    }

    // ---------- 登録 ----------

    function administratorSelected() {
        return !!selected && selected.role === ADMIN_ROLE;
    }

    /** 理由の欄は、管理者を選んだ時だけ出す（管理者以外の登録では server が理由を残さないため、入れさせない）。 */
    function updateSelected() {
        $('#sso-candidate-selected').text(selected
            ? t('user.sso.modal.selected', [userLabel(selected.username, selected.realName)]) : '');
        $('#sso-link-reason-group').toggleClass('d-none', !administratorSelected());
    }

    function choose(candidate, item) {
        selected = candidate;
        $('#sso-candidate-list').children().removeClass('active').attr('aria-selected', 'false');
        if (item) {
            item.addClass('active').attr('aria-selected', 'true');
        }
        updateSelected();
    }

    async function search(preselectUserId) {
        if (!provider) {
            return;
        }
        var sequence = ++searchSequence;
        var keyword = $.trim($('#sso-candidate-keyword').val());
        var result = await api().call('GET', '/api/identity-providers/' + provider.id + '/external-identities/candidates'
            + (keyword ? '?keyword=' + encodeURIComponent(keyword) : ''));
        if (sequence !== searchSequence) {
            return;
        }
        var list = $('#sso-candidate-list').empty();
        if (!result.ok) {
            $('#sso-link-message').text(failureMessage(result));
            return;
        }
        var candidates = result.data || [];
        if (!candidates.length) {
            $('<div class="list-group-item bg-dark text-muted small"></div>').text(t('user.sso.modal.noCandidate')).appendTo(list);
        }
        candidates.forEach(function (candidate) {
            var current = !!selected && selected.id === candidate.id;
            var item = $('<button type="button" class="list-group-item list-group-item-action bg-dark text-light small" role="option"></button>')
                .text(userLabel(candidate.username, candidate.realName) + ' / ' + SES.i18n.e('userRole', candidate.role))
                .attr('aria-selected', current ? 'true' : 'false').toggleClass('active', current)
                .appendTo(list);
            item.on('click', function () { choose(candidate, item); });
            if (preselectUserId && candidate.id === preselectUserId) {
                choose(candidate, item);
            }
        });
    }

    /** @param row 登録し直す・承認し直す行（新しい登録なら null）。IdP の利用者ID と、有効なら利用者を選んだ状態で開く */
    function openModal(row) {
        selected = null;
        $('#sso-candidate-keyword').val(row && row.username && !row.userDeleted ? row.username : '');
        $('#sso-candidate-list').empty();
        $('#sso-link-subject').val(row ? row.subject || '' : '');
        $('#sso-link-email, #sso-link-reason').val('');
        $('#sso-link-message').text('');
        updateSelected();
        bootstrap.Modal.getOrCreateInstance(document.getElementById('ssoLinkModal')).show();
        search(row && !row.userDeleted ? row.userId : null);
    }

    async function submit() {
        var message = $('#sso-link-message').text('');
        if (!provider) {
            return;
        }
        if (!selected) {
            message.text(t('user.sso.modal.userRequired'));
            return;
        }
        var subject = $.trim($('#sso-link-subject').val());
        if (!subject) {
            message.text(t('user.sso.modal.subjectRequired'));
            return;
        }
        var administrator = administratorSelected();
        var reason = administrator ? $.trim($('#sso-link-reason').val()) : '';
        if (administrator && !reason) {
            message.text(t('error.adminOperation.reasonRequired'));
            return;
        }
        var email = $.trim($('#sso-link-email').val());
        var button = $('#sso-link-submit').prop('disabled', true);
        var result;
        try {
            result = await api().callWithStepUp('POST', '/api/identity-providers/' + provider.id + '/external-identities',
                { userId: selected.id, subject: subject, emailSnapshot: email || null, operationReason: administrator ? reason : null });
        } finally {
            button.prop('disabled', false);
        }
        if (result === null) {
            return;
        }
        if (!result.ok) {
            message.text(result.data === 'OPERATION_REASON_REQUIRED' ? t('error.adminOperation.reasonRequired') : failureMessage(result));
            return;
        }
        bootstrap.Modal.getOrCreateInstance(document.getElementById('ssoLinkModal')).hide();
        Toast.success(t('user.sso.link.saved'));
        loadLinks(1);
    }

    $(function () {
        $('#sso-tab').on('shown.bs.tab', function () {
            if (loaded) {
                return;
            }
            loaded = true;
            loadProviders();
        });
        $('#sso-provider-register-button').on('click', registerProvider);
        $('#sso-provider-select').on('change', function () {
            var id = $(this).val();
            provider = providers.find(function (item) { return String(item.id) === id; }) || provider;
            showProvider();
        });
        $('#sso-links-add').on('click', function () {
            if (enabled(provider)) {
                openModal(null);
            }
        });
        $('#sso-links-clear-filter').on('click', function () {
            filterUser = null;
            loadLinks(1);
        });
        $('#sso-candidate-keyword').on('input', function () {
            window.clearTimeout(searchTimer);
            searchTimer = window.setTimeout(function () { search(null); }, 300);
        });
        $('#sso-link-submit').on('click', submit);
    });
}(window, jQuery));
