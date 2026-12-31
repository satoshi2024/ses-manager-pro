// 利用者管理の「権限グループの割当て」タブ（管理者だけ）
(function (window, $) {
    'use strict';

    var PAGE_SIZE = 20;
    var currentPage = 1;
    var loaded = false;
    var groups = [];
    var rows = {};
    var editing = null;

    /** 既定の権限グループの表示名（4言語）。DB の名称は日本語だけなので、画面では key から引く。 */
    var GROUP_NAME_KEYS = {
        'role-admin': 'permissionGroup.name.admin',
        'role-sales': 'permissionGroup.name.sales',
        'role-hr': 'permissionGroup.name.hr',
        'role-manager': 'permissionGroup.name.manager',
        'role-member': 'permissionGroup.name.member',
        'privacy-admin': 'permissionGroup.name.privacyAdmin',
        'health-officer': 'permissionGroup.name.healthOfficer',
        'stress-check-operator': 'permissionGroup.name.stressCheckOperator',
        'gl-viewer': 'permissionGroup.name.glViewer'
    };
    /** 役割ごとの既定の権限グループ。 */
    var DEFAULT_GROUP_KEYS = {
        '管理者': 'role-admin', '営業': 'role-sales', 'HR': 'role-hr', 'マネージャー': 'role-manager', '要員': 'role-member'
    };
    var PRIVACY_ADMIN = 'privacy-admin';
    var HEALTH_KEYS = ['health-officer', 'stress-check-operator'];
    var GL_VIEWER = 'gl-viewer';

    function t(key) {
        return SES.i18n.t(key);
    }

    function esc(value) {
        return SES.escapeHtml(value);
    }

    function failed(xhr) {
        Toast.error((xhr && xhr.responseJSON && xhr.responseJSON.message) || t('common.msg.networkError'));
    }

    function groupName(group) {
        return GROUP_NAME_KEYS[group.groupKey] ? t(GROUP_NAME_KEYS[group.groupKey]) : (group.groupName || group.groupKey);
    }

    function groupById(id) {
        return groups.find(function (group) { return String(group.id) === String(id); });
    }

    function names(ids) {
        return (ids || []).map(function (id) {
            var group = groupById(id);
            return group ? groupName(group) : t('permissionGroup.unknown');
        });
    }

    // ---------- 一覧 ----------

    function loadGroups() {
        return $.get('/api/permission-groups').done(function (res) {
            if (res.code === 200) { groups = res.data || []; }
        }).fail(failed);
    }

    function loadCount() {
        $.get('/api/permission-groups/privacy-administrators').done(function (res) {
            if (res.code !== 200) { return; }
            renderCount(res.data);
        }).fail(failed);
    }

    function renderCount(data) {
        var box = $('#privacyAdministratorCount').removeClass('alert-secondary alert-success alert-warning');
        if (!data.available) {
            box.addClass('alert-secondary').text(t('permissionGroup.privacy.unavailable'));
        } else if (!data.verifiable) {
            box.addClass('alert-warning').text(t('permissionGroup.privacy.unverifiable'));
        } else if (data.reason === 'IDP_UNREGISTERED') {
            box.addClass('alert-warning').text(t('permissionGroup.privacy.idpUnregistered'));
        } else {
            box.addClass(data.satisfied ? 'alert-success' : 'alert-warning')
                .text(SES.i18n.t('permissionGroup.privacy.count', [data.count, data.required]));
        }
    }

    // 失敗しても数秒のお知らせだけで終わらせず、表の中に「もう一度」を残す（#1455）。
    function showLoadFailed(page) {
        $('#permissionGroupPagination').empty();
        SES.listLoadError.show('#permissionGroupTableBody', 5, function () { start(page); });
    }

    // グループ名が無いと割当てが読めないため、一覧より先にグループを読む。
    function start(page) {
        $('#permissionGroupTableBody').html('<tr><td colspan="5" class="text-center text-muted py-4">'
            + esc(t('common.loading')) + '</td></tr>');
        if (groups.length) { load(page); return; }
        loadGroups().always(function () {
            if (groups.length) { load(page); } else { showLoadFailed(page); }
        });
    }

    function load(page) {
        currentPage = page || 1;
        $.get('/api/permission-groups/assignments', {
            current: currentPage, size: PAGE_SIZE,
            keyword: $('#permissionGroupKeyword').val(), role: $('#permissionGroupRole').val()
        }).done(function (res) {
            if (res.code !== 200) { Toast.error(res.message); showLoadFailed(currentPage); return; }
            render(res.data);
        }).fail(function (xhr) { failed(xhr); showLoadFailed(currentPage); });
    }

    function render(data) {
        rows = {};
        var records = data.records || [];
        var body = $('#permissionGroupTableBody');
        if (!records.length) {
            body.html('<tr><td colspan="5" class="text-center text-muted py-4">' + esc(t('common.msg.noData')) + '</td></tr>');
        } else {
            body.html(records.map(function (row) {
                rows[row.userId] = row;
                var assigned = names(row.groupIds).map(function (name) {
                    return '<span class="badge bg-secondary me-1">' + esc(name) + '</span>';
                }).join('') || '<span class="text-warning">' + esc(t('permissionGroup.none')) + '</span>';
                var inactive = row.status === 1 ? '' : ' <span class="badge bg-dark">' + esc(t('user.status.inactive')) + '</span>';
                var action = '<button type="button" class="btn btn-sm btn-outline-info" data-user-id="' + row.userId + '">'
                        + '<i class="bi bi-pencil me-1"></i>' + esc(t('permissionGroup.change')) + '</button>'
                        + (row.self ? ' <span class="small text-muted">' + esc(t('permissionGroup.selfHealthOnly')) + '</span>' : '');
                return '<tr><td class="ps-4">' + esc(row.username) + inactive + '</td><td>' + esc(row.realName || '-') + '</td><td>'
                    + esc(SES.i18n.e('userRole', row.role)) + '</td><td>' + assigned + '</td><td class="text-end pe-4">' + action + '</td></tr>';
            }).join(''));
        }
        var total = Number(data.total || 0);
        $('#permissionGroupPagination').html('<div class="text-muted small ps-2">' + esc(SES.i18n.t('permissionGroup.total', [total]))
            + '</div><nav id="permissionGroupPages"></nav>');
        SES.pagination.render('permissionGroupPages', Number(data.current || 1), Math.max(1, Math.ceil(total / PAGE_SIZE)), load);
    }

    // ---------- 変更 ----------

    /** この役割の利用者に選べるか。役割の既定のグループと、管理者の「個人情報の管理」、独自に作ったグループだけ。 */
    function selectable(group, role) {
        if (group.groupKey === PRIVACY_ADMIN) { return role === '管理者'; }
        if (HEALTH_KEYS.indexOf(group.groupKey) >= 0) { return role !== '要員'; }
        // 会計帳簿のメニューは管理者・マネージャーだけに付くため、他の役割では効かない（#1683）。
        if (group.groupKey === GL_VIEWER) { return role === '管理者' || role === 'マネージャー'; }
        return !GROUP_NAME_KEYS[group.groupKey] || DEFAULT_GROUP_KEYS[role] === group.groupKey;
    }

    function openEdit(row) {
        editing = row;
        $('#permissionGroupUser').text((row.realName || '') + ' (' + row.username + ') / ' + SES.i18n.e('userRole', row.role));
        $('#permissionGroupOptions').html(groups.map(function (group) {
            var assigned = (row.groupIds || []).some(function (id) { return String(id) === String(group.id); });
            // 選べないグループでも、今割り当てられているものは外せるように出す。
            var enabled = selectable(group, row.role) || assigned;
            // 会計閲覧は役割で効かない組合せを隠さず、選べない理由を出す（#1683）。
            var glRestricted = group.groupKey === GL_VIEWER && !selectable(group, row.role);
            if (!enabled && !glRestricted) { return ''; }
            var isDefault = DEFAULT_GROUP_KEYS[row.role] === group.groupKey;
            return '<div class="form-check"><input class="form-check-input permission-group-option" type="checkbox" id="permissionGroup-'
                + group.id + '" value="' + group.id + '" data-group-key="' + esc(group.groupKey) + '"' + (assigned ? ' checked' : '')
                + (glRestricted && !assigned ? ' disabled' : '') + '>'
                + '<label class="form-check-label" for="permissionGroup-' + group.id + '">' + esc(groupName(group))
                + (isDefault ? ' <span class="badge bg-info text-dark">' + esc(t('permissionGroup.default')) + '</span>' : '')
                + (glRestricted ? ' <span class="text-warning small">' + esc(t('permissionGroup.glViewer.roleRestriction')) + '</span>' : '')
                + '</label></div>';
        }).join(''));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('permissionGroupModal')).show();
    }

    function selected() {
        return $('.permission-group-option:checked').map(function () { return Number($(this).val()); }).get();
    }

    function modal() {
        return bootstrap.Modal.getOrCreateInstance(document.getElementById('permissionGroupModal'));
    }

    function save() {
        if (!editing) { return; }
        var row = editing;
        var ids = selected();
        if (!ids.length) { Toast.error(t('permissionGroup.required')); return; }
        var stressGroup = groups.find(function (g) { return g.groupKey === 'stress-check-operator'; });
        var addingStress = stressGroup && ids.indexOf(Number(stressGroup.id)) >= 0
            && (row.groupIds || []).map(Number).indexOf(Number(stressGroup.id)) < 0;
        if (addingStress && !window.__stressOperatorConfirmation) {
            // Bootstrapの窓を開いたままSweetAlert2を出すと、focus trapが入力位置を
            // 後ろの窓へ戻して「指名の理由」に打てない（#1327）。先に窓を閉じる。
            modal().hide();
            Swal.fire({
                title: t('permissionGroup.stressOperator.confirmTitle'),
                html: '<div class="text-start"><p>' + esc(t('permissionGroup.stressOperator.confirmBody')) + '</p>'
                    + '<label class="form-check"><input class="form-check-input" type="checkbox" id="stressOperatorConfirmed"> '
                    + esc(t('permissionGroup.stressOperator.noPersonnelAuthority')) + '</label>'
                    + '<label class="form-label mt-2">' + esc(t('permissionGroup.stressOperator.reason')) + '</label>'
                    + '<input class="form-control" id="stressOperatorReason"></div>',
                showCancelButton: true,
                confirmButtonText: t('common.btn.save'),
                cancelButtonText: t('common.btn.cancel'),
                preConfirm: function () {
                    var confirmed = document.getElementById('stressOperatorConfirmed').checked;
                    var reason = document.getElementById('stressOperatorReason').value.trim();
                    if (!confirmed || !reason) { Swal.showValidationMessage(t('permissionGroup.stressOperator.required')); return false; }
                    return {confirmed: confirmed, reason: reason};
                }
            }).then(function (answer) {
                if (!answer.isConfirmed) { modal().show(); return; }
                window.__stressOperatorConfirmation = answer.value;
                save();
                window.__stressOperatorConfirmation = null;
            });
            return;
        }
        var stressConfirmation = window.__stressOperatorConfirmation;
        modal().hide();
        Swal.fire({
            title: t('permissionGroup.confirm.title'),
            html: '<div class="text-start"><p>' + esc(row.realName || row.username) + '</p><p>'
                + esc(SES.i18n.t('permissionGroup.confirm.before', [names(row.groupIds).join(', ') || t('permissionGroup.none')])) + '</p><p>'
                + esc(SES.i18n.t('permissionGroup.confirm.after', [names(ids).join(', ')])) + '</p><p>'
                + esc(t('permissionGroup.help.logout')) + '</p></div>',
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('common.btn.save'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (answer) {
            if (!answer.isConfirmed) { modal().show(); return; }
            // 対象が管理者なら、server が求めた時に確認と理由を入れてやり直す（user-security.js の adminOperation。ENT-AUTH-E）
            var send = function (reason) {
                var body = {groupIds: ids, expectedGroupIds: row.groupIds || []};
                if (stressConfirmation) {
                    body.stressOperatorConfirmed = stressConfirmation.confirmed;
                    body.stressOperatorReason = stressConfirmation.reason;
                }
                if (reason) { body.operationReason = reason; }
                return $.ajax({
                    url: '/api/permission-groups/users/' + row.userId, method: 'PUT', contentType: 'application/json',
                    data: JSON.stringify(body)
                });
            };
            (window.adminOperation ? window.adminOperation(send) : send(null)).then(function (res) {
                if (!res) { modal().show(); return; }
                if (res.code !== 200) { Toast.error(res.message); modal().show(); return; }
                Toast.success(t('permissionGroup.saved'));
                load(currentPage);
                loadCount();
            }, function (xhr) { failed(xhr); modal().show(); });
        });
    }

    $(function () {
        $('#permission-groups-tab').on('shown.bs.tab', function () {
            if (loaded) { return; }
            loaded = true;
            loadCount();
            start(1);
        });
        $('#permissionGroupSearchForm').on('submit', function (e) { e.preventDefault(); load(1); });
        $('#permissionGroupTableBody').on('click', 'button[data-user-id]', function () {
            var row = rows[$(this).attr('data-user-id')];
            if (row) { openEdit(row); }
        });
        $('#permissionGroupOptions').on('change', '.permission-group-option', function () {
            // 「個人情報の管理」と「管理者（標準）」はどちらか一方で足りる（使える機能は同じ。#1017）ため、選んだ方だけを残す。
            if (!this.checked) { return; }
            var key = $(this).attr('data-group-key');
            var opposite = key === PRIVACY_ADMIN ? 'role-admin' : (key === 'role-admin' ? PRIVACY_ADMIN : null);
            if (opposite) { $('.permission-group-option[data-group-key="' + opposite + '"]').prop('checked', false); }
        });
        $('#permissionGroupSave').on('click', save);
    });
}(window, jQuery));
