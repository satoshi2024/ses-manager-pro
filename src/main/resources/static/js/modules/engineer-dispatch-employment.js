/**
 * 要員詳細「派遣の雇用条件」欄（#1021）。
 * 編集は管理者・HR、マネージャーは参照のみ、営業にはカード自体を出さない
 * （templateのsec:authorizeと、API側のrole確認の両方で決まる）。
 * 無期／有期は雇用形態から推測せず、ここで明示登録された値だけを表示する。
 */
(function () {
    let engineerId = null;
    let canEdit = false;
    let itemsById = {};

    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    function load() {
        if (!document.getElementById('dispatch-employment-card')) {
            return;
        }
        const id = new URLSearchParams(window.location.search).get('id');
        if (!id) {
            return;
        }
        engineerId = id;
        $.ajax({
            url: '/api/engineers/' + engineerId + '/dispatch-employment',
            method: 'GET',
            success: function (res) {
                if (res.code === 200 && res.data) {
                    render(res.data);
                } else {
                    renderError(res.message);
                }
            },
            error: function (xhr) {
                renderError(xhr.responseJSON && xhr.responseJSON.message);
            }
        });
    }

    function renderError(message) {
        $('#dispatch-employment-list').html(
            '<li class="list-group-item bg-transparent text-muted small py-3 text-center">'
            + SES.escapeHtml(message || t('dispatchEmployment.loadFailed', '派遣の雇用条件の取得に失敗しました'))
            + '</li>');
    }

    function periodText(from, to) {
        return (from || '-') + ' 〜 ' + (to || '-');
    }

    function render(data) {
        canEdit = data.canEdit === true;
        const isBp = data.employmentType === 'BP';
        $('#dispatch-employment-bp').toggleClass('d-none', !isBp);
        $('#dispatch-employment-readonly').toggleClass('d-none', canEdit);
        $('#dispatch-employment-add').prop('disabled', !canEdit || isBp);

        const items = data.items || [];
        itemsById = {};
        items.forEach(function (item) { itemsById[item.id] = item; });
        if (items.length === 0) {
            $('#dispatch-employment-list').html(
                '<li class="list-group-item bg-transparent text-muted small py-3 text-center">'
                + SES.escapeHtml(t('dispatchEmployment.empty', '雇用条件はまだ登録されていません')) + '</li>');
            return;
        }
        $('#dispatch-employment-list').html(items.map(function (item) {
            const term = item.employmentTermType === 'FIXED_TERM'
                ? t('dispatchEmployment.term.fixedTerm', '有期')
                : t('dispatchEmployment.term.indefinite', '無期');
            let actions = '';
            if (canEdit) {
                actions = '<div class="text-nowrap ms-2">'
                    + '<button type="button" class="btn btn-sm btn-outline-primary py-0 px-2 me-1 tap-target-32" '
                    + 'title="' + SES.escapeHtml(t('common.edit', '編集')) + '" '
                    + 'onclick="openDispatchEmploymentModal(' + item.id + ')"><i class="bi bi-pencil"></i></button>'
                    + '<button type="button" class="btn btn-sm btn-outline-danger py-0 px-2 tap-target-32" '
                    + 'title="' + SES.escapeHtml(t('common.delete', '削除')) + '" '
                    + 'onclick="deleteDispatchEmployment(' + item.id + ')"><i class="bi bi-trash"></i></button>'
                    + '</div>';
            }
            const continuous = item.continuousEmploymentStartDate
                ? '<div class="small text-muted">' + SES.escapeHtml(t('dispatchEmployment.continuousFrom', '通算雇用の開始日'))
                    + ': ' + SES.escapeHtml(item.continuousEmploymentStartDate) + '</div>'
                : '';
            return '<li class="list-group-item bg-transparent border-dark d-flex justify-content-between align-items-start">'
                + '<div>'
                + '<span class="badge bg-secondary me-2">' + SES.escapeHtml(term) + '</span>'
                + '<span class="text-light small">' + SES.escapeHtml(t('dispatchEmployment.employmentPeriod', '雇用期間'))
                + ': ' + SES.escapeHtml(periodText(item.employmentStartDate, item.employmentEndDate)) + '</span>'
                + '<div class="small text-muted">' + SES.escapeHtml(t('dispatchEmployment.validPeriod', '適用期間'))
                + ': ' + SES.escapeHtml(periodText(item.validFrom, item.validTo)) + '</div>'
                + continuous
                + '</div>' + actions + '</li>';
        }).join(''));
    }

    window.openDispatchEmploymentModal = function (id) {
        const item = id != null ? itemsById[id] : null;
        $('#dispatch-employment-modal-title').text(item
            ? t('dispatchEmployment.modal.title.edit', '派遣の雇用条件の変更')
            : t('dispatchEmployment.modal.title.new', '派遣の雇用条件の追加'));
        $('#de-id').val(item ? item.id : '');
        $('#de-version').val(item && item.version != null ? item.version : '');
        $('#de-termType').val(item ? item.employmentTermType : '');
        $('#de-employmentStartDate').val(item ? (item.employmentStartDate || '') : '');
        $('#de-employmentEndDate').val(item ? (item.employmentEndDate || '') : '');
        $('#de-continuousEmploymentStartDate').val(item ? (item.continuousEmploymentStartDate || '') : '');
        $('#de-validFrom').val(item ? (item.validFrom || '') : '');
        $('#de-validTo').val(item ? (item.validTo || '') : '');
        syncEmploymentEndRequired();
        new bootstrap.Modal(document.getElementById('dispatchEmploymentModal')).show();
    };

    // 有期だけ雇用期間の終了日を必須にする（無期は空にする。サーバでも同じ検証をする）。
    function syncEmploymentEndRequired() {
        const fixedTerm = $('#de-termType').val() === 'FIXED_TERM';
        $('#de-employmentEndDate').prop('required', fixedTerm).prop('disabled', !fixedTerm);
        if (!fixedTerm) {
            $('#de-employmentEndDate').val('');
        }
    }

    window.saveDispatchEmployment = function () {
        const id = $('#de-id').val();
        const val = function (selector) {
            const v = $(selector).val();
            return v !== '' && v != null ? v : null;
        };
        const payload = {
            employmentTermType: val('#de-termType'),
            employmentStartDate: val('#de-employmentStartDate'),
            employmentEndDate: val('#de-employmentEndDate'),
            continuousEmploymentStartDate: val('#de-continuousEmploymentStartDate'),
            validFrom: val('#de-validFrom'),
            validTo: val('#de-validTo'),
            version: val('#de-version') != null ? parseInt(val('#de-version'), 10) : null
        };
        $.ajax({
            url: '/api/engineers/' + engineerId + '/dispatch-employment' + (id ? '/' + id : ''),
            method: id ? 'PUT' : 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance(document.getElementById('dispatchEmploymentModal')).hide();
                    Toast.success(t('dispatchEmployment.msg.saved', '派遣の雇用条件を保存しました'));
                    load();
                } else {
                    Toast.error(res.message || t('dispatchEmployment.saveFailed', '派遣の雇用条件の保存に失敗しました'));
                }
            },
            error: function (xhr) {
                Toast.error((xhr.responseJSON && xhr.responseJSON.message)
                    || t('dispatchEmployment.saveFailed', '派遣の雇用条件の保存に失敗しました'));
            }
        });
    };

    window.deleteDispatchEmployment = function (id) {
        Swal.fire({
            title: t('dispatchEmployment.confirm.deleteTitle', '雇用条件を削除しますか'),
            text: t('dispatchEmployment.confirm.deleteMsg', 'この期間の雇用条件の記録が無くなります。よろしいですか。'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonColor: '#dc3545',
            confirmButtonText: t('common.delete', '削除'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        }).then(function (result) {
            if (!result.isConfirmed) {
                return;
            }
            $.ajax({
                url: '/api/engineers/' + engineerId + '/dispatch-employment/' + id
                    + '?version=' + encodeURIComponent(itemsById[id].version),
                method: 'DELETE',
                success: function (res) {
                    if (res.code === 200) {
                        Toast.success(t('dispatchEmployment.msg.deleted', '派遣の雇用条件を削除しました'));
                        load();
                    } else {
                        Toast.error(res.message || t('dispatchEmployment.deleteFailed', '派遣の雇用条件の削除に失敗しました'));
                    }
                },
                error: function (xhr) {
                    Toast.error((xhr.responseJSON && xhr.responseJSON.message)
                        || t('dispatchEmployment.deleteFailed', '派遣の雇用条件の削除に失敗しました'));
                }
            });
        });
    };

    $(document).ready(function () {
        $('#de-termType').on('change', syncEmploymentEndRequired);
        load();
    });
})();
