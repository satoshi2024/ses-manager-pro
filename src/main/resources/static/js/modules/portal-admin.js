/**
 * ポータル管理画面JS（/portal-admin。B1）。
 * 組織/user/招待/session/アクセスログ/利用規約を管理する。
 * 既存モジュールと同じパターン（SES.api + Toast + SES.i18n）。
 */
(function () {
    'use strict';

    function t(key) {
        return SES.i18n.t(key, key);
    }

    function esc(value) {
        return String(value == null ? '' : value)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    // 種別・状態は内部コードから表示名へ変換する（#679）
    function portalTypeLabel(type) {
        return type === 'BP' ? t('portalAdmin.orgs.typeBp') : t('portalAdmin.orgs.typeCustomer');
    }

    function portalStatusBadge(status) {
        if (status === 'ACTIVE') return '<span class="status-badge status-success text-nowrap">' + esc(t('portalAdmin.status.active')) + '</span>';
        if (status === 'SUSPENDED') return '<span class="status-badge status-danger text-nowrap">' + esc(t('portalAdmin.status.suspended')) + '</span>';
        return '<span class="status-badge status-secondary text-nowrap">' + esc(status || '-') + '</span>';
    }

    function portalDateTime(val) {
        if (!val) return '—';
        return String(val).replace('T', ' ').substring(0, 16);
    }

    function reportError(error, fallback) {
        console.error(error);
        Toast.error(SES.errorText(error, fallback));
    }

    let selectedOrgId = null;

    // 書込み（組織作成・停止・招待・規約発行等）は管理者のみ（#1194）。営業には参照だけ出す。
    function canAdminPortal() {
        return $('#portalAdminCanLinkEngineer').length > 0;
    }

    // ===== 組織 =====
    function renderOrgTable(orgs) {
        const rows = orgs.map(function (org) {
            const typeLabel = portalTypeLabel(org.type);
            const actions = '<div class="d-flex flex-wrap justify-content-end align-items-center gap-1">'
                + '<button type="button" class="btn btn-sm btn-outline-info" data-org-id="' + org.id + '" title="' + esc(t('portalAdmin.orgs.showUsers')) + '" aria-label="' + esc(t('portalAdmin.orgs.showUsers')) + '">'
                + t('portalAdmin.orgs.users') + '</button>'
                + (canAdminPortal() ? '<button type="button" class="btn btn-sm btn-outline-warning" data-org-status="' + org.id + '" title="' + esc(t('portalAdmin.orgs.changeStatus')) + '" aria-label="' + esc(t('portalAdmin.orgs.changeStatus')) + '">'
                + (org.status === 'ACTIVE' ? t('portalAdmin.orgs.suspend') : t('portalAdmin.orgs.resume')) + '</button>' : '') + '</div>';
            return '<tr><td>' + org.id + '</td><td>' + esc(org.organizationName || '—')
                + '</td><td class="text-nowrap">' + typeLabel + '</td><td class="text-nowrap">' + portalStatusBadge(org.status)
                + '</td><td class="text-end tabular-nums">' + esc(org.userCount == null ? 0 : org.userCount) + '</td><td class="text-end">' + actions + '</td></tr>';
        }).join('');
        $('#orgTableBody').html(rows || '<tr><td colspan="6" class="text-center text-muted">'
            + t('portalAdmin.empty') + '</td></tr>');
        $('[data-org-id]').on('click', function () {
            selectedOrgId = $(this).data('org-id');
            loadUsers(selectedOrgId);
        });
        $('[data-org-status]').on('click', function () {
            const orgId = $(this).data('org-status');
            Swal.fire({
                title: t('portalAdmin.orgs.statusConfirm'),
                icon: 'warning',
                showCancelButton: true,
                confirmButtonText: t('common.btn.confirm')
            }).then(function (result) {
                if (!result.isConfirmed) {
                    return;
                }
                // 現在の状態を取得して反転
                SES.api.get('/api/portal-admin/orgs?current=1&size=100').then(function (data2) {
                    const org = (data2.records || []).find(function (o) { return o.id === orgId; });
                    const next = org && org.status === 'ACTIVE' ? 'SUSPENDED' : 'ACTIVE';
                    return SES.api.put('/api/portal-admin/orgs/' + orgId + '/status', { status: next });
                }).then(function () {
                    Toast.success(t('common.msg.saved'));
                    loadOrgs();
                }).catch(function (error) {
                    reportError(error, t('common.msg.saveFail'));
                });
            });
        });
    }

    function renderOrgOptions(orgs) {
        const options = orgs.map(function (org) {
            const typeLabel = portalTypeLabel(org.type);
            return '<option value="' + org.id + '">' + esc(org.organizationName || ('#' + org.id))
                + esc(SES.i18n.t('portalAdmin.orgs.typeSuffix', [typeLabel]))
                + ' (#' + esc(org.id) + ')</option>';
        }).join('');
        $('#invitationOrgId').html('<option value="">' + t('portalAdmin.invitations.org') + '</option>' + options);
    }

    function loadOrgs(options) {
        const opts = options || {};
        return SES.api.get('/api/portal-admin/orgs?current=1&size=100').then(function (data) {
            const orgs = data.records || [];
            renderOrgTable(orgs);
            if (opts.syncOptions !== false) {
                renderOrgOptions(orgs);
            }
            if (opts.syncSessionUsers) {
                loadSessionUserOptions(orgs);
            }
            return orgs;
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
            return [];
        });
    }

    function loadUsers(orgId) {
        SES.api.get('/api/portal-admin/orgs/' + orgId + '/users?current=1&size=100').then(function (data) {
            const rows = (data.records || []).map(function (user) {
                const mfa = user.mfaEnabledAt ? t('portalAdmin.users.mfaEnabled') : t('portalAdmin.users.mfaNotConfigured');
                const actions = '<div class="d-flex flex-wrap justify-content-end align-items-center gap-1">'
                    + (canAdminPortal() ? '<button type="button" class="btn btn-sm btn-outline-warning" data-user-status="' + user.id + '" title="' + esc(t('portalAdmin.users.changeStatus')) + '" aria-label="' + esc(t('portalAdmin.users.changeStatus')) + '">'
                    + (user.status === 'ACTIVE' ? t('portalAdmin.users.suspend') : t('portalAdmin.users.resume'))
                    + '</button>'
                    + '<button type="button" class="btn btn-sm btn-outline-danger" data-user-mfa="' + user.id + '" title="' + esc(t('portalAdmin.users.mfaResetTitle')) + '" aria-label="' + esc(t('portalAdmin.users.mfaResetTitle')) + '">'
                    + t('portalAdmin.users.mfaReset') + '</button>'
                    + '<button type="button" class="btn btn-sm btn-outline-info" data-user-password-reset="' + user.id + '" title="' + esc(t('portalAdmin.users.passwordResetTitle')) + '" aria-label="' + esc(t('portalAdmin.users.passwordResetTitle')) + '">'
                    + t('portalAdmin.users.passwordReset') + '</button>' : '')
                    + (canLinkEngineer()
                        ? '<button type="button" class="btn btn-sm btn-outline-info" data-user-engineer-link="' + user.id
                            + '" data-user-email="' + esc(user.email) + '" title="' + esc(t('portalAdmin.engineerLink.manage')) + '" aria-label="' + esc(t('portalAdmin.engineerLink.manage')) + '">'
                            + t('portalAdmin.engineerLink.open') + '</button>'
                        : '')
                    + '</div>';
                return '<tr><td>' + user.id + '</td><td>' + esc(user.email) + '</td><td class="text-nowrap">' + portalStatusBadge(user.status)
                    + '</td><td class="text-nowrap">' + mfa + '</td><td class="text-nowrap">' + esc(portalDateTime(user.lastLoginAt)) + '</td><td class="text-end">' + actions + '</td></tr>';
            }).join('');
            $('#userTableBody').html(rows || '<tr><td colspan="6" class="text-center text-muted">'
                + t('portalAdmin.empty') + '</td></tr>');
            $('[data-user-status]').on('click', function () {
                const userId = $(this).data('user-status');
                SES.api.get('/api/portal-admin/orgs/' + orgId + '/users?current=1&size=100').then(function (data2) {
                    const user = (data2.records || []).find(function (u) { return u.id === userId; });
                    const next = user && user.status === 'ACTIVE' ? 'SUSPENDED' : 'ACTIVE';
                    return SES.api.put('/api/portal-admin/users/' + userId + '/status', { status: next });
                }).then(function () {
                        Toast.success(t('common.msg.saved'));
                        loadUsers(orgId);
                }).catch(function (error) {
                    reportError(error, t('common.msg.saveFail'));
                });
            });
            $('[data-user-mfa]').on('click', function () {
                const userId = $(this).data('user-mfa');
                Swal.fire({
                    title: t('portalAdmin.users.mfaResetConfirm'),
                    icon: 'warning',
                    showCancelButton: true,
                    confirmButtonText: t('common.btn.confirm')
                }).then(function (result) {
                    if (!result.isConfirmed) {
                        return;
                    }
                    SES.api.post('/api/portal-admin/users/' + userId + '/mfa-reset').then(function () {
                        Toast.success(t('common.msg.saved'));
                        loadUsers(orgId);
                    }).catch(function (error) {
                        reportError(error, t('common.msg.saveFail'));
                    });
                });
            });
            $('[data-user-password-reset]').on('click', function () {
                const userId = $(this).data('user-password-reset');
                Swal.fire({
                    title: t('portalAdmin.users.passwordResetConfirm'),
                    icon: 'question',
                    showCancelButton: true,
                    confirmButtonText: t('common.btn.confirm')
                }).then(function (result) {
                    if (!result.isConfirmed) {
                        return;
                    }
                    SES.api.post('/api/portal-admin/users/' + userId + '/password-reset').then(function () {
                        Toast.success(t('portalAdmin.users.passwordResetSent'));
                    }).catch(function (error) {
                        reportError(error, t('common.msg.saveFail'));
                    });
                });
            });
            $('[data-user-engineer-link]').on('click', function () {
                openEngineerLinks($(this).data('user-engineer-link'), $(this).data('user-email'));
            });
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
        });
    }

    // ===== 要員との紐付け（管理者のみ。退社時の自動処理は紐付け済みのポータルユーザーだけが対象: NF01 Q-10） =====
    function canLinkEngineer() {
        return $('#portalAdminCanLinkEngineer').length > 0;
    }

    /** 要員は番号の手入力ではなく氏名で選ばせる（#1746）。候補は要員一覧と同じ可視範囲。 */
    function loadEngineerLinkOptions() {
        const select = $('#engineerLinkEngineerId');
        if (select.find('option').length > 1) return;
        SES.api.get('/api/autocomplete/engineer-options').then(function (options) {
            (options || []).forEach(function (option) {
                select.append($('<option>').val(option.id).text((option.name || '') + ' (#' + option.id + ')'));
            });
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
        });
    }

    function openEngineerLinks(portalUserId, email) {
        $('#engineerLinkPortalUserId').val(portalUserId);
        $('#engineerLinkPortalUserLabel').text('#' + portalUserId + ' ' + (email || ''));
        $('#engineerLinkEngineerId').val('');
        loadEngineerLinkOptions();
        loadEngineerLinks(portalUserId);
        bootstrap.Modal.getOrCreateInstance(document.getElementById('engineerLinkModal')).show();
    }

    function loadEngineerLinks(portalUserId) {
        SES.api.get('/api/portal-admin/users/' + portalUserId + '/engineer-links').then(function (links) {
            const rows = (links || []).map(function (link) {
                const engineer = '#' + esc(link.engineerId) + (link.engineerName ? ' ' + esc(link.engineerName) : '');
                const state = link.active ? t('portalAdmin.engineerLink.active') : t('portalAdmin.engineerLink.released');
                const action = link.active
                    ? '<button type="button" class="btn btn-sm btn-outline-warning" data-engineer-link-release="' + link.id
                        + '" title="' + esc(t('portalAdmin.engineerLink.releaseTitle')) + '" aria-label="' + esc(t('portalAdmin.engineerLink.releaseTitle')) + '">' + t('portalAdmin.engineerLink.release') + '</button>'
                    : '';
                return '<tr><td>' + engineer + '</td><td>' + state + '</td><td>' + esc(portalDateTime(link.linkedAt))
                    + '</td><td class="text-end">' + action + '</td></tr>';
            }).join('');
            $('#engineerLinkTableBody').html(rows || '<tr><td colspan="4" class="text-center text-muted">'
                + t('portalAdmin.engineerLink.none') + '</td></tr>');
            $('[data-engineer-link-release]').on('click', function () {
                const linkId = $(this).data('engineer-link-release');
                Swal.fire({
                    title: t('portalAdmin.engineerLink.releaseConfirm'),
                    icon: 'warning',
                    showCancelButton: true,
                    confirmButtonText: t('common.btn.confirm')
                }).then(function (result) {
                    if (!result.isConfirmed) {
                        return;
                    }
                    SES.api.post('/api/portal-admin/engineer-links/' + linkId + '/release').then(function () {
                        Toast.success(t('common.msg.saved'));
                        loadEngineerLinks(portalUserId);
                    }).catch(function (error) {
                        reportError(error, t('common.msg.saveFail'));
                    });
                });
            });
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
        });
    }

    function registerEngineerLink() {
        const portalUserId = $('#engineerLinkPortalUserId').val();
        const engineerId = parseInt($('#engineerLinkEngineerId').val(), 10);
        if (!portalUserId || !engineerId) {
            Toast.warning(t('portalAdmin.engineerLink.engineerRequired'));
            return;
        }
        SES.api.post('/api/portal-admin/users/' + portalUserId + '/engineer-links', { engineerId: engineerId })
            .then(function (link) {
                Toast.success(t('common.msg.saved'));
                if (link && link.engineerResigned) {
                    // 退社完了後の紐付けは完了時の自動処理が遡って行われないため、停止の要否を管理者へ促す（要確認）
                    Toast.warning(t('portalAdmin.engineerLink.resignedWarning'));
                }
                $('#engineerLinkEngineerId').val('');
                loadEngineerLinks(portalUserId);
            }).catch(function (error) {
                reportError(error, t('common.msg.saveFail'));
            });
    }

    // ===== 招待 =====
    function invitationStatusLabel(status) {
        const labels = {
            ACTIVE: t('portalAdmin.invitations.status.active'),
            USED: t('portalAdmin.invitations.status.used'),
            EXPIRED: t('portalAdmin.invitations.status.expired'),
            CANCELLED: t('portalAdmin.invitations.status.cancelled')
        };
        return labels[status] || status || '-';
    }

    function loadInvitations() {
        SES.api.get('/api/portal-admin/invitations?current=1&size=100').then(function (data) {
            const rows = (data.records || []).map(function (inv) {
                const roleLabel = inv.role === 'ADMIN'
                    ? t('portalAdmin.invitations.roleAdmin') : t('portalAdmin.invitations.roleMember');
                const company = inv.organizationName
                    ? esc(inv.organizationName) + ' <span class="text-muted small">' + esc(portalTypeLabel(inv.orgType)) + '</span>'
                    : '—';
                // 取消は有効な招待だけ、送り直しは有効・期限切れの招待だけに出す（#1200）
                let actions = '';
                if (canAdminPortal() && (inv.status === 'ACTIVE' || inv.status === 'EXPIRED')) {
                    actions = '<div class="d-flex flex-wrap justify-content-end align-items-center gap-1">'
                        + '<button type="button" class="btn btn-sm btn-outline-info" data-invitation-resend="' + inv.id + '">'
                        + t('portalAdmin.invitations.resend') + '</button>'
                        + (inv.status === 'ACTIVE'
                            ? '<button type="button" class="btn btn-sm btn-outline-warning" data-invitation-cancel="' + inv.id + '">'
                                + t('portalAdmin.invitations.cancel') + '</button>'
                            : '')
                        + '</div>';
                }
                return '<tr><td>' + company + '</td><td>' + esc(inv.email) + '</td><td>' + esc(roleLabel)
                    + '</td><td class="text-nowrap">' + esc(invitationStatusLabel(inv.status))
                    + '</td><td class="text-nowrap">' + esc(portalDateTime(inv.expiresAt))
                    + '</td><td class="text-end">' + actions + '</td></tr>';
            }).join('');
            $('#invitationTableBody').html(rows || '<tr><td colspan="6" class="text-center text-muted">'
                + t('portalAdmin.empty') + '</td></tr>');
            $('[data-invitation-cancel]').on('click', function () {
                const invitationId = $(this).data('invitation-cancel');
                Swal.fire({
                    title: t('portalAdmin.invitations.cancelConfirm'),
                    icon: 'warning',
                    showCancelButton: true,
                    confirmButtonText: t('common.btn.confirm')
                }).then(function (result) {
                    if (!result.isConfirmed) {
                        return;
                    }
                    SES.api.post('/api/portal-admin/invitations/' + invitationId + '/cancel').then(function () {
                        Toast.success(t('common.msg.saved'));
                        loadInvitations();
                    }).catch(function (error) {
                        reportError(error, t('common.msg.saveFail'));
                    });
                });
            });
            $('[data-invitation-resend]').on('click', function () {
                const invitationId = $(this).data('invitation-resend');
                Swal.fire({
                    title: t('portalAdmin.invitations.resendConfirm'),
                    icon: 'question',
                    showCancelButton: true,
                    confirmButtonText: t('common.btn.confirm')
                }).then(function (result) {
                    if (!result.isConfirmed) {
                        return;
                    }
                    SES.api.post('/api/portal-admin/invitations/' + invitationId + '/resend').then(function () {
                        Toast.success(t('common.msg.saved'));
                        loadInvitations();
                    }).catch(function (error) {
                        reportError(error, t('common.msg.saveFail'));
                    });
                });
            });
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
        });
    }

    /** portalユーザー選択肢。session照会でID直打ちにしない。 */
    async function loadSessionUserOptions(preloadedOrgs) {
        try {
            let orgs = preloadedOrgs;
            if (!Array.isArray(orgs)) {
                const orgData = await SES.api.get('/api/portal-admin/orgs', { current: 1, size: 100 });
                orgs = orgData.records || [];
            }
            if (!orgs.length) return;

            const responses = await Promise.all(orgs.map(function (org) {
                return SES.api.get('/api/portal-admin/orgs/' + org.id + '/users', { current: 1, size: 100 });
            }));
            const seen = {};
            let options = '<option value="">' + esc(t('portalAdmin.sessions.selectUser')) + '</option>';
            responses.forEach(function (userData) {
                (userData.records || []).forEach(function (user) {
                    if (seen[user.id]) return;
                    seen[user.id] = true;
                    options += '<option value="' + user.id + '">' + esc(user.email || ('#' + user.id)) + ' (#' + esc(user.id) + ')</option>';
                });
            });
            $('#sessionUserId').html(options);
        } catch (error) {
            reportError(error, t('common.msg.fetchFail'));
        }
    }

    // ===== session =====
    function loadSessions() {
        const userId = $('#sessionUserId').val();
        if (!userId) {
            return;
        }
        SES.api.get('/api/portal-admin/users/' + userId + '/sessions').then(function (data) {
            const rows = (data || []).map(function (s) {
                return '<tr><td>' + s.id + '</td><td>' + esc(portalDateTime(s.issuedAt)) + '</td><td>' + esc(portalDateTime(s.lastSeenAt))
                    + '</td><td>' + esc(portalDateTime(s.expiresAt)) + '</td><td>' + esc(s.userAgent || '') + '</td>'
                    + '<td>' + (canAdminPortal() ? '<button type="button" class="btn btn-sm btn-outline-danger" data-session-revoke="' + s.id
                    + '" title="' + esc(t('portalAdmin.sessions.revokeTitle')) + '" aria-label="' + esc(t('portalAdmin.sessions.revokeTitle')) + '">'
                    + t('portalAdmin.sessions.revoke') + '</button>' : '') + '</td></tr>';
            }).join('');
            $('#sessionTableBody').html(rows || '<tr><td colspan="6" class="text-center text-muted">'
                + t('portalAdmin.empty') + '</td></tr>');
            $('[data-session-revoke]').on('click', function () {
                const sessionId = $(this).data('session-revoke');
                const userLabel = $('#sessionUserId option:selected').text().trim() || ('#' + userId);
                SES.util.confirm(
                    SES.i18n.t('portalAdmin.sessions.revokeConfirm', [userLabel, sessionId],
                        '「' + userLabel + '」のセッション（#' + sessionId
                            + '）を失効させますか？その端末はすぐにログアウトされます。'),
                    function () {
                        SES.api.post('/api/portal-admin/users/' + userId + '/sessions/revoke',
                            { sessionId: sessionId }).then(function () {
                            Toast.success(t('common.msg.saved'));
                            loadSessions();
                        }).catch(function (error) {
                            reportError(error, t('common.msg.saveFail'));
                        });
                    },
                    { title: t('portalAdmin.sessions.revokeTitle'),
                      confirmButtonText: t('portalAdmin.sessions.revoke'),
                      confirmButtonColor: '#dc3545' });
            });
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
        });
    }

    // ===== アクセスログ =====
    /** 対象の表示（種別の表示名＋業務番号。番号が無ければ種別名だけにし、末尾に区切りを残さない）。 */
    function portalLogTarget(log) {
        if (!log.targetType) {
            return '—';
        }
        const typeLabel = SES.i18n.t('portalAdmin.logs.targetType.' + log.targetType, log.targetType);
        if (log.targetNumber) {
            return typeLabel + ' ' + log.targetNumber;
        }
        return log.targetId != null ? typeLabel + ' #' + log.targetId : typeLabel;
    }

    function loadLogs() {
        SES.api.get('/api/portal-admin/access-logs?current=1&size=100').then(function (data) {
            const rows = (data.records || []).map(function (log) {
                // #536: 組織は会社名と種別、操作・対象は表示名と業務番号で出す（内部コード・内部IDをそのまま出さない）
                const orgTypeLabel = log.orgType ? SES.i18n.t('portalAdmin.logs.orgType.' + log.orgType, log.orgType) : '';
                const orgCell = log.organizationName
                    ? esc(log.organizationName) + (orgTypeLabel ? ' <span class="text-muted small">' + esc(orgTypeLabel) + '</span>' : '')
                    : esc(orgTypeLabel || '—');
                const actionLabel = log.action ? SES.i18n.t('portalAdmin.logs.action.' + log.action, log.action) : '—';
                return '<tr><td>' + esc(portalDateTime(log.createdAt)) + '</td><td>' + esc(log.email)
                    + '</td><td>' + orgCell + '</td><td>' + esc(actionLabel)
                    + '</td><td>' + esc(portalLogTarget(log)) + '</td></tr>';
            }).join('');
            $('#logTableBody').html(rows || '<tr><td colspan="5" class="text-center text-muted">'
                + t('portalAdmin.empty') + '</td></tr>');
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
        });
    }

    // ===== 利用規約 =====
    function loadTerms() {
        SES.api.get('/api/portal-admin/terms').then(function (data) {
            $('#termsCurrent').text(t('portalAdmin.terms.current') + ': ' + (data.version || ''));
            // 現行本文を編集の起点にする。本文未登録の旧版は既定本文を出す（#1204）
            $('#termsBody').val(data.body != null ? data.body : (data.defaultBody || ''));
            const rows = (data.history || []).map(function (row) {
                return '<tr><td>' + esc(row.version) + '</td><td class="text-nowrap">'
                    + esc(portalDateTime(row.publishedAt)) + '</td><td style="white-space: pre-wrap;">'
                    + esc(row.body || '') + '</td></tr>';
            }).join('');
            $('#termsHistoryTableBody').html(rows || '<tr><td colspan="3" class="text-center text-muted">'
                + t('portalAdmin.empty') + '</td></tr>');
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
        });
    }

    // ===== 組織作成の会社選択（#1195: 番号直打ちをやめ、名前で検索して選ぶ） =====
    let orgCreateSelected = null; // {id, name}
    let orgCreateCandidates = [];

    function setOrgCreateSelected(selected) {
        orgCreateSelected = selected;
        const box = document.getElementById('orgCreateSelected');
        const confirm = document.getElementById('orgCreateConfirmButton');
        if (selected) {
            // 確定前に、どの会社の入口を作るのか会社名で示す（番号の取り違え防止）。
            box.textContent = SES.i18n.t('portalAdmin.orgs.selectedCompany',
                [portalTypeLabel($('#orgCreateType').val()), selected.name]);
            box.classList.remove('d-none');
            confirm.disabled = false;
        } else {
            box.textContent = '';
            box.classList.add('d-none');
            confirm.disabled = true;
        }
    }

    function loadOrgCreateCandidates() {
        const type = $('#orgCreateType').val();
        setOrgCreateSelected(null);
        $('#orgCreateTarget').val('');
        orgCreateCandidates = [];
        const request = type === 'BP'
            ? SES.api.get('/api/bp-companies/autocomplete')
            : SES.api.get('/api/autocomplete/customer-options');
        return request.then(function (rows) {
            orgCreateCandidates = (rows || []).map(function (row) {
                return { id: row.id, value: type === 'BP' ? row.legalName : row.name };
            }).filter(function (row) { return row.id != null && row.value; });
            const input = document.getElementById('orgCreateTarget');
            SES.autocomplete.attach(input, {
                items: orgCreateCandidates,
                onSelect: function (item) {
                    setOrgCreateSelected({ id: item.id, name: item.value });
                }
            });
        }).catch(function (error) {
            reportError(error, t('common.msg.fetchFail'));
        });
    }

    $(function () {
        $('#userTableBody').html('<tr><td colspan="6" class="text-center text-muted py-4">' + esc(t('portalAdmin.users.hint')) + '</td></tr>');
        loadOrgs({ syncOptions: true, syncSessionUsers: true });
        loadInvitations();
        loadLogs();
        loadTerms();

        // #921: 組織を作成は他モーダルと同じ Bootstrap モーダルで開く（O2: キャンセル左・確定右）
        // #1195: 会社は番号ではなく名前で検索して候補から選ぶ。選ぶまで確定できない。
        $('#orgCreateButton').on('click', function () {
            $('#orgCreateType').val('CUSTOMER');
            loadOrgCreateCandidates();
            bootstrap.Modal.getOrCreateInstance(document.getElementById('orgCreateModal')).show();
        });

        $('#orgCreateType').on('change', loadOrgCreateCandidates);

        // 選択後に文字を書き換えたら選択を取り消す（表示名と送信先がずれないように）。
        $('#orgCreateTarget').on('input', function () {
            if (orgCreateSelected && $(this).val() !== orgCreateSelected.name) {
                setOrgCreateSelected(null);
            }
        });

        $('#orgCreateConfirmButton').on('click', function () {
            const type = $('#orgCreateType').val();
            if (!orgCreateSelected || $('#orgCreateTarget').val() !== orgCreateSelected.name) {
                Toast.warning(t('portalAdmin.orgs.companyRequired'));
                return;
            }
            const body = type === 'BP'
                ? {type: type, bpCompanyId: orgCreateSelected.id}
                : {type: type, customerId: orgCreateSelected.id};
            SES.api.post('/api/portal-admin/orgs', body).then(function () {
                bootstrap.Modal.getOrCreateInstance(document.getElementById('orgCreateModal')).hide();
                Toast.success(t('common.msg.saved'));
                loadOrgs({ syncOptions: true });
            }).catch(function (error) {
                reportError(error, t('common.msg.saveFail'));
            });
        });

        $('#invitationForm').on('submit', function (event) {
            event.preventDefault();
            SES.api.post('/api/portal-admin/orgs/' + $('#invitationOrgId').val() + '/invitations',
                {
                    email: $('#invitationEmail').val().trim(),
                    role: $('#invitationRole').val()
                }).then(function () {
                Toast.success(t('common.msg.saved'));
                $('#invitationEmail').val('');
                loadInvitations();
            }).catch(function (error) {
                reportError(error, t('common.msg.saveFail'));
            });
        });

        $('#sessionLoadButton').on('click', loadSessions);

        $('#engineerLinkForm').on('submit', function (event) {
            event.preventDefault();
            registerEngineerLink();
        });

        $('#termsPublishButton').on('click', function () {
            SES.api.put('/api/portal-admin/terms',
                { version: $('#termsVersion').val(), body: $('#termsBody').val() }).then(function () {
                Toast.success(t('common.msg.saved'));
                $('#termsVersion').val('');
                loadTerms();
            }).catch(function (error) {
                reportError(error, t('common.msg.saveFail'));
            });
        });

        $('a[data-bs-toggle="tab"]').on('shown.bs.tab', function (event) {
            const target = $(event.target).attr('data-bs-target');
            if (target === '#tab-logs') { loadLogs(); }
            if (target === '#tab-invitations') { loadInvitations(); }
            if (target === '#tab-terms') { loadTerms(); }
        });
    });
})();
