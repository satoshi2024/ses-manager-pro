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
        // 雇入れ時の待遇明示書は、雇用している会社が渡す。BP の要員では作らせない（#1735）
        $('#hiring-treatment-bp').toggleClass('d-none', !isBp);
        $('#hiring-treatment-generate').prop('disabled', !canEdit || isBp);
        // 労働条件台帳（#1257）と食い違う項目をこちらの画面にも出す。自動で上書きしない。
        $.ajax({
            url: '/api/labor-conditions?engineerId=' + encodeURIComponent(engineerId),
            method: 'GET',
            success: function (res) {
                const diffs = (res && res.data && res.data.dispatchDifferences) || [];
                // 項目コード（termType等）をそのまま出さず、労働条件カードと同じ
                // 項目名に直す。こちらのカードでは相手が労働条件だと分かる文にする（#1330）。
                $('#dispatch-employment-labor-difference')
                    .toggleClass('d-none', diffs.length === 0)
                    .text(diffs.length ? t('laborCondition.laborDifference',
                        '労働条件と食い違う項目があります') + ': '
                        + diffs.map(function (name) {
                            return t('laborCondition.' + name, name);
                        }).join('、') : '');
            }
        });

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
            const agreementTarget = item.agreementTargetFlag != null
                ? '<div class="small text-muted">' + SES.escapeHtml(t('dispatchEmployment.agreementTargetFlag', '協定対象派遣労働者か否か'))
                    + ': ' + SES.escapeHtml(item.agreementTargetFlag === 1
                        ? t('dispatchEmployment.agreementTarget.yes', '協定対象である')
                        : t('dispatchEmployment.agreementTarget.no', '協定対象でない')) + '</div>'
                : '';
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
                + continuous + agreementTarget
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
        ['salaryRaiseFlag', 'retirementAllowanceFlag', 'bonusFlag', 'agreementTargetFlag'].forEach(function (key) {
            $('#de-' + key).val(item && item[key] != null ? String(item[key]) : '');
        });
        ['wageDeterminationDetail', 'leaveDetail', 'complaintHandlingDetail', 'explanationContactDetail']
            .forEach(function (key) {
                $('#de-' + key).val(item ? (item[key] || '') : '');
            });
        loadLaborAgreementOptions(item ? item.laborAgreementId : null);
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
            salaryRaiseFlag: val('#de-salaryRaiseFlag') != null ? parseInt(val('#de-salaryRaiseFlag'), 10) : null,
            retirementAllowanceFlag: val('#de-retirementAllowanceFlag') != null ? parseInt(val('#de-retirementAllowanceFlag'), 10) : null,
            bonusFlag: val('#de-bonusFlag') != null ? parseInt(val('#de-bonusFlag'), 10) : null,
            wageDeterminationDetail: val('#de-wageDeterminationDetail'),
            leaveDetail: val('#de-leaveDetail'),
            complaintHandlingDetail: val('#de-complaintHandlingDetail'),
            explanationContactDetail: val('#de-explanationContactDetail'),
            agreementTargetFlag: val('#de-agreementTargetFlag') != null ? parseInt(val('#de-agreementTargetFlag'), 10) : null,
            laborAgreementId: val('#de-laborAgreementId') != null ? parseInt(val('#de-laborAgreementId'), 10) : null,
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

    // 対象となる労使協定の選択肢（管理者・HRだけが取得できる）。
    function loadLaborAgreementOptions(selectedId) {
        const select = $('#de-laborAgreementId');
        select.find('option:not(:first)').remove();
        $.ajax({
            url: '/api/dispatch-management/labor-agreements',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200 || !res.data) {
                    return;
                }
                res.data.forEach(function (agreement) {
                    const label = (agreement.dispatchOfficeName || '')
                        + ' ' + (agreement.validFrom || '') + ' 〜 ' + (agreement.validTo || '');
                    select.append($('<option></option>').val(agreement.id).text(label.trim()));
                });
                if (selectedId != null) {
                    select.val(String(selectedId));
                }
            }
        });
    }

    // ===== 雇入れ時の待遇明示書（#1026。契約が無くても作れる） =====
    function loadHiringTreatmentStatements() {
        if (!document.getElementById('hiring-treatment-card') || !engineerId) {
            return;
        }
        $.ajax({
            url: '/api/engineers/' + engineerId + '/hiring-treatment-statements',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    renderHiringTreatmentStatements(res.data || []);
                }
            }
        });
    }

    function renderHiringTreatmentStatements(items) {
        if (!items.length) {
            $('#hiring-treatment-list').html(
                '<li class="list-group-item bg-transparent text-muted small py-3 text-center">'
                + SES.escapeHtml(t('hiringTreatmentStatement.empty', '雇入れ時の明示書はまだ交付されていません')) + '</li>');
            return;
        }
        $('#hiring-treatment-list').html(items.map(function (item) {
            const confirmed = item.confirmedAt
                ? SES.escapeHtml(t('cpp.document.confirmedAt', '受領確認')) + ': ' + SES.escapeHtml(String(item.confirmedAt).replace('T', ' ').slice(0, 16))
                : '<button type="button" class="btn btn-sm btn-outline-success py-0 px-2 tap-target-32" onclick="confirmHiringTreatmentStatement('
                    + item.id + ')">' + SES.escapeHtml(t('cpp.document.confirm', '受領確認')) + '</button>';
            return '<li class="list-group-item bg-transparent border-dark d-flex justify-content-between align-items-start">'
                + '<div><span class="text-light small">' + SES.escapeHtml(item.deliveredAt ? String(item.deliveredAt).replace('T', ' ').slice(0, 16) : '-')
                + '</span><div class="small text-muted">' + confirmed + '</div></div>'
                + '<button type="button" class="btn btn-sm btn-outline-secondary py-0 px-2 tap-target-32" onclick="downloadHiringTreatmentStatement('
                + item.id + ')"><i class="bi bi-download"></i></button></li>';
        }).join(''));
    }

    /** 明示書は交付の記録として残るため、渡し方を選んで確かめてから作る（#1735）。 */
    window.generateHiringTreatmentStatement = function () {
        const options = ['PORTAL', 'EMAIL', 'PAPER', 'FAX', 'OTHER'].map(function (method) {
            return '<option value="' + method + '">' + SES.escapeHtml(t('cpp.document.method.' + method, method)) + '</option>';
        }).join('');
        Swal.fire({
            title: t('hiringTreatmentStatement.confirm.title', '明示書を生成して渡しますか？'),
            html: '<p class="small">' + SES.escapeHtml(t('hiringTreatmentStatement.confirm.text',
                    '実行すると、明示書と交付の記録が残ります。渡し方を選んでください。')) + '</p>'
                + '<label class="form-label small" for="swalHiringDeliveryMethod">'
                + SES.escapeHtml(t('cpp.document.method', '交付方法')) + '</label>'
                + '<select id="swalHiringDeliveryMethod" class="form-select">' + options + '</select>',
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: t('hiringTreatmentStatement.btn.generate', '明示書を生成して渡す'),
            cancelButtonText: t('common.cancel', 'キャンセル'),
            preConfirm: function () { return document.getElementById('swalHiringDeliveryMethod').value; },
            ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
        }).then(function (result) {
            if (result.isConfirmed && result.value) requestHiringTreatmentStatement(result.value);
        });
    };

    function requestHiringTreatmentStatement(deliveryMethod) {
        const button = $('#hiring-treatment-generate').prop('disabled', true);
        $.ajax({
            url: '/api/engineers/' + engineerId + '/hiring-treatment-statements/generate',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ documentType: 'HIRING_TREATMENT_STATEMENT', deliveryMethod: deliveryMethod }),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(t('hiringTreatmentStatement.msg.generated', '雇入れ時の待遇明示書を生成しました'));
                    loadHiringTreatmentStatements();
                } else {
                    Toast.error(res.message || t('dispatchEmployment.loadFailed', '取得に失敗しました'));
                }
            },
            error: function (xhr) {
                Toast.error((xhr.responseJSON && xhr.responseJSON.message)
                    || t('dispatchEmployment.loadFailed', '取得に失敗しました'));
            },
            complete: function () { button.prop('disabled', false); }
        });
    }

    // #1092: 契約の帳票と同じく、受け取った日とメモを入れてから記録する。
    window.confirmHiringTreatmentStatement = function (deliveryId) {
        $('#hiring-treatment-confirm-delivery-id').val(deliveryId);
        const today = new Date();
        $('#hiring-treatment-confirm-received-date').val(today.getFullYear() + '-' + String(today.getMonth() + 1).padStart(2, '0') + '-' + String(today.getDate()).padStart(2, '0'));
        $('#hiring-treatment-confirm-note').val('');
        new bootstrap.Modal(document.getElementById('hiring-treatment-confirm-modal')).show();
    };

    window.submitConfirmHiringTreatmentStatement = function () {
        const deliveryId = $('#hiring-treatment-confirm-delivery-id').val();
        $.ajax({
            url: '/api/engineers/' + engineerId + '/hiring-treatment-statements/' + deliveryId + '/confirm',
            method: 'POST',
            data: {
                receivedDate: $('#hiring-treatment-confirm-received-date').val() || null,
                note: $('#hiring-treatment-confirm-note').val() || null
            },
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance(
                        document.getElementById('hiring-treatment-confirm-modal')).hide();
                    loadHiringTreatmentStatements();
                } else {
                    Toast.error(res.message || t('dispatchEmployment.loadFailed', '取得に失敗しました'));
                }
            },
            error: function (xhr) {
                Toast.error((xhr.responseJSON && xhr.responseJSON.message)
                    || t('dispatchEmployment.loadFailed', '取得に失敗しました'));
                loadHiringTreatmentStatements();
            }
        });
    };

    window.downloadHiringTreatmentStatement = function (deliveryId) {
        window.open('/api/engineers/' + engineerId + '/hiring-treatment-statements/' + deliveryId + '/download', '_blank');
    };

    // ===== 待遇の説明の記録（#1026。追記専用、訂正は新しい行） =====
    let explanationsById = {};

    function loadTreatmentExplanations() {
        if (!document.getElementById('treatment-explanation-card') || !engineerId) {
            return;
        }
        $.ajax({
            url: '/api/engineers/' + engineerId + '/treatment-explanations',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    renderTreatmentExplanations(res.data || []);
                }
            }
        });
    }

    function renderTreatmentExplanations(items) {
        explanationsById = {};
        // 訂正は1つの記録に1件だけ。訂正済みの記録には訂正ボタンを出さない。
        const correctedIds = {};
        items.forEach(function (item) {
            explanationsById[item.id] = item;
            if (item.correctionOfId != null) correctedIds[item.correctionOfId] = true;
        });
        if (!items.length) {
            $('#treatment-explanation-list').html(
                '<li class="list-group-item bg-transparent text-muted small py-3 text-center">'
                + SES.escapeHtml(t('treatmentExplanation.empty', '説明の記録はまだありません')) + '</li>');
            return;
        }
        $('#treatment-explanation-list').html(items.map(function (item) {
            const correction = item.correctionOfId != null
                ? '<span class="badge bg-warning text-dark me-2">'
                    + SES.escapeHtml(t('treatmentExplanation.correctionOf', '訂正（元の記録 #{0}）')
                        .replace('{0}', item.correctionOfId)) + '</span>'
                : '';
            const material = item.materialDocumentId
                ? ' <button type="button" class="btn btn-sm btn-outline-secondary py-0 px-2 tap-target-32" onclick="downloadTreatmentExplanationMaterial('
                    + item.materialDocumentId + ')"><i class="bi bi-file-earmark"></i></button>'
                : '';
            return '<li class="list-group-item bg-transparent border-dark d-flex justify-content-between align-items-start">'
                + '<div>' + correction
                + '<span class="text-light small">' + SES.escapeHtml(t('treatmentExplanation.requestedDate', '求められた日'))
                + ': ' + SES.escapeHtml(item.requestedDate || '-') + '</span>'
                + '<div class="small text-muted">' + SES.escapeHtml(t('treatmentExplanation.explainedDate', '説明した日'))
                + ': ' + SES.escapeHtml(item.explainedDate || '-')
                + (item.explainerName ? ' / ' + SES.escapeHtml(item.explainerName) : '') + material + '</div>'
                + (item.content ? '<div class="small text-muted">' + SES.escapeHtml(item.content) + '</div>' : '')
                + (item.correctionReason ? '<div class="small text-muted">'
                    + SES.escapeHtml(t('treatmentExplanation.correctionReason', '訂正の理由')) + ': '
                    + SES.escapeHtml(item.correctionReason) + '</div>' : '')
                + '</div>'
                + (correctedIds[item.id] ? ''
                    : '<button type="button" class="btn btn-sm btn-outline-primary py-0 px-2 tap-target-32" onclick="openTreatmentExplanationModal('
                        + item.id + ')">' + SES.escapeHtml(t('treatmentExplanation.btn.correct', '訂正')) + '</button>')
                + '</li>';
        }).join(''));
    }

    window.openTreatmentExplanationModal = function (correctionOfId) {
        const item = correctionOfId != null ? explanationsById[correctionOfId] : null;
        $('#treatment-explanation-modal-title').text(item
            ? t('treatmentExplanation.btn.correct', '訂正')
            : t('treatmentExplanation.btn.add', '記録を追加'));
        $('#te-correction-of-id').val(item ? item.id : '');
        $('#te-requestedDate').val(item ? (item.requestedDate || '') : '');
        $('#te-explainedDate').val(item ? (item.explainedDate || '') : '');
        $('#te-explainerName').val(item ? (item.explainerName || '') : '');
        $('#te-content').val(item ? (item.content || '') : '');
        $('#te-materialFile').val('');
        $('#te-correctionReason').val('');
        $('#te-correction-reason-wrap').toggleClass('d-none', !item);
        new bootstrap.Modal(document.getElementById('treatmentExplanationModal')).show();
    };

    // 追記専用で余分な行を消せないため、送信中の二度押しを受け付けない。
    let explanationSaving = false;
    window.saveTreatmentExplanation = function () {
        if (explanationSaving) return;
        const correctionOfId = $('#te-correction-of-id').val();
        const formData = new FormData();
        const append = function (name, selector) {
            const v = $(selector).val();
            if (v) { formData.append(name, v); }
        };
        append('requestedDate', '#te-requestedDate');
        append('explainedDate', '#te-explainedDate');
        append('explainerName', '#te-explainerName');
        append('content', '#te-content');
        if (correctionOfId) {
            append('correctionReason', '#te-correctionReason');
        }
        const fileInput = document.getElementById('te-materialFile');
        if (fileInput && fileInput.files && fileInput.files.length > 0) {
            formData.append('materialFile', fileInput.files[0]);
        }
        explanationSaving = true;
        $.ajax({
            complete: function () { explanationSaving = false; },
            url: '/api/engineers/' + engineerId + '/treatment-explanations'
                + (correctionOfId ? '/' + correctionOfId + '/corrections' : ''),
            method: 'POST',
            data: formData,
            processData: false,
            contentType: false,
            success: function (res) {
                if (res.code === 200) {
                    bootstrap.Modal.getInstance(document.getElementById('treatmentExplanationModal')).hide();
                    Toast.success(t('treatmentExplanation.msg.saved', '説明の記録を保存しました'));
                    loadTreatmentExplanations();
                } else {
                    Toast.error(res.message || t('dispatchEmployment.loadFailed', '取得に失敗しました'));
                }
            },
            error: function (xhr) {
                Toast.error((xhr.responseJSON && xhr.responseJSON.message)
                    || t('dispatchEmployment.loadFailed', '取得に失敗しました'));
            }
        });
    };

    window.downloadTreatmentExplanationMaterial = function (documentId) {
        // 文書台帳の版download経由。取得可否はサーバ側の権限確認で決まる（#1026）。
        window.open('/api/documents/' + documentId + '/versions/1/download', '_blank');
    };

    $(document).ready(function () {
        $('#de-termType').on('change', syncEmploymentEndRequired);
        load();
        const id = new URLSearchParams(window.location.search).get('id');
        if (id) {
            engineerId = id;
            loadHiringTreatmentStatements();
            loadTreatmentExplanations();
        }
    });
})();
