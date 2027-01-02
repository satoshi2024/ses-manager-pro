let allMenus = [];

$(document).ready(function() {
    loadUsers();
    loadMenus();
    $('#mfa-reset-confirm').on('change', updateMfaResetSubmit);
    $('#mfa-reset-reason, #mfa-reset-remaining').on('input', updateMfaResetSubmit);
});

function loadUsers(page = 1) {
    const data = {
        current: page,
        size: 10,
        username: $('#searchUsername').val(),
        role: $('#searchRole').val(),
        status: $('#searchStatus').val()
    };

    $.ajax({
        url: '/api/users',
        method: 'GET',
        data: data,
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderUsers(res.data.records || res.data);
                if (res.data.total !== undefined) {
                    renderPagination(res.data, 'loadUsers');
                }
            } else {
                Toast.error(SES.i18n.t('common.msg.fetchFail'));
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('common.msg.networkError'));
            }
        }
    });
}

function renderPagination(pageData, loadFuncName) {
    const paginationContainer = $('#accounts-pane .card-footer');
    if (pageData.total === 0) {
        paginationContainer.html(`<div class="text-muted small ps-2">${SES.i18n.t('user.pagination.zero')}</div>`);
        return;
    }

    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);

    let html = `
        <div class="text-muted small ps-2">
            ${SES.i18n.t('user.pagination.info', { total: pageData.total, start: start, end: end })}
        </div>
        <nav aria-label="Page navigation">
            <ul class="pagination pagination-sm mb-0 pe-2">
    `;

    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="javascript:void(0)" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-left"></i></a></li>`;
    }

    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link bg-info border-info text-dark fw-bold" href="javascript:void(0)">${i}</a></li>`;
        } else {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${i})">${i}</a></li>`;
        }
    }

    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)"><i class="bi bi-chevron-right"></i></a></li>`;
    }

    html += `</ul></nav>`;
    paginationContainer.html(html);
}

// 一覧の「所属／紐付け」。engineerLinked は要員の行だけに付く（ほかのロールは null）。
// 要員マスタと紐付いていない要員アカウントは、ログインしても勤怠などを使えないため印で知らせる。
function affiliationText(user) {
    const badge = (label, hint) => `<span class="status-badge status-warning" title="${SES.escapeHtml(SES.i18n.t(hint))}">${SES.escapeHtml(SES.i18n.t(label))}</span>`;
    if (user.engineerLinked === false) {
        return badge('user.engineerLink.unlinked', 'user.engineerLink.unlinked.hint');
    }
    if (user.organizationMissing) {
        return badge('user.organization.missing', 'user.organization.missing.hint');
    }
    const names = user.engineerLinked ? [user.engineerName] : (user.organizationNames || []);
    return SES.escapeHtml(names.filter(Boolean).join('、') || '-');
}

function renderUsers(records) {
    const tbody = $('#user-table-body');
    tbody.empty();

    if (!records || records.length === 0) {
        tbody.append(`<tr><td colspan="7" class="text-center text-muted py-4">${SES.i18n.t('common.msg.noData')}</td></tr>`);
        return;
    }

    records.forEach(user => {
        const statusBadge = user.status === 1
            ? `<span class="status-badge status-success">${SES.i18n.t('user.status.active')}</span>`
            : `<span class="status-badge status-secondary">${SES.i18n.t('user.status.inactive')}</span>`;

        // 所属（営業・HR・マネージャー）か、紐付いた要員（要員）。足りない行は印で知らせる（#1601）。
        const affiliationCell = affiliationText(user);
        // 印だけの button にも名前を付ける（title と読み上げ。有効・無効の切替えは今の状態で文言を変える）
        const editLabel = SES.escapeHtml(SES.i18n.t('common.btn.edit'));
        const toggleLabel = SES.escapeHtml(SES.i18n.t(user.status === 1 ? 'user.btn.disable' : 'user.btn.enable'));
        const deleteLabel = SES.escapeHtml(SES.i18n.t('common.btn.delete'));
        // 本人の行は無効化・削除できない（サーバーでも拒否）。押してから汎用エラーになる前に無効化し、理由を title に出す（#1193）。
        const selfAccount = user.selfAccount === true;
        const selfDisableTitle = SES.escapeHtml(SES.i18n.t('error.user.selfDisable'));
        const selfDeleteTitle = SES.escapeHtml(SES.i18n.t('error.user.selfDelete'));
        const toggleDisabled = selfAccount && user.status === 1;
        // 削除の導線は server が API の許可の範囲で決める（緊急の口座の session で削除を許さない時は出さない。ENT-BREAKGLASS-UI B3）
        const deleteButton = document.getElementById('user-delete-available')
            ? `<button type="button" class="btn btn-outline-danger text-danger border-danger" ${selfAccount ? 'disabled' : `onclick="deleteUser(${user.id})"`} title="${selfAccount ? selfDeleteTitle : deleteLabel}" aria-label="${selfAccount ? selfDeleteTitle : deleteLabel}"><i class="bi bi-trash"></i></button>`
            : '';

        const tr = `
            <tr>
                <td class="ps-4 py-3 fw-bold text-light">${SES.escapeHtml(user.username)}</td>
                <td class="text-nowrap">${SES.escapeHtml(user.realName || '-')}</td>
                <td class="text-nowrap"><span class="status-badge status-primary">${SES.i18n.e('userRole', user.role)}</span></td>
                <td>${affiliationCell}</td>
                <td>${SES.escapeHtml(user.email || '-')}</td>
                <td>${statusBadge}</td>
                <td class="text-end pe-4">
<div class="d-flex flex-wrap justify-content-end align-items-center gap-1"><div class="btn-group btn-group-sm" role="group">
                        <button type="button" class="btn btn-outline-info text-info border-info" onclick="editUser(${user.id})" title="${editLabel}" aria-label="${editLabel}"><i class="bi bi-pencil"></i></button>
                        <button type="button" class="btn btn-outline-warning text-warning border-warning" data-username="${SES.escapeHtml(user.username)}" ${toggleDisabled ? 'disabled' : `onclick="toggleUserStatus(${user.id}, ${user.status}, this.dataset.username)"`} title="${toggleDisabled ? selfDisableTitle : toggleLabel}" aria-label="${toggleDisabled ? selfDisableTitle : toggleLabel}"><i class="bi bi-power"></i></button>
                        <button type="button" class="btn btn-outline-light text-light border-secondary" data-username="${SES.escapeHtml(user.username)}" onclick="openAccountSecurity(${user.id}, this.dataset.username)" title="${SES.escapeHtml(SES.i18n.t('user.security.button'))}" aria-label="${SES.escapeHtml(SES.i18n.t('user.security.button'))}"><i class="bi bi-person-lock"></i></button>
                        ${mfaResetButton(user)}
                        ${deleteButton}
                    </div>
                </div>
</td>
            </tr>
        `;
        tbody.append(tr);
    });
}

// 要員アカウントを作る時だけ、紐付ける要員を選べるようにする（#1601）。編集では要員詳細で行う。
function toggleUserEngineer() {
    const creating = !$('#user-id').val();
    const shown = creating && $('#user-role').val() === '要員';
    $('#user-engineer-area').toggleClass('d-none', !shown);
    $('#user-engineer').val('');
    if (shown) {
        loadUnlinkedEngineers();
    }
}

// 営業・HR・マネージャーを作る時だけ、主所属を選ばせる（#1601）。編集では組織管理で行う。
const STAFF_ROLES = ['営業', 'HR', 'マネージャー'];

function toggleUserOrganization() {
    const shown = !$('#user-id').val() && STAFF_ROLES.indexOf($('#user-role').val()) !== -1;
    $('#user-organization-area').toggleClass('d-none', !shown);
    if (!shown) {
        $('#user-organization').val('');
        return;
    }
    const select = document.getElementById('user-organization');
    if (select.options.length > 2) return;
    SES.api.get('/api/organizations').then(function (organizations) {
        if (select.options.length > 2) return;
        (organizations || []).forEach(function (organization) {
            const option = document.createElement('option');
            option.value = organization.id;
            option.textContent = organization.name;
            select.appendChild(option);
        });
    }).catch(function (error) { console.error(error); });
}

// 候補は、まだアカウントに紐付いていない要員（退社済みは一覧に出ない）。
function loadUnlinkedEngineers() {
    const select = document.getElementById('user-engineer');
    while (select.options.length > 1) {
        select.remove(1);
    }
    SES.api.get('/api/engineers', { accountLinked: false, size: 500 }).then(function (page) {
        while (select.options.length > 1) {
            select.remove(1);
        }
        ((page && page.records) || []).forEach(function (engineer) {
            const option = document.createElement('option');
            option.value = engineer.id;
            option.textContent = engineer.fullName || ('ID ' + engineer.id);
            select.appendChild(option);
        });
    }).catch(function (error) { console.error(error); });
}

// 作成しただけでは使えないアカウントについて、次にする設定と画面を伝える（#1601・#1589）。
function showNextStepAfterCreate(role, linked) {
    if (role === '管理者' || linked) {
        return;
    }
    const employee = role === '要員';
    Swal.fire({
        icon: 'info',
        title: SES.i18n.t('user.nextStep.title'),
        text: SES.i18n.t(employee ? 'user.nextStep.employee' : 'user.nextStep.staff'),
        showCancelButton: true,
        confirmButtonText: SES.i18n.t(employee ? 'user.nextStep.openEngineers' : 'user.nextStep.openOrganization'),
        cancelButtonText: SES.i18n.t('common.close')
    }).then(function (result) {
        if (result.isConfirmed) {
            window.location.href = employee ? '/engineer/list' : '/organization';
        }
    });
}

$(document).on('change', '#user-role', function () {
    toggleUserEngineer();
    toggleUserOrganization();
});

let userSaving = false; // 確認の途中の押し直しで二重に送らない（#1820）
let editingUserVersion = null; // 編集画面を開いた時の版（#1696）

function editUser(id) {
    $.ajax({
        url: '/api/users/' + id,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const user = res.data;
                editingUserVersion = user.version;
                $('#user-id').val(user.id);
                $('#user-username').val(user.username);
                $('#user-realName').val(user.realName);
                $('#user-role').val(user.role);
                toggleUserEngineer();
                toggleUserOrganization();
                $('#user-email').val(user.email);
                $('#user-password').val('');
                $('#user-password-required, #user-password-create-hint').hide();
                $('#user-password-hint').show();
                $('#user-modal-title-text').text(SES.i18n.t('user.modal.editTitle'));
                $('#user-save-button-text').text(SES.i18n.t('user.btn.update'));

                bootstrap.Modal.getOrCreateInstance(document.getElementById('userModal')).show();
            } else {
                Toast.error(SES.i18n.t('common.msg.fetchFail'));
            }
        }
    });
}

/**
 * 登録の前に、同じログインIDが使われていないかを調べる（#1820）。
 * 確認コードを入れた後で重複と分かるのを避けるための案内で、最終の判定はサーバーが行う。
 */
function findDuplicateUsername(username, id) {
    return new Promise(function (resolve) {
        $.ajax({
            url: '/api/users', method: 'GET', data: { username: username, current: 1, size: 100 },
            success: function (res) {
                const rows = res && res.code === 200 && res.data ? res.data.records || [] : [];
                resolve(rows.some(function (u) {
                    return String(u.id) !== String(id || '')
                        && String(u.username).toLowerCase() === username.toLowerCase();
                }));
            },
            error: function () { resolve(false); }
        });
    });
}

function saveUser() {
    const username = $('#user-username').val();
    if (!username) {
        Toast.error(SES.i18n.t('user.msg.loginIdRequired'));
        return;
    }
    if (!$('#user-role').val()) {
        Toast.error(SES.i18n.t('user.msg.roleRequired'));
        $('#user-role').focus();
        return;
    }

    const emailInput = document.getElementById('user-email');
    if (emailInput && emailInput.value && !emailInput.checkValidity()) {
        Toast.error(SES.i18n.t('error.user.email.invalid'));
        emailInput.focus();
        return;
    }

    const id = $('#user-id').val();
    // パスワードは server が要否を決める（設定コードで管理する利用者と SSO だけの利用者には不要）
    const password = $('#user-password').val();

    const data = {
        username: username,
        realName: $('#user-realName').val(),
        role: $('#user-role').val(),
        email: $('#user-email').val()
    };
    if (password) {
        data.password = password;
    }
    if (id) {
        data.id = parseInt(id);
        data.version = editingUserVersion;
    }
    const role = data.role;
    const engineerId = !id && role === '要員' ? $('#user-engineer').val() : '';
    if (engineerId) {
        data.engineerId = Number(engineerId);
    }
    const affiliating = !id && STAFF_ROLES.indexOf(role) !== -1;
    const organizationId = affiliating ? $('#user-organization').val() : '';
    if (affiliating && !organizationId) {
        Toast.error(SES.i18n.t('user.msg.organizationRequired'));
        $('#user-organization').focus();
        return;
    }
    const affiliated = affiliating && organizationId !== 'later';
    if (affiliated) {
        data.organizationId = Number(organizationId);
    }

    if (userSaving) return;
    userSaving = true;
    findDuplicateUsername(username, id).then(function (duplicate) {
        if (duplicate) {
            Toast.error(SES.i18n.t('user.msg.usernameDuplicate'));
            $('#user-username').focus();
            return;
        }
        // 新規登録は、確認コードを求める前に内容を見てもらう（#1844）
        return (id ? Promise.resolve(true) : confirmNewUser(data)).then(function (confirmed) {
            return confirmed ? submitUser(id, data, role, !!engineerId || affiliated) : undefined;
        });
    }).finally(function () { userSaving = false; });
}

/** 登録する内容の確認。パスワードの値は出さず、入れたかどうかだけを示す。 */
function confirmNewUser(data) {
    const t = SES.i18n.t;
    const rows = [
        ['user.label.loginId', data.username],
        ['user.table.name', data.realName],
        ['user.label.role', $('#user-role option:selected').text()],
        ['user.table.email', data.email],
        ['user.label.password', t.call(SES.i18n, data.password ? 'user.confirm.passwordSet' : 'user.confirm.passwordEmpty')]
    ];
    if (data.organizationId) rows.push(['user.organization.label', $('#user-organization option:selected').text()]);
    if (data.engineerId) rows.push(['user.engineer.label', $('#user-engineer option:selected').text()]);
    const body = rows.map(function (row) {
        return '<tr><th class="text-start text-nowrap pe-3">' + SES.escapeHtml(SES.i18n.t(row[0])) + '</th><td class="text-start text-break">'
            + SES.escapeHtml(row[1] || '-') + '</td></tr>';
    }).join('');
    return Swal.fire({
        title: SES.i18n.t('user.confirm.createTitle'),
        html: '<table class="table table-sm mb-0"><tbody>' + body + '</tbody></table>',
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('user.confirm.createButton'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then(function (result) { return !!result.isConfirmed; });
}

function submitUser(id, data, role, linked) {
    return adminOperation(function (reason) {
        return $.ajax({
            url: id ? '/api/users/' + id : '/api/users',
            method: id ? 'PUT' : 'POST',
            contentType: 'application/json',
            data: JSON.stringify(reason ? Object.assign({}, data, { operationReason: reason }) : data)
        });
    }).then(function (res) {
        if (!res) {
            return;
        }
        if (res.code === 200) {
            Toast.success(id ? SES.i18n.t('user.msg.updateSuccess') : SES.i18n.t('user.msg.registerSuccess'));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('userModal')).hide();
            $('#user-form')[0].reset();
            $('#user-id').val('');
            toggleUserEngineer();
            toggleUserOrganization();
            loadUsers(1);
            if (!id) {
                showNextStepAfterCreate(role, linked);
            }
        } else {
            Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
        }
    }, showUserError);
}

function showUserError(err) {
    console.error(err);
    Toast.error(err && err.responseJSON && err.responseJSON.message ? err.responseJSON.message : SES.i18n.t('common.msg.networkError'));
}

function toggleUserStatus(id, currentStatus, username) {
    const newStatus = currentStatus === 1 ? 0 : 1;
    // 無効化は確認なしで即座に止まっていたため、削除と同じく確認を挟む（#1193）。有効化は従来どおり。
    if (newStatus === 0) {
        Swal.fire({
            title: SES.i18n.t('user.confirm.disableTitle'),
            text: SES.i18n.t('user.confirm.disableMsg', [username || '']),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonColor: '#dc3545',
            cancelButtonColor: '#6c757d',
            confirmButtonText: SES.i18n.t('user.btn.disable'),
            cancelButtonText: SES.i18n.t('common.btn.cancel')
        }).then((result) => {
            if (result.isConfirmed) {
                toggleUserStatusConfirmed(id, newStatus);
            }
        });
        return;
    }
    toggleUserStatusConfirmed(id, newStatus);
}

function toggleUserStatusConfirmed(id, newStatus) {
    adminOperation(function (reason) {
        return $.ajax({
            url: '/api/users/' + id + '/status?status=' + newStatus,
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify({ operationReason: reason })
        });
    }).then(function (res) {
        if (!res) {
            return;
        }
        if (res.code === 200) {
            Toast.success(newStatus === 1 ? SES.i18n.t('user.msg.activateSuccess') : SES.i18n.t('user.msg.deactivateSuccess'));
            loadUsers();
        } else {
            Toast.error(res.message || SES.i18n.t('common.msg.updateFail'));
        }
    }, showUserError);
}

// 認証アプリの登録の解除（ENT-AUTH-D D4）。導線を出すかは server が API の許可の範囲で決める（bootstrap の session には出さず、緊急の口座の
// session にはその緊急の手続が解除を許す時だけ出す。UserPageController#mfaResetAvailable。ENT-BREAKGLASS-UI B3）。
function mfaResetButton(user) {
    if (!document.getElementById('mfa-reset-available')) {
        return '';
    }
    const label = SES.escapeHtml(SES.i18n.t('user.mfaReset.button'));
    return `<button type="button" class="btn btn-outline-secondary" title="${label}" aria-label="${label}" data-username="${SES.escapeHtml(user.username)}" data-self="${user.selfAccount === true}" onclick="openMfaReset(${user.id}, this.dataset.username, this.dataset.self === 'true')"><i class="bi bi-shield-x"></i></button>`;
}

let mfaResetConfigured = false;
// 自分の登録の解除は許すが、間違えて押した人が気づけるように窓の中で知らせる（#1818）
let mfaResetSelf = false;
// 解除すると緊急用の管理者の条件を割る時の「解除した後の数」（割らない時は null）。管理者が画面で確かめて再入力する
let mfaResetRemaining = null;
// 緊急用の管理者の最後の1名で、解除すると誰も緊急の口座でログインできなくなる時（server は必ず拒む: error.mfaReset.lastBreakGlass）。
// 先に「解除できない」と示して入力と送信を止め、「緊急の手続」の登録し直しへ案内する
let mfaResetBlocked = false;

function openMfaReset(id, username, self) {
    mfaResetSelf = self === true;
    mfaResetConfigured = false;
    mfaResetBlocked = false;
    $('#mfa-reset-form')[0].reset();
    $('#mfa-reset-user-id').val(id);
    $('#mfa-reset-target').text(username);
    $('#mfa-reset-state').text('');
    $('#mfa-reset-impact').addClass('d-none').text('');
    updateMfaResetSubmit();
    $.ajax({
        url: '/api/security/mfa/' + id + '/reset-impact',
        method: 'GET',
        success: function(res) {
            if (res.code !== 200 || !res.data) {
                Toast.error(res.message || SES.i18n.t('common.msg.fetchFail'));
                return;
            }
            renderMfaResetImpact(res.data);
            bootstrap.Modal.getOrCreateInstance(document.getElementById('mfaResetModal')).show();
        },
        error: function(err) {
            Toast.error(err.responseJSON && err.responseJSON.message ? err.responseJSON.message : SES.i18n.t('common.msg.networkError'));
        }
    });
}

function renderMfaResetImpact(impact) {
    mfaResetConfigured = impact.configured;
    const breaksStartup = !impact.unverifiable && impact.evaluated && impact.blocksStartup && impact.after < impact.before;
    mfaResetBlocked = breaksStartup && impact.after === 0;
    mfaResetRemaining = breaksStartup && !mfaResetBlocked ? impact.after : null;
    $('#mfa-reset-remaining').val('');
    $('#mfa-reset-remaining-group').toggleClass('d-none', mfaResetRemaining === null);
    const state = [];
    if (mfaResetSelf) {
        state.push(SES.i18n.t('user.mfaReset.self'));
    }
    if (!impact.configured) {
        state.push(SES.i18n.t('user.mfaReset.notConfigured'));
    }
    if (impact.administrator) {
        state.push(SES.i18n.t('user.mfaReset.administrator'));
    }
    $('#mfa-reset-state').text(state.join(' '));
    let message = '';
    if (impact.unverifiable) {
        message = SES.i18n.t('user.mfaReset.impactUnknown');
    } else if (mfaResetBlocked) {
        message = SES.i18n.t('user.mfaReset.lastBreakGlassBlocked');
    } else if (impact.evaluated && impact.after !== impact.before) {
        message = SES.i18n.t('user.mfaReset.impactBreakGlass').replace('{0}', impact.before)
            .replace('{1}', impact.after).replace('{2}', impact.required);
    } else if (impact.evaluated) {
        message = SES.i18n.t('user.mfaReset.impactNone');
    }
    $('#mfa-reset-impact').toggleClass('d-none', !message).text(message);
    $('#mfa-reset-reason').prop('disabled', mfaResetBlocked);
    $('#mfa-reset-confirm').prop('disabled', mfaResetBlocked);
    updateMfaResetSubmit();
}

function updateMfaResetSubmit() {
    const ready = !mfaResetBlocked && mfaResetConfigured && $('#mfa-reset-confirm').is(':checked') && $.trim($('#mfa-reset-reason').val()) !== ''
        && (mfaResetRemaining === null || $('#mfa-reset-remaining').val() === String(mfaResetRemaining));
    $('#mfa-reset-submit').prop('disabled', !ready);
}

function submitMfaReset() {
    const id = $('#mfa-reset-user-id').val();
    const reason = $.trim($('#mfa-reset-reason').val());
    if (!id || !reason || !$('#mfa-reset-confirm').is(':checked') || mfaResetBlocked) {
        return;
    }
    $('#mfa-reset-submit').prop('disabled', true);
    adminOperation(function () {
        return $.ajax({
            url: '/api/security/mfa/' + id + '/reset',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ reason: reason, confirmedRemaining: mfaResetRemaining === null ? null
                : Number($('#mfa-reset-remaining').val()) })
        });
    }).then(function (res) {
        if (res && res.code === 200) {
            bootstrap.Modal.getOrCreateInstance(document.getElementById('mfaResetModal')).hide();
            Toast.success(SES.i18n.t('user.mfaReset.success'));
        } else if (res) {
            Toast.error(res.message || SES.i18n.t('common.msg.updateFail'));
        }
    }, showUserError).then(updateMfaResetSubmit);
}

function deleteUser(id) {
    Swal.fire({
        title: SES.i18n.t('user.confirm.deleteTitle'),
        text: SES.i18n.t('user.confirm.deleteMsg'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.btn.delete'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/users/' + id,
                method: 'DELETE',
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('user.msg.deleteSuccess'));
                        loadUsers();
                    } else {
                        Toast.error(res.message || SES.i18n.t('common.msg.deleteFail'));
                    }
                },
                error: function(err) {
                    console.error(err);
                    Toast.error(err.responseJSON && err.responseJSON.message ? err.responseJSON.message : SES.i18n.t('error.networkError'));
                }
            });
        }
    });
}

function loadMenus() {
    $.ajax({
        url: '/api/role-menus/menus',
        method: 'GET',
        success: function(res) {
            if (res.code === 200) {
                allMenus = res.data || [];
                loadRoleMenus();
            }
        }
    });
}

function loadRoleMenus() {
    const role = $('#permissionRole').val();
    const isCurrent = () => $('#permissionRole').val() === role;
    // 付けても開けないメニュー（#1509）が分からないまま選ばせないよう、両方そろってから描画する
    $.when(
        $.ajax({ url: '/api/role-menus', method: 'GET', data: { role: role } }),
        $.ajax({ url: '/api/role-menus/unopenable', method: 'GET', data: { role: role } })
    ).done(function(menus, unopenable) {
        // 取得中にロールを切り替えた場合、前のロールの結果で描画しない
        if (!isCurrent()) return;
        if (menus[0].code === 200 && unopenable[0].code === 200) {
            renderRoleMenuCheckboxes(menus[0].data || [], unopenable[0].data || []);
        } else {
            Toast.error(SES.i18n.t('user.msg.permissionFetchFail'));
        }
    }).fail(function(err) {
        if (isCurrent() && (!err || !err.status)) Toast.error(SES.i18n.t('user.msg.permissionFetchFail'));
    });
}

// m_menu.menu_name は日本語固定のため、menu_key からサイドバーと同じ文言キーへ変換する（#676）。
// 未知のメニューはDBの名称をそのまま出す（追加時にここへ1行足す）。
const ROLE_MENU_LABEL_KEYS = {
    'acceptance': 'menu.acceptance', 'accounting-integration': 'menu.accounting',
    'ai': 'menu.ai.permission', 'ai-evaluation': 'menu.ai.evaluation',
    'analytics': 'menu.analytics', 'approval': 'menu.approval',
    'asset-management': 'menu.asset.management', 'audit-log': 'menu.auditLog',
    'batch-operations': 'menu.batchOperations', 'bp-availability': 'menu.bpAvailability',
    'bp-availability-ingestion': 'menu.bpAvailabilityIngestion', 'bp-company': 'menu.bpCompany',
    'candidate': 'menu.candidate', 'certification-learning-skill-gap': 'certGap.title',
    'compliance': 'menu.compliance', 'compliance-gate': 'compliance.gate.title',
    'contract': 'menu.contract', 'contract-document': 'menu.contractDocument',
    'crm-lead': 'menu.crm.lead', 'crm-opportunity': 'menu.crm.opportunity',
    'customer': 'menu.customer',
    'dashboard': 'menu.dashboard', 'digital-invoice': 'menu.digitalInvoice',
    'dispatch-management': 'dispatchMgmt.menu',
    'document-archive': 'menu.documentArchive', 'email': 'menu.email.template',
    'engineer': 'menu.engineer', 'engineerChangeRequests': 'menu.engineerChangeRequests',
    'expenseManagement': 'menu.expenseManagement',
    'file-quarantine': 'menu.fileQuarantine',
    'general-ledger': 'menu.section.generalLedger',
    'health-checkup': 'health.tab.checkups', 'health-doctor-interview': 'health.tab.interviews',
    'health-stress-check': 'health.tab.stress', 'health-worker': 'health.title',
    'interview': 'menu.interview', 'invoice': 'menu.invoice',
    'labor-contract-deadlines': 'laborDeadline.title',
    'leaveManagement': 'menu.leaveManagement', 'lifecycle': 'menu.lifecycle',
    'management-accounting': 'menu.management.accounting', 'management-copilot': 'menu.management.copilot',
    'management-report': 'menu.managementReport', 'monthly-closing': 'menu.monthlyClosing',
    'my-assets': 'menu.myAssetsAccounts', 'my-timesheet': 'menu.myTimesheet',
    'myCertificationLearningGap': 'myCertGap.title', 'myDashboard': 'menu.myDashboard',
    'myExpenses': 'menu.myExpenses', 'myLeave': 'menu.myLeave',
    'myLifecycle': 'menu.myLifecycle', 'myOneOnOnes': 'menu.myOneOnOnes',
    'myPayroll': 'menu.myPayroll', 'myProfile': 'menu.myProfile',
    'mySurveys': 'menu.mySurveys', 'myTreatmentStatements': 'menu.myTreatmentStatements', 'oneOnOneManagement': 'menu.oneOnOneManagement',
    'organization': 'menu.organization', 'payroll': 'menu.payroll',
    'portal-admin': 'portalAdmin.title',
    'privacy-retention': 'menu.privacyHolds', 'project': 'menu.project',
    'project-ingestion': 'menu.projectIngestion', 'proposal': 'menu.proposal',
    'quotation': 'menu.quotation', 'reconciliation': 'menu.reconciliation',
    'resume-ingestion': 'menu.resumeIngestion', 'sales-order': 'menu.salesOrder',
    'sales-performance': 'menu.salesPerformance', 'saved-views': 'productivity.savedview.title',
    'search': 'menu.globalSearch',
    'skill-tag': 'menu.skill', 'surveyManagement': 'menu.surveyManagement',
    'system-config': 'menu.system.config', 'tasks': 'productivity.task.title',
    'todo': 'menu.todo', 'user': 'menu.user',
    'work-calendar': 'menu.workCalendar', 'work-record': 'menu.workRecord'
};

// 画面の無いメニュー（#1276）。API の権限（/api/digital-invoices/**）は請求書の画面が使うため残し、
// 設定の一覧には出さない。割当ては保存のときにそのまま送り返す。
const SCREENLESS_MENU_KEYS = ['digital-invoice'];
let screenlessGrantedMenuIds = [];
let expectedRoleMenuIds = null; // 画面を開いた時の許可一覧（#1696）

function roleMenuLabel(menu) {
    const fallback = (menu.menuName || '').replace(/稼動/g, '稼働');
    const key = ROLE_MENU_LABEL_KEYS[menu.menuKey];
    return key ? SES.i18n.t(key, fallback) : fallback;
}

function renderRoleMenuCheckboxes(allowedKeys, unopenableKeys = []) {
    const container = $('#role-menu-checkboxes');
    container.empty();
    // 開いた時の許可一覧（画面の無いメニューも含む）を控え、保存時に比べさせる（#1696）。
    expectedRoleMenuIds = allMenus
        .filter(menu => allowedKeys.includes(menu.menuKey))
        .map(menu => menu.id);

    screenlessGrantedMenuIds = allMenus
        .filter(menu => SCREENLESS_MENU_KEYS.includes(menu.menuKey) && allowedKeys.includes(menu.menuKey))
        .map(menu => menu.id);
    allMenus.filter(menu => !SCREENLESS_MENU_KEYS.includes(menu.menuKey)).forEach(menu => {
        const granted = allowedKeys.includes(menu.menuKey);
        const checked = granted ? 'checked' : '';
        // このロールでは画面を開けないメニューは新しく付けさせない。すでに付いている行は自動で消さず、
        // 管理者が外せるようにだけしておく（外して保存すると、次からは選べない）。
        const unopenable = unopenableKeys.includes(menu.menuKey);
        const disabled = unopenable && !granted ? 'disabled' : '';
        const reasonId = `menu-reason-${menu.id}`;
        const reason = unopenable
            ? `<div class="form-text text-muted mt-0" id="${reasonId}">${SES.escapeHtml(SES.i18n.t('user.permission.menuUnopenable'))}</div>` : '';
        container.append(`
            <div class="form-check form-switch">
                <input class="form-check-input role-menu-checkbox" type="checkbox" role="switch" id="menu-${menu.id}" value="${menu.id}" ${checked} ${disabled}${unopenable ? ` data-unopenable="true" aria-describedby="${reasonId}"` : ''}>
                <label class="form-check-label text-light" for="menu-${menu.id}">${SES.escapeHtml(roleMenuLabel(menu))}</label>
                ${reason}
            </div>
        `);
    });
}

function saveRoleMenus() {
    const role = $('#permissionRole').val();
    const menuIds = screenlessGrantedMenuIds.slice();
    $('.role-menu-checkbox:checked').each(function() {
        menuIds.push(parseInt($(this).val()));
    });

    $.ajax({
        url: '/api/role-menus?role=' + encodeURIComponent(role),
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify({ menuIds: menuIds, expectedMenuIds: expectedRoleMenuIds }),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('user.msg.permissionSaveSuccess'));
                // サーバが強制追加するメニュー（skill-tag等）を含めた現在一覧を
                // 取り直して基準にする。送った一覧を基準にすると2回目が必ず409になる（#1696）。
                loadRoleMenus();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function(err) {
            console.error(err);
            // 409でもチェック状態（入力）はそのまま残す（#1696）。
            if (err && err.responseJSON && err.responseJSON.message) {
                Toast.error(err.responseJSON.message);
            } else if (!err || !err.status) {
                Toast.error(SES.i18n.t('common.msg.networkError'));
            }
        }
    });
}
