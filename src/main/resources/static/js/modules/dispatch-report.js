// 労働者派遣事業報告書（様式第11号）の集計と年3報告の期限（#1028）。
// 様式PDFへ直接は書かず、面・欄番号付きの表と書き写し用Excelを出す。
const DispatchReport = (function () {
    let lastSummary = null;

    const MANUAL_FIELDS = [
        'allWorkers', 'contractingSales', 'overseasWorkers', 'registeredWorkers',
        'registeredWorkersJune1', 'plannedIntroApplications', 'plannedIntroDispatched',
        'plannedIntroIntroduced', 'plannedIntroHired', 'specificManufacturingWorkers',
        'consultationDeskTotal', 'consultationDeskInternal', 'consultationDeskExternal',
        'consultationDeskConcurrent', 'consultationDeskConsultants', 'trainingCategory',
        'informationMethod', 'informationNote', 'relatedExcludedRetireeHours'
    ];

    function t(key) { return SES.i18n.t(key); }
    function esc(value) { return SES.escapeHtml(value == null ? '' : String(value)); }
    function errorMessage(err) {
        return (err && err.responseJSON && err.responseJSON.message)
            || t('common.msg.networkError');
    }

    function init() {
        if (!document.getElementById('dispatch-report-pane')) return;
        const now = new Date();
        $('#dr-fiscal-year').val(now.getFullYear() - 1);
        renderManualFields({});
        loadOffices();
    }

    function loadOffices() {
        $.ajax({
            url: '/api/dispatch-management/offices',
            method: 'GET',
            success: function (res) {
                const select = $('#dr-office');
                select.empty();
                (res.data || []).forEach(function (office) {
                    select.append('<option value="' + office.id + '">' + esc(office.name) + '</option>');
                });
                if ((res.data || []).length) load();
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    function officeId() { return Number($('#dr-office').val()); }
    function fiscalYear() { return Number($('#dr-fiscal-year').val()); }

    function load() {
        if (!officeId()) return;
        $.ajax({
            url: '/api/dispatch-management/annual-report/summary?officeId=' + officeId()
                + '&fiscalYear=' + fiscalYear(),
            method: 'GET',
            success: function (res) {
                if (res.code === 200) render(res.data);
                else Toast.error(res.message || t('common.msg.networkError'));
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
        loadSnapshots();
        loadUnclassified();
    }

    function loadUnclassified() {
        $.ajax({
            url: '/api/dispatch-management/annual-report/classifications?officeId=' + officeId()
                + '&fiscalYear=' + fiscalYear(),
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) return;
                const rows = res.data.unclassifiedContracts || [];
                let html = '<h6 class="fw-bold">' + esc(t('dispatchReport.classification.title')) + '</h6>';
                if (!rows.length) {
                    html += '<p class="text-muted small mb-0">'
                        + esc(t('dispatchReport.classification.none')) + '</p>';
                } else {
                    html += '<ul class="small mb-0">' + rows.map(function (row) {
                        return '<li>' + esc(row.label) + '</li>';
                    }).join('') + '</ul>';
                }
                $('#dr-unclassified').html(html);
            }
        });
    }

    function render(summary) {
        lastSummary = summary;
        let head = '<p class="mb-1"><strong>' + esc(summary.officeName) + '</strong> '
            + esc(t('dispatchReport.summary.period')) + ': '
            + esc(summary.periodStartDate) + ' - ' + esc(summary.periodEndDate) + ' / '
            + esc(t('dispatchReport.summary.june1')) + ': ' + esc(summary.june1AsOfDate) + ' / '
            + esc(t('dispatchReport.summary.formYear')) + ': ' + esc(summary.formYear) + '</p>';
        if (summary.noResult) {
            head += '<p class="mb-1"><span class="badge bg-secondary">'
                + esc(t('dispatchReport.summary.noResult')) + '</span></p>';
        }
        head += '<p class="small text-muted mb-0">' + esc(summary.agreementAttachmentNote) + '</p>';
        $('#dr-summary-head').html(head);

        let missing = '<h6 class="fw-bold">' + esc(t('dispatchReport.missing.title')) + '</h6>';
        if (!summary.missing.length) {
            missing += '<p class="text-muted small mb-0">' + esc(t('dispatchReport.missing.none')) + '</p>';
        } else {
            missing += '<ul class="small mb-0">' + summary.missing.map(function (m) {
                return '<li>' + esc(m.label) + ': ' + esc(m.detail) + '</li>';
            }).join('') + '</ul>';
        }
        $('#dr-missing').html(missing);
        $('#dr-confirm-btn').prop('disabled', !summary.confirmable);

        let shortfall = '<h6 class="fw-bold">' + esc(t('dispatchReport.shortfall.title')) + '</h6>';
        if (!summary.trainingShortfalls.length) {
            shortfall += '<p class="text-muted small mb-0">'
                + esc(t('dispatchReport.shortfall.none')) + '</p>';
        } else {
            shortfall += '<ul class="small mb-0">' + summary.trainingShortfalls.map(function (s) {
                return '<li>' + esc(s.engineerName) + ': ' + esc(s.careerTrainingHours)
                    + 'h (' + esc(s.note) + ')</li>';
            }).join('') + '</ul>';
        }
        $('#dr-shortfall').html(shortfall);

        renderManualFields(summary.manual || {});
        renderAdjustments(summary.adjustments || []);
        renderFaces(summary.faces || []);
        renderRelated(summary.relatedClient || {});
        renderDeadlines(summary.deadlines || []);
    }

    function renderManualFields(manual) {
        const html = MANUAL_FIELDS.map(function (key) {
            return '<div class="col-md-4">'
                + '<label class="form-label text-muted small" for="dr-manual-' + key + '">'
                + esc(t('dispatchReport.manual.' + key)) + '</label>'
                + '<input type="text" class="form-control border-theme" id="dr-manual-' + key
                + '" value="' + esc(manual[key] || '') + '"></div>';
        }).join('');
        $('#dr-manual-fields').html(html);
    }

    function collectManual() {
        const manual = {};
        MANUAL_FIELDS.forEach(function (key) {
            const value = $('#dr-manual-' + key).val();
            if (value != null && String(value).trim() !== '') manual[key] = String(value).trim();
        });
        return manual;
    }

    function renderAdjustments(adjustments) {
        $('#dr-adjustments').html(adjustments.map(adjustmentRow).join(''));
    }

    function adjustmentRow(adjustment) {
        adjustment = adjustment || {};
        return '<div class="row g-2 mb-2 dr-adjustment-row">'
            + '<div class="col-md-3"><input type="text" class="form-control border-theme dr-adj-key" placeholder="'
            + esc(t('dispatchReport.adjustment.fieldKey')) + '" value="' + esc(adjustment.fieldKey || '') + '"></div>'
            + '<div class="col-md-3"><input type="text" class="form-control border-theme dr-adj-value" placeholder="'
            + esc(t('dispatchReport.adjustment.value')) + '" value="' + esc(adjustment.value || '') + '"></div>'
            + '<div class="col-md-6"><input type="text" class="form-control border-theme dr-adj-reason" placeholder="'
            + esc(t('dispatchReport.adjustment.reason')) + '" value="' + esc(adjustment.reason || '') + '"></div>'
            + '</div>';
    }

    function addAdjustment() {
        $('#dr-adjustments').append(adjustmentRow({}));
    }

    function collectAdjustments() {
        const adjustments = [];
        $('.dr-adjustment-row').each(function () {
            const fieldKey = $(this).find('.dr-adj-key').val().trim();
            const value = $(this).find('.dr-adj-value').val().trim();
            const reason = $(this).find('.dr-adj-reason').val().trim();
            if (fieldKey || value || reason) {
                adjustments.push({ fieldKey: fieldKey, value: value, reason: reason });
            }
        });
        return adjustments;
    }

    function renderFaces(faces) {
        const html = faces.map(function (face) {
            const rows = (face.cells || []).map(function (cell) {
                const sources = (cell.sourceItems || []).map(function (item) {
                    return '<li>' + esc(item.label)
                        + (item.detail ? ' (' + esc(item.detail) + ')' : '') + '</li>';
                }).join('');
                const adjusted = cell.adjustedValue != null
                    ? '<div class="small text-muted">' + esc(t('dispatchReport.face.computed'))
                        + ': ' + esc(cell.computedValue) + ' / '
                        + esc(t('dispatchReport.face.reason')) + ': '
                        + esc(cell.adjustmentReason) + '</div>'
                    : '';
                return '<tr><td class="text-nowrap">' + esc(cell.fieldKey) + '</td>'
                    + '<td>' + esc(cell.label) + adjusted + '</td>'
                    + '<td class="text-end text-nowrap">' + esc(cell.value)
                    + (cell.unit ? ' ' + esc(cell.unit) : '') + '</td>'
                    + '<td><details><summary class="small">'
                    + esc(t('dispatchReport.face.source')) + ' (' + esc(cell.sourceCount)
                    + ')</summary><ul class="small mb-0">' + sources + '</ul></details></td></tr>';
            }).join('');
            return '<h5 class="fw-bold mt-4">' + esc(face.title) + '</h5>'
                + '<div class="card bg-card border-theme shadow-sm mb-4"><div class="card-body p-0">'
                + '<div class="table-responsive"><table class="table table-theme table-hover table-striped mb-0 align-middle">'
                + '<tbody class="border-top-0">' + rows + '</tbody></table></div></div></div>';
        }).join('');
        $('#dr-faces').html(html);
    }

    function renderRelated(related) {
        let html = '<p class="mb-1">' + esc(t('dispatchReport.related.totalHours')) + ': '
            + esc(related.totalHours) + 'h / ' + esc(t('dispatchReport.related.relatedHours'))
            + ': ' + esc(related.relatedHours) + 'h / '
            + esc(t('dispatchReport.related.ratio')) + ': '
            + (related.ratioPercent == null ? '-' : esc(related.ratioPercent) + '%') + '</p>';
        if (related.overLimit) {
            html += '<p class="text-danger fw-bold mb-1">'
                + esc(t('dispatchReport.related.overLimit')) + '</p>';
        }
        html += '<div class="table-responsive"><table class="table table-theme table-striped mb-0 align-middle">'
            + '<thead class="table-theme-header border-theme"><tr>'
            + '<th class="text-muted small">' + esc(t('dispatchReport.related.customer')) + '</th>'
            + '<th class="text-muted small">' + esc(t('dispatchReport.related.flag')) + '</th>'
            + '<th class="text-muted small text-end">' + esc(t('dispatchReport.related.hours')) + '</th>'
            + '</tr></thead><tbody class="border-top-0">'
            + (related.customers || []).map(function (customer) {
                return '<tr><td>' + esc(customer.customerName) + '</td>'
                    + '<td><input type="checkbox" class="form-check-input" '
                    + (customer.related ? 'checked ' : '')
                    + 'onchange="DispatchReport.toggleRelated(' + customer.customerId
                    + ', this.checked)"></td>'
                    + '<td class="text-end">' + esc(customer.hours) + 'h</td></tr>';
            }).join('')
            + '</tbody></table></div>';
        $('#dr-related').html(html);
    }

    function toggleRelated(customerId, related) {
        $.ajax({
            url: '/api/dispatch-management/annual-report/customers/' + customerId + '/related',
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify({ related: related }),
            success: function () { load(); },
            error: function (err) { Toast.error(errorMessage(err)); load(); }
        });
    }

    function renderDeadlines(deadlines) {
        const html = deadlines.map(function (deadline) {
            const status = deadline.submitted
                ? '<span class="badge bg-success">' + esc(t('dispatchReport.deadline.submitted'))
                    + '</span> ' + esc(deadline.submittedDate) + ' / '
                    + esc(deadline.receiptNumber)
                : '<span class="badge bg-secondary">'
                    + esc(t('dispatchReport.deadline.notSubmitted')) + '</span>';
            return '<div class="border-bottom py-2">'
                + '<div class="d-flex flex-wrap gap-2 align-items-center">'
                + '<strong>' + esc(deadline.label) + '</strong>'
                + '<span>' + esc(t('dispatchReport.deadline.deadline')) + ': '
                + esc(deadline.deadline) + '</span>' + status + '</div>'
                + '<p class="small text-muted mb-2">' + esc(deadline.note) + '</p>'
                + '<div class="row g-2 align-items-end">'
                + '<div class="col-md-3"><label class="form-label text-muted small">'
                + esc(t('dispatchReport.deadline.submittedDate')) + '</label>'
                + '<input type="date" class="form-control border-theme" id="dr-sub-date-'
                + deadline.reportKind + '" value="' + esc(deadline.submittedDate || '') + '"></div>'
                + '<div class="col-md-3"><label class="form-label text-muted small">'
                + esc(t('dispatchReport.deadline.receiptNumber')) + '</label>'
                + '<input type="text" class="form-control border-theme" id="dr-sub-receipt-'
                + deadline.reportKind + '" value="' + esc(deadline.receiptNumber || '') + '"></div>'
                + '<div class="col-md-3"><button type="button" class="btn btn-outline-primary btn-sm" '
                + 'onclick="DispatchReport.recordSubmission(\'' + deadline.reportKind + '\')">'
                + esc(t('dispatchReport.btn.recordSubmission')) + '</button></div>'
                + '</div></div>';
        }).join('');
        $('#dr-deadlines').html(html);
    }

    function recordSubmission(reportKind) {
        $.ajax({
            url: '/api/dispatch-management/annual-report/submissions',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({
                dispatchOfficeId: officeId(),
                fiscalYear: fiscalYear(),
                reportKind: reportKind,
                submittedDate: $('#dr-sub-date-' + reportKind).val(),
                receiptNumber: $('#dr-sub-receipt-' + reportKind).val()
            }),
            success: function (res) {
                if (res.code === 200) load();
                else Toast.error(res.message || t('common.msg.networkError'));
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    // 画面に出している下書きの版。事業所・年度を選び直して未読込のときは送らない（サーバーが拒む）。
    function draftVersion() {
        if (!lastSummary || Number(lastSummary.dispatchOfficeId) !== officeId()
            || Number(lastSummary.fiscalYear) !== fiscalYear()) return null;
        return lastSummary.draftVersion == null ? null : lastSummary.draftVersion;
    }

    function payload() {
        return {
            version: draftVersion(),
            dispatchOfficeId: officeId(),
            fiscalYear: fiscalYear(),
            manual: collectManual(),
            adjustments: collectAdjustments()
        };
    }

    function saveDraft() {
        $.ajax({
            url: '/api/dispatch-management/annual-report/draft',
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify(payload()),
            success: function (res) {
                if (res.code === 200) render(res.data);
                else Toast.error(res.message || t('common.msg.networkError'));
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    function confirm() {
        $.ajax({
            url: '/api/dispatch-management/annual-report/confirm',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload()),
            success: function (res) {
                if (res.code === 200) {
                    load();
                } else {
                    Toast.error(res.message || t('common.msg.networkError'));
                }
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    function loadSnapshots() {
        $.ajax({
            url: '/api/dispatch-management/annual-report/snapshots?officeId=' + officeId()
                + '&fiscalYear=' + fiscalYear(),
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) return;
                $('#dr-snapshot-table-body').html((res.data || []).map(function (snapshot) {
                    const changed = snapshot.sourceChanged
                        ? '<div class="small text-danger">'
                            + esc(t('dispatchReport.snapshot.sourceChanged')) + '</div>'
                        : '';
                    return '<tr><td class="px-3">' + esc(snapshot.officeName) + '</td>'
                        + '<td>' + esc(snapshot.fiscalYear) + '</td>'
                        + '<td>' + esc(snapshot.versionNo) + '</td>'
                        + '<td>' + esc(snapshot.confirmedAt) + ' '
                        + esc(snapshot.confirmedByName) + changed + '</td>'
                        + '<td class="px-3 text-end"><a class="btn btn-outline-primary btn-sm" href="'
                        + '/api/dispatch-management/annual-report/snapshots/' + snapshot.id
                        + '/excel">' + esc(t('dispatchReport.btn.excel')) + '</a></td></tr>';
                }).join(''));
            }
        });
    }

    document.addEventListener('DOMContentLoaded', init);

    return {
        load: load,
        saveDraft: saveDraft,
        confirm: confirm,
        addAdjustment: addAdjustment,
        toggleRelated: toggleRelated,
        recordSubmission: recordSubmission
    };
})();
