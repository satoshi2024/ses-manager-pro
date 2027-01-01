// 労働者派遣事業報告書（様式第11号）の集計と年3報告の期限（#1028）。
// 様式PDFへ直接は書かず、面・欄番号付きの表と書き写し用Excelを出す。
const DispatchReport = (function () {
    let lastSummary = null;
    let confirmInFlight = false;

    const MANUAL_FIELDS = [
        'allWorkers', 'contractingSales', 'overseasWorkers', 'registeredWorkers',
        'registeredWorkersJune1', 'plannedIntroApplications', 'plannedIntroDispatched',
        'plannedIntroIntroduced', 'plannedIntroHired', 'specificManufacturingWorkers',
        'consultationDeskTotal', 'consultationDeskInternal', 'consultationDeskExternal',
        'consultationDeskConcurrent', 'consultationDeskConsultants', 'trainingCategory',
        'informationMethod', 'informationNote', 'relatedExcludedRetireeHours'
    ];

    // 直近の集計の全欄（面タイトル付き）。手修正の欄選択と行の「手修正」ボタンで使う。
    // 保存形式は従来どおり fieldKey（内部キー）のまま変えない（#1116）。
    let knownCells = [];

    function t(key) { return SES.i18n.t(key); }

    // 整数部に桁区切りを入れ、小数部はそのまま残す（例: 4752000 -> 4,752,000、12.50 -> 12.50）。
    function groupDigits(numText) {
        const parts = String(numText).split('.');
        parts[0] = parts[0].replace(/\B(?=(\d{3})+(?!\d))/g, ',');
        return parts.join('.');
    }

    // 欄の値の表示用整形（#1116）。保存・送信する値そのものは変えない。
    // - 単位付きの純粋な数値（金額・人数・件数など）は桁区切りする。
    // - 文中に埋まった金額等（例: 取引額（税込み）3344000円）も単位の直前だけ区切る。
    // - 単位の無い純粋な数字（許可番号など）や日付は誤って区切らないようそのまま出す。
    function formatValue(value, unit) {
        if (value == null) return '';
        const text = String(value).trim();
        if (/^-?\d+(\.\d+)?$/.test(text)) {
            return unit ? groupDigits(text) : text;
        }
        return text.replace(/(\d{4,}(?:\.\d+)?)(円|人|件|事業所|コース|時間|%)/g,
            function (match, num, suffix) { return groupDigits(num) + suffix; });
    }

    // 欄の見出し表示。ラベルはサーバー（集計側）が様式の欄名で付けているのでそれを使い、
    // ラベルが無い欄だけ面タイトル＋キーで読める形にする。キーは小さく併記して書き写し時の照合に残す。
    function cellLabel(cell, faceTitle) {
        if (cell && cell.label) return cell.label;
        return (faceTitle ? faceTitle + ' ' : '') + ((cell && cell.fieldKey) || '');
    }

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
                const previous = select.val();
                const offices = res.data || [];
                select.empty();
                offices.forEach(function (office) {
                    select.append('<option value="' + office.id + '">' + esc(office.name) + '</option>');
                });
                // 取り直しても、選んでいた事業所が残っていれば選んだままにし、入力中の内容を読み直しで消さない（#1742）。
                if (offices.some(function (office) { return String(office.id) === previous; })) {
                    select.val(previous);
                    return;
                }
                if (offices.length) load();
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    // 「派遣元事業所」タブで変わったときに選択肢を取り直す（#1742）。画面に無いタブでは何もしない。
    function refreshOffices() {
        if (document.getElementById('dispatch-report-pane')) loadOffices();
    }

    function officeId() { return Number($('#dr-office').val()); }
    function fiscalYear() { return Number($('#dr-fiscal-year').val()); }

    // 事業年度は2000〜2100だけ受け付ける（#1117）。
    // 空欄を Number('') の 0 として集計へ送らないよう、変換前の文字列で空欄を弾き、
    // 知らせを出して入力欄へ戻す。サーバー側でも同じ範囲を400で守る。
    function fiscalYearValid() {
        const raw = $('#dr-fiscal-year').val();
        const year = fiscalYear();
        if (raw != null && String(raw).trim() !== ''
            && Number.isInteger(year) && year >= 2000 && year <= 2100) return true;
        Toast.error(t('dispatchReport.error.fiscalYearRange'));
        $('#dr-fiscal-year').focus();
        return false;
    }

    function todayIso() {
        const now = new Date();
        const pad = function (n) { return String(n).padStart(2, '0'); };
        return now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate());
    }

    function load() {
        // 事業所未選択でも、空欄の事業年度は知らせを出す（短絡で握り潰さない。#1117）。
        if (!fiscalYearValid()) return;
        if (!officeId()) {
            Toast.warning(t('dispatchReport.validation.officeRequired'));
            return;
        }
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
        knownCells = [];
        (summary.faces || []).forEach(function (face) {
            (face.cells || []).forEach(function (cell) {
                knownCells.push({ faceTitle: face.title, cell: cell });
            });
        });
        let head = '<p class="mb-1"><strong>' + esc(summary.officeName) + '</strong> '
            + esc(t('dispatchReport.summary.period')) + ': '
            + esc(summary.periodStartDate) + ' - ' + esc(summary.periodEndDate) + ' / '
            + esc(t('dispatchReport.summary.june1')) + ': ' + esc(summary.june1AsOfDate) + ' / '
            + esc(t('dispatchReport.summary.formYear')) + ': ' + esc(summary.formYear) + '</p>';
        if (summary.noResult) {
            head += '<p class="mb-1"><span class="badge bg-secondary">'
                + esc(t('dispatchReport.summary.noResult')) + '</span></p>';
        }
        // 労使協定の注意はサーバの日本語文ではなく有無から画面の言語で出す（#1235）。
        head += '<p class="small text-muted mb-0">' + esc(t(summary.agreementValidOnJune1
            ? 'dispatchReport.agreement.valid' : 'dispatchReport.agreement.none')) + '</p>';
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

    // 手修正の対象欄は内部キーを打たせず、面ごとの選択肢（欄名＋キー）から選ばせる（#1116）。
    // 集計前（欄が未取得）だけ従来のテキスト入力にし、既存の手修正キーが選択肢に無い場合も
    // そのキーを選択肢として残して消えないようにする。保存されるのは従来どおり fieldKey。
    function adjustmentKeyField(fieldKey) {
        if (!knownCells.length) {
            return '<input type="text" class="form-control border-theme dr-adj-key" placeholder="'
                + esc(t('dispatchReport.adjustment.fieldKey')) + '" value="' + esc(fieldKey || '') + '">';
        }
        let html = '<select class="form-select border-theme dr-adj-key" aria-label="'
            + esc(t('dispatchReport.adjustment.fieldKey')) + '">'
            + '<option value="">' + esc(t('dispatchReport.adjustment.selectField')) + '</option>';
        let currentFace = null;
        let found = false;
        knownCells.forEach(function (entry) {
            if (entry.faceTitle !== currentFace) {
                if (currentFace !== null) html += '</optgroup>';
                currentFace = entry.faceTitle;
                html += '<optgroup label="' + esc(currentFace || '') + '">';
            }
            const selected = entry.cell.fieldKey === fieldKey;
            if (selected) found = true;
            html += '<option value="' + esc(entry.cell.fieldKey) + '"'
                + (selected ? ' selected' : '') + '>'
                + esc(cellLabel(entry.cell, entry.faceTitle))
                + '（' + esc(entry.cell.fieldKey) + '）</option>';
        });
        if (currentFace !== null) html += '</optgroup>';
        if (fieldKey && !found) {
            html += '<option value="' + esc(fieldKey) + '" selected>' + esc(fieldKey) + '</option>';
        }
        return html + '</select>';
    }

    function adjustmentRow(adjustment) {
        adjustment = adjustment || {};
        return '<div class="row g-2 mb-2 dr-adjustment-row">'
            + '<div class="col-md-4">' + adjustmentKeyField(adjustment.fieldKey) + '</div>'
            + '<div class="col-md-3"><input type="text" class="form-control border-theme dr-adj-value" placeholder="'
            + esc(t('dispatchReport.adjustment.value')) + '" value="' + esc(adjustment.value || '') + '"></div>'
            + '<div class="col-md-5"><input type="text" class="form-control border-theme dr-adj-reason" placeholder="'
            + esc(t('dispatchReport.adjustment.reason')) + '" value="' + esc(adjustment.reason || '') + '"></div>'
            + '</div>';
    }

    function addAdjustment() {
        $('#dr-adjustments').append(adjustmentRow({}));
    }

    // 表の行からそのまま手修正を始める（#1116）。同じ欄の手修正行があればそこへ、
    // 無ければ現在の値を入れた行を追加して、手修正欄までスクロールして値にフォーカスする。
    function editCell(fieldKey) {
        let row = null;
        $('.dr-adjustment-row').each(function () {
            if ($(this).find('.dr-adj-key').val() === fieldKey) row = $(this);
        });
        if (!row) {
            const entry = knownCells.filter(function (e) {
                return e.cell.fieldKey === fieldKey;
            })[0];
            $('#dr-adjustments').append(adjustmentRow({
                fieldKey: fieldKey,
                value: entry ? entry.cell.value : ''
            }));
            row = $('.dr-adjustment-row').last();
        }
        const element = row.get(0);
        if (element && element.scrollIntoView) {
            element.scrollIntoView({ behavior: 'smooth', block: 'center' });
        }
        row.find('.dr-adj-value').focus();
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
                        + ': ' + esc(formatValue(cell.computedValue, cell.unit)) + ' / '
                        + esc(t('dispatchReport.face.reason')) + ': '
                        + esc(cell.adjustmentReason) + '</div>'
                    : '';
                // 労使協定の写しの欄の値も画面の言語で出す（様式の欄名自体は日本語のまま。#1235）。
                const cellValue = cell.fieldKey === '1.agreement' && lastSummary
                    ? t(lastSummary.agreementValidOnJune1
                        ? 'dispatchReport.agreement.attach' : 'dispatchReport.agreement.none')
                    : cell.value;
                return '<tr><td>' + esc(cellLabel(cell, face.title))
                    + '<div class="small text-muted">' + esc(cell.fieldKey) + '</div>'
                    + adjusted + '</td>'
                    + '<td class="text-end text-nowrap">' + esc(formatValue(cellValue, cell.unit))
                    + (cell.unit ? ' ' + esc(cell.unit) : '') + '</td>'
                    + '<td><details><summary class="small">'
                    + esc(t('dispatchReport.face.source')) + ' (' + esc(cell.sourceCount)
                    + ')</summary><ul class="small mb-0">' + sources + '</ul></details></td>'
                    + '<td class="text-nowrap"><button type="button" '
                    + 'class="btn btn-outline-secondary btn-sm" data-field-key="'
                    + esc(cell.fieldKey) + '" '
                    + 'onclick="DispatchReport.editCell(this.dataset.fieldKey)">'
                    + esc(t('dispatchReport.btn.editCell')) + '</button></td></tr>';
            }).join('');
            return '<h5 class="fw-bold mt-4">' + esc(face.title) + '</h5>'
                + '<div class="card bg-card border-theme shadow-sm mb-4"><div class="card-body p-0">'
                + '<div class="table-responsive"><table class="table table-theme table-hover table-striped mb-0 align-middle">'
                + '<thead class="table-theme-header border-theme"><tr>'
                + '<th class="text-muted small">' + esc(t('dispatchReport.face.columnLabel')) + '</th>'
                + '<th class="text-muted small text-end">' + esc(t('dispatchReport.face.columnValue')) + '</th>'
                + '<th class="text-muted small">' + esc(t('dispatchReport.face.source')) + '</th>'
                + '<th class="text-muted small">' + esc(t('common.actions')) + '</th>'
                + '</tr></thead>'
                + '<tbody class="border-top-0">' + rows + '</tbody></table></div></div></div>';
        }).join('');
        $('#dr-faces').html(html);
    }

    function renderRelated(related) {
        let html = '<p class="mb-1">' + esc(t('dispatchReport.related.totalHours')) + ': '
            + esc(formatValue(related.totalHours, 'h')) + 'h / ' + esc(t('dispatchReport.related.relatedHours'))
            + ': ' + esc(formatValue(related.relatedHours, 'h')) + 'h / '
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
                    + '<td class="text-end">' + esc(formatValue(customer.hours, 'h')) + 'h</td></tr>';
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
                + deadline.reportKind + '" max="' + todayIso() + '" value="'
                + esc(deadline.submittedDate || '') + '"></div>'
                + '<div class="col-md-3"><label class="form-label text-muted small">'
                + esc(t('dispatchReport.deadline.receiptNumber')) + '</label>'
                + '<input type="text" class="form-control border-theme" id="dr-sub-receipt-'
                + deadline.reportKind + '" value="' + esc(deadline.receiptNumber || '') + '"></div>'
                + '<div class="col-md-3 d-flex gap-2"><button type="button" class="btn btn-outline-primary btn-sm" '
                + 'onclick="DispatchReport.recordSubmission(\'' + deadline.reportKind + '\')">'
                + esc(t('dispatchReport.btn.recordSubmission')) + '</button>'
                + (deadline.submitted
                    ? '<button type="button" class="btn btn-outline-danger btn-sm" '
                        + 'onclick="DispatchReport.deleteSubmission(\'' + deadline.reportKind + '\')">'
                        + esc(t('dispatchReport.btn.cancelSubmission')) + '</button>'
                    : '')
                + '</div>'
                + '</div></div>';
        }).join('');
        $('#dr-deadlines').html(html);
    }

    function recordSubmission(reportKind) {
        if (!fiscalYearValid()) return;
        const submittedDate = $('#dr-sub-date-' + reportKind).val();
        // 提出した日が未来になることはない（#1115。サーバーでも同じ確認をする）。
        if (submittedDate && submittedDate > todayIso()) {
            Toast.error(t('dispatchReport.error.submittedDateFuture'));
            return;
        }
        SES.once('dispatch-report.recordSubmission.' + reportKind, () => $.ajax({
            url: '/api/dispatch-management/annual-report/submissions',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({
                dispatchOfficeId: officeId(),
                fiscalYear: fiscalYear(),
                reportKind: reportKind,
                submittedDate: submittedDate,
                receiptNumber: $('#dr-sub-receipt-' + reportKind).val()
            }),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(t('dispatchReport.msg.submissionRecorded'));
                    load();
                } else {
                    Toast.error(res.message || t('common.msg.networkError'));
                }
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        }));
    }

    // 間違えた提出記録の取消し（#1115）。既存のDELETE APIを呼ぶ。
    function deleteSubmission(reportKind) {
        if (!fiscalYearValid()) return;
        Swal.fire({
            title: t('common.deleteConfirmTitle'),
            text: t('dispatchReport.deadline.cancelConfirm'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('dispatchReport.btn.cancelSubmission'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            $.ajax({
                url: '/api/dispatch-management/annual-report/submissions?officeId=' + officeId()
                    + '&fiscalYear=' + fiscalYear()
                    + '&reportKind=' + encodeURIComponent(reportKind),
                method: 'DELETE',
                success: function (res) {
                    if (res.code === 200) {
                        Toast.success(t('dispatchReport.msg.submissionCancelled'));
                        load();
                    } else {
                        Toast.error(res.message || t('common.msg.deleteFail'));
                    }
                },
                error: function (err) { Toast.error(errorMessage(err)); }
            });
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
        if (!fiscalYearValid()) return;
        SES.once('dispatch-report.saveDraft', () => $.ajax({
            url: '/api/dispatch-management/annual-report/draft',
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify(payload()),
            success: function (res) {
                if (res.code === 200) {
                    render(res.data);
                    // 保存できたことを他タブと同様に知らせる（#1123）。
                    Toast.success(t('dispatchReport.msg.draftSaved'));
                } else {
                    Toast.error(res.message || t('common.msg.networkError'));
                }
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        }));
    }

    function confirm() {
        if (confirmInFlight || !lastSummary || !lastSummary.confirmable) return;
        if (!fiscalYearValid()) return;
        // マージン率の確定と同じく、確かめる窓を出す（#1118）。
        Swal.fire({
            title: t('dispatchReport.summary.confirmTitle'),
            text: t('dispatchReport.summary.confirmMsg'),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: t('dispatchReport.btn.confirm'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (result) {
            if (!result.isConfirmed || confirmInFlight) return;
            confirmInFlight = true;
            $('#dr-confirm-btn').prop('disabled', true);
            $.ajax({
                url: '/api/dispatch-management/annual-report/confirm',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(payload()),
                success: function (res) {
                    if (res.code === 200) {
                        Toast.success(t('dispatchReport.msg.confirmed'));
                        load();
                    } else {
                        Toast.error(res.message || t('common.msg.networkError'));
                    }
                },
                error: function (err) { Toast.error(errorMessage(err)); },
                complete: function () {
                    confirmInFlight = false;
                    $('#dr-confirm-btn').prop('disabled',
                        !(lastSummary && lastSummary.confirmable));
                }
            });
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
        refreshOffices: refreshOffices,
        saveDraft: saveDraft,
        confirm: confirm,
        addAdjustment: addAdjustment,
        editCell: editCell,
        toggleRelated: toggleRelated,
        recordSubmission: recordSubmission,
        deleteSubmission: deleteSubmission
    };
})();
