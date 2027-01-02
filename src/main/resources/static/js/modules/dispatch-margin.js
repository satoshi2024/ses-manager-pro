// マージン率等の情報提供（#1027）。賃金月次・集計・確定・出力。
// 公開ページは作らず、貼り付けHTML・PDF・CSVをダウンロードする。
const DispatchMargin = (function () {
    let wageModal = null;
    let publicationModal = null;
    let currentWages = [];
    let currentSnapshots = [];
    let lastSummary = null;
    let suggestedAgreementId = null;
    // 賃金CSVの上限（サーバ側 DispatchMarginServiceImpl.WAGE_CSV_MAX_BYTES と合わせる #1108）。
    const WAGE_CSV_MAX_BYTES = 2 * 1024 * 1024;
    let engineerLookupSeq = 0;
    let contractLookupSeq = 0;

    function t(key) { return SES.i18n.t(key); }
    function esc(value) { return SES.escapeHtml(value == null ? '' : String(value)); }
    function errorMessage(err) {
        return (err && err.responseJSON && err.responseJSON.message)
            || t('common.msg.networkError');
    }
    function yen(value) {
        return value == null ? '-' : Number(value).toLocaleString('ja-JP') + '円';
    }

    function init() {
        if (!document.getElementById('dispatch-margin-pane')) return;
        // #1061: モーダルが画面に無いと new bootstrap.Modal(null) が例外になり、
        // 後続の事業所・賃金・確定版の読込まで止まる。無い場合は初期化を続ける。
        const wageModalEl = document.getElementById('dispatchMarginWageModal');
        const publicationModalEl = document.getElementById('dispatchMarginPublicationModal');
        wageModal = wageModalEl ? new bootstrap.Modal(wageModalEl) : null;
        publicationModal = publicationModalEl ? new bootstrap.Modal(publicationModalEl) : null;
        // #1109: IDを入れたら、だれの・どの契約か名前で確かめられるようにする。
        $('#dm-wage-engineer-id').on('input change', function () { lookupEngineerName(); });
        $('#dm-wage-contract-id').on('input change', function () { lookupContractName(); });
        const now = new Date();
        $('#dm-fiscal-year').val(now.getFullYear() - 1);
        loadOffices();
        loadWages();
        loadSnapshots();
    }

    function loadOffices() {
        $.ajax({
            url: '/api/dispatch-management/offices',
            method: 'GET',
            success: function (res) {
                const select = $('#dm-office');
                const previous = select.val();
                const offices = res.data || [];
                select.empty();
                offices.forEach(function (office) {
                    select.append('<option value="' + office.id + '">' + esc(office.name) + '</option>');
                });
                // 取り直しても、選んでいた事業所が残っていれば選んだままにする（#1742）。
                if (offices.some(function (office) { return String(office.id) === previous; })) {
                    select.val(previous);
                } else if (previous) {
                    // 選んでいた事業所が無くなったら、前の事業所の集計のまま別の事業所で確定させない。
                    lastSummary = null;
                    $('#dm-confirm-btn').prop('disabled', true);
                }
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    // 「派遣元事業所」タブで変わったときに選択肢を取り直す（#1742）。画面に無いタブでは何もしない。
    function refreshOffices() {
        if (document.getElementById('dispatch-margin-pane')) loadOffices();
    }

    // ------------------------------------------------------------ 賃金月次

    function loadWages() {
        const month = $('#dm-wage-filter-month').val();
        $.ajax({
            url: '/api/dispatch-management/margin/wages' + (month ? '?targetMonth=' + encodeURIComponent(month) : ''),
            method: 'GET',
            success: function (res) {
                if (res.code === 200) renderWages(res.data);
                else Toast.error(res.message || t('common.msg.networkError'));
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    function renderWages(list) {
        currentWages = list || [];
        const tbody = $('#dm-wage-table-body');
        tbody.empty();
        if (currentWages.length === 0) {
            tbody.append('<tr><td colspan="8" class="text-center text-muted py-4">' + t('common.msg.noData') + '</td></tr>');
            return;
        }
        currentWages.forEach(function (wage) {
            tbody.append('<tr>'
                + '<td class="px-3 py-3 text-nowrap">' + esc(wage.targetMonth) + '</td>'
                + '<td class="py-3">' + esc(wage.engineerName || ('#' + wage.engineerId)) + '</td>'
                + '<td class="py-3 text-muted">' + esc(wage.contractId == null ? '-' : wage.contractId) + '</td>'
                + '<td class="py-3 text-nowrap">' + yen(wage.wageAmount) + '</td>'
                + '<td class="py-3 text-nowrap">' + esc(wage.laborHours) + '</td>'
                + '<td class="py-3 text-muted">' + esc(t('dispatchMargin.wage.source.' + wage.source)) + '</td>'
                + '<td class="py-3 text-muted">' + esc(wage.note || '-') + '</td>'
                + '<td class="px-3 py-3 text-end"><div class="d-flex justify-content-end gap-1">'
                + '<button class="btn btn-sm btn-outline-secondary" onclick="DispatchMargin.editWage(' + wage.id + ')"><i class="bi bi-pencil"></i></button>'
                + '<button class="btn btn-sm btn-outline-danger" onclick="DispatchMargin.deleteWage(' + wage.id + ')"><i class="bi bi-trash"></i></button>'
                + '</div></td></tr>');
        });
    }

    function openWageModal() {
        $('#dm-wage-form')[0].reset();
        $('#dm-wage-id').val('');
        $('#dm-wage-version').val('');
        $('#dm-wage-engineer-name').text('');
        $('#dm-wage-contract-name').text('');
        $('#dm-wage-modal-title').text(t('dispatchMargin.wage.modal.new'));
        loadEngineerOptions();
        wageModal && wageModal.show();
    }

    function editWage(id) {
        const wage = currentWages.find(function (w) { return w.id === id; });
        if (!wage) return;
        $('#dm-wage-id').val(wage.id);
        $('#dm-wage-version').val(wage.version);
        $('#dm-wage-engineer-id').val(wage.engineerId);
        $('#dm-wage-contract-id').val(wage.contractId == null ? '' : wage.contractId);
        $('#dm-wage-month').val(wage.targetMonth);
        $('#dm-wage-amount').val(wage.wageAmount);
        $('#dm-wage-hours').val(wage.laborHours);
        $('#dm-wage-note').val(wage.note || '');
        $('#dm-wage-engineer-name').text(wage.engineerName || '');
        $('#dm-wage-contract-name').text('');
        if (wage.contractId != null) lookupContractName();
        $('#dm-wage-modal-title').text(t('dispatchMargin.wage.modal.edit'));
        loadEngineerOptions();
        wageModal && wageModal.show();
    }

    /** 番号を調べなくても選べるよう、番号と氏名の候補を出す（#1810）。取れない時は手入力のまま。 */
    let engineerOptionsLoaded = false;
    function loadEngineerOptions() {
        if (engineerOptionsLoaded) return;
        engineerOptionsLoaded = true;
        $.ajax({ url: '/api/autocomplete/engineer-options', method: 'GET' }).done(function (res) {
            if (!res || res.code !== 200) { engineerOptionsLoaded = false; return; }
            // 番号でも氏名でも探せる。選ぶと番号が入る（#1827）
            SES.autocomplete.attach(document.getElementById('dm-wage-engineer-id'), {
                minChars: 0, matchLabel: true,
                items: (res.data || []).map(function (e) { return { value: e.id, label: e.name }; })
            });
        }).fail(function () { engineerOptionsLoaded = false; });
    }

    function lookupEngineerName() {
        const seq = ++engineerLookupSeq;
        const id = $('#dm-wage-engineer-id').val();
        const box = $('#dm-wage-engineer-name');
        // 氏名で探している途中は番号ではないので問い合わせない
        if (!/^\d+$/.test(id)) { box.text(''); return; }
        const known = currentWages.find(function (w) { return String(w.engineerId) === String(id) && w.engineerName; });
        if (known) { box.text(known.engineerName); return; }
        $.ajax({
            url: '/api/engineers/' + encodeURIComponent(id),
            method: 'GET',
            success: function (res) {
                if (seq !== engineerLookupSeq) return;
                box.text(res.code === 200 && res.data ? (res.data.fullName || '') : t('dispatchMargin.wage.engineerNotFound'));
            },
            error: function () {
                if (seq === engineerLookupSeq) box.text(t('dispatchMargin.wage.engineerNotFound'));
            }
        });
    }

    function lookupContractName() {
        const seq = ++contractLookupSeq;
        const id = $('#dm-wage-contract-id').val();
        const box = $('#dm-wage-contract-name');
        if (!id) { box.text(''); return; }
        $.ajax({
            url: '/api/contracts/' + encodeURIComponent(id),
            method: 'GET',
            success: function (res) {
                if (seq !== contractLookupSeq) return;
                if (res.code === 200 && res.data) {
                    box.text(res.data.contractNo || ('#' + res.data.id));
                } else {
                    box.text(t('dispatchMargin.wage.contractNotFound'));
                }
            },
            error: function () {
                if (seq === contractLookupSeq) box.text(t('dispatchMargin.wage.contractNotFound'));
            }
        });
    }

    function saveWage() {
        if (!$('#dm-wage-form')[0].checkValidity()) {
            $('#dm-wage-form')[0].reportValidity();
            return;
        }
        const wageAmount = Number($('#dm-wage-amount').val());
        if (!(wageAmount >= 0 && wageAmount <= 999999999999.99)) {
            Toast.error(t('dispatchMargin.validation.wageMax'));
            return;
        }
        const id = $('#dm-wage-id').val();
        const contractId = $('#dm-wage-contract-id').val();
        const data = {
            engineerId: Number($('#dm-wage-engineer-id').val()),
            contractId: contractId === '' ? null : Number(contractId),
            targetMonth: $('#dm-wage-month').val(),
            wageAmount: wageAmount,
            laborHours: Number($('#dm-wage-hours').val()),
            note: $('#dm-wage-note').val() || null
        };
        if (id) data.version = Number($('#dm-wage-version').val());
        SES.once('dispatch-margin.saveWage', () => $.ajax({
            url: id ? '/api/dispatch-management/margin/wages/' + id : '/api/dispatch-management/margin/wages',
            method: id ? 'PUT' : 'POST',
            contentType: 'application/json',
            data: JSON.stringify(data),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(t('dispatchMargin.msg.saved'));
                    wageModal && wageModal.hide();
                    loadWages();
                } else {
                    Toast.error(res.message || t('common.msg.saveFail'));
                }
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        }));
    }

    function deleteWage(id) {
        Swal.fire({
            title: t('common.deleteConfirmTitle'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('common.btn.delete'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            $.ajax({
                url: '/api/dispatch-management/margin/wages/' + id,
                method: 'DELETE',
                success: function (res) {
                    if (res.code === 200) {
                        Toast.success(t('dispatchMargin.msg.deleted'));
                        loadWages();
                    } else {
                        Toast.error(res.message || t('common.msg.deleteFail'));
                    }
                },
                error: function (err) { Toast.error(errorMessage(err)); }
            });
        });
    }

    function importCsv() {
        const fileInput = document.getElementById('dm-wage-csv-file');
        if (!fileInput.files || fileInput.files.length === 0) {
            Toast.error(t('dispatchMargin.wage.csvImport'));
            return;
        }
        // #1108: 上限を超えるファイルは送る前に理由を出す（サーバ側でも同じ上限で止める）。
        if (fileInput.files[0].size > WAGE_CSV_MAX_BYTES) {
            renderImportResult({ success: false, errors: [{ line: 0, message: t('dispatchMargin.wage.csvTooLarge') }] });
            return;
        }
        const formData = new FormData();
        formData.append('file', fileInput.files[0]);
        $.ajax({
            url: '/api/dispatch-management/margin/wages/import',
            method: 'POST',
            data: formData,
            processData: false,
            contentType: false,
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('common.msg.saveFail'));
                    return;
                }
                renderImportResult(res.data);
                loadWages();
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    function renderImportResult(result) {
        const box = $('#dm-wage-import-result');
        if (result.success) {
            box.html('<div class="alert alert-success small mb-0">'
                + esc(t('dispatchMargin.wage.importResult')
                    .replace('{0}', result.inserted).replace('{1}', result.updated).replace('{2}', result.unchanged))
                + '</div>');
            return;
        }
        let html = '<div class="alert alert-danger small mb-0"><div>' + esc(t('dispatchMargin.wage.importErrors')) + '</div><ul class="mb-0">';
        (result.errors || []).forEach(function (error) {
            html += '<li>' + error.line + ': ' + esc(error.message) + '</li>';
        });
        box.html(html + '</ul></div>');
    }

    // ------------------------------------------------------------ 集計・確定

    // 事業年度は2000〜2100だけ受け付ける（#1117。サーバーでも同じ確認をする）。
    function fiscalYearValid() {
        const year = Number($('#dm-fiscal-year').val());
        if (Number.isInteger(year) && year >= 2000 && year <= 2100) return true;
        Toast.error(t('dispatchMargin.error.fiscalYearRange'));
        return false;
    }

    function calculate() {
        const officeId = $('#dm-office').val();
        const fiscalYear = $('#dm-fiscal-year').val();
        if (!officeId) {
            Toast.warning(t('dispatchReport.validation.officeRequired'));
            return;
        }
        if (!fiscalYearValid()) return;
        $.ajax({
            url: '/api/dispatch-management/margin/summary?officeId=' + officeId
                + '&fiscalYear=' + fiscalYear
                + '&workerCountBasis=' + $('#dm-worker-basis').val(),
            method: 'GET',
            success: function (res) {
                if (res.code === 200) renderSummary(res.data);
                else Toast.error(res.message || t('common.msg.networkError'));
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    function renderSummary(summary) {
        lastSummary = summary;
        suggestedAgreementId = summary.suggestedLaborAgreementId;
        if (summary.suggestedLaborAgreementId != null && !$('#dm-agreement-scope').val()) {
            $('#dm-agreement-flag').prop('checked', true);
            $('#dm-agreement-scope').val(summary.suggestedAgreementScope || '');
            $('#dm-agreement-valid-to').val(summary.suggestedAgreementValidTo || '');
        }
        const taxLabel = t(summary.feeTaxIncluded ? 'dispatchMargin.summary.taxIncluded' : 'dispatchMargin.summary.taxExcluded');
        let html = '<div class="table-responsive"><table class="table table-sm mb-2"><tbody>'
            + row(t('dispatchMargin.summary.period'), esc(summary.periodStartMonth + ' 〜 ' + summary.periodEndMonth))
            + row(t('dispatchMargin.summary.workerCount'),
                esc(summary.workerCount) + ' (' + esc(t('dispatchMargin.summary.asOf').replace('{0}', summary.workerCountAsOf)) + ')')
            + row(t('dispatchMargin.summary.clientCount'), esc(summary.clientCount))
            + row(t('dispatchMargin.summary.feeAverage') + ' (' + esc(taxLabel) + ')',
                summary.noResult ? esc(t('dispatchMargin.summary.noResult')) : yen(summary.feeAverage))
            + row(t('dispatchMargin.summary.wageAverage'),
                summary.noResult ? esc(t('dispatchMargin.summary.noResult')) : yen(summary.wageAverage))
            + row(t('dispatchMargin.summary.marginRate'),
                summary.noResult ? esc(t('dispatchMargin.summary.noResult'))
                    : (summary.marginRate == null ? '-' : esc(summary.marginRate) + '%'))
            + '</tbody></table></div>';
        if (summary.smallPopulationWarning) {
            html += '<div class="alert alert-warning small">' + esc(t('dispatchMargin.summary.smallWarning')) + '</div>';
        }
        if (summary.missingWages && summary.missingWages.length > 0) {
            html += '<div class="alert alert-danger small"><div>' + esc(t('dispatchMargin.summary.missingWages')) + '</div><ul class="mb-0">';
            summary.missingWages.forEach(function (m) {
                html += '<li>' + esc(m.engineerName || ('#' + m.engineerId)) + ' ' + esc(m.targetMonth) + '</li>';
            });
            html += '</ul></div>';
        }
        if (summary.unconfirmedRecords && summary.unconfirmedRecords.length > 0) {
            html += '<div class="alert alert-danger small"><div>' + esc(t('dispatchMargin.summary.unconfirmed')) + '</div><ul class="mb-0">';
            summary.unconfirmedRecords.forEach(function (m) {
                html += '<li>' + esc(m.engineerName || ('#' + m.engineerId)) + ' ' + esc(m.targetMonth) + ' (' + esc(m.status) + ')</li>';
            });
            html += '</ul></div>';
        }
        if (summary.unassignedContracts && summary.unassignedContracts.length > 0) {
            html += '<div class="alert alert-danger small"><div>' + esc(t('dispatchMargin.summary.unassigned')) + '</div><ul class="mb-0">';
            summary.unassignedContracts.forEach(function (c) {
                html += '<li>' + esc(c.engineerName || '') + ' / ' + esc(c.customerName || '') + ' (#' + esc(c.contractId) + ')</li>';
            });
            html += '</ul></div>';
        }
        $('#dm-summary-result').html(html);
        $('#dm-confirm-btn').prop('disabled', !summary.confirmable);
    }

    function row(label, valueHtml) {
        return '<tr><th class="text-muted" style="width:45%">' + esc(label) + '</th><td>' + valueHtml + '</td></tr>';
    }

    function confirm() {
        if (!lastSummary || !lastSummary.confirmable) return;
        if (!fiscalYearValid()) return;
        // 人数が少ないときは確定の前に注意を出す（隠すことはシステムが決めない）。
        const message = lastSummary.smallPopulationWarning
            ? t('dispatchMargin.summary.smallWarning') + '\n' + t('dispatchMargin.summary.confirmMsg')
            : t('dispatchMargin.summary.confirmMsg');
        Swal.fire({
            title: t('dispatchMargin.summary.confirmTitle'),
            text: message,
            icon: lastSummary.smallPopulationWarning ? 'warning' : 'question',
            showCancelButton: true,
            confirmButtonText: t('dispatchMargin.btn.confirm'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            const data = {
                dispatchOfficeId: Number($('#dm-office').val()),
                fiscalYear: Number($('#dm-fiscal-year').val()),
                workerCountBasis: $('#dm-worker-basis').val(),
                laborAgreementId: suggestedAgreementId,
                agreementFlag: $('#dm-agreement-flag').prop('checked'),
                agreementScope: $('#dm-agreement-scope').val() || null,
                agreementValidTo: $('#dm-agreement-valid-to').val() || null,
                trainingContent: $('#dm-training').val() || null,
                consultationContact: $('#dm-consultation').val() || null,
                otherNote: $('#dm-other').val() || null
            };
            $.ajax({
                url: '/api/dispatch-management/margin/snapshots',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(data),
                success: function (res) {
                    if (res.code === 200) {
                        Toast.success(t('dispatchMargin.msg.confirmed'));
                        loadSnapshots();
                    } else {
                        Toast.error(res.message || t('common.msg.saveFail'));
                    }
                },
                error: function (err) { Toast.error(errorMessage(err)); }
            });
        });
    }

    // ------------------------------------------------------------ 確定版・出力・公開記録

    function loadSnapshots() {
        $.ajax({
            url: '/api/dispatch-management/margin/snapshots',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) renderSnapshots(res.data);
                else Toast.error(res.message || t('common.msg.networkError'));
            },
            error: function (err) { Toast.error(errorMessage(err)); }
        });
    }

    function renderSnapshots(list) {
        currentSnapshots = list || [];
        const tbody = $('#dm-snapshot-table-body');
        tbody.empty();
        if (currentSnapshots.length === 0) {
            tbody.append('<tr><td colspan="7" class="text-center text-muted py-4">' + t('common.msg.noData') + '</td></tr>');
            return;
        }
        currentSnapshots.forEach(function (snapshot) {
            let notices = '';
            if (snapshot.sourceChanged) {
                notices += '<div class="text-danger small">' + esc(t('dispatchMargin.snapshot.sourceChanged')) + '</div>';
            }
            if (snapshot.republishNeeded) {
                notices += '<div class="text-warning small">' + esc(t('dispatchMargin.snapshot.republish')) + '</div>';
            }
            // 公開の記録は場所ごとに1行ずつ出す（#1523）。
            const published = (snapshot.publications || []).map(function (publication) {
                const target = snapshot.id + ',' + publication.id;
                return '<div class="mb-2">'
                    + '<span class="fw-semibold">' + esc(t('dispatchMargin.publication.place.' + publication.placeType)) + '</span> '
                    + '<span class="text-nowrap">' + esc(publication.publishedDate || '-') + '</span>'
                    + (publication.publishedUrl
                        ? '<br><a class="text-break" href="' + esc(publication.publishedUrl) + '" target="_blank" rel="noopener">' + esc(publication.publishedUrl) + '</a>' : '')
                    + (publication.publishedByName ? '<br>' + esc(publication.publishedByName) : '')
                    + '<div class="d-flex gap-1 mt-1">'
                    + '<button type="button" class="btn btn-sm btn-outline-primary" aria-label="' + esc(t('common.btn.edit')) + '" onclick="DispatchMargin.editPublication(' + target + ')"><i class="bi bi-pencil"></i></button>'
                    + '<button type="button" class="btn btn-sm btn-outline-danger" aria-label="' + esc(t('common.btn.delete')) + '" onclick="DispatchMargin.deletePublication(' + target + ')"><i class="bi bi-trash"></i></button>'
                    + '</div></div>';
            }).join('') || '-';
            const base = '/api/dispatch-management/margin/snapshots/' + snapshot.id + '/export?format=';
            tbody.append('<tr>'
                + '<td class="px-3 py-3">' + esc(snapshot.officeName) + notices + '</td>'
                + '<td class="py-3 text-nowrap">' + esc(snapshot.fiscalYear) + '</td>'
                + '<td class="py-3 text-nowrap">v' + esc(snapshot.versionNo) + '</td>'
                + '<td class="py-3 text-nowrap">' + (snapshot.noResult
                    ? esc(t('dispatchMargin.summary.noResult'))
                    : esc(snapshot.marginRate) + '%') + '</td>'
                + '<td class="py-3 text-muted small text-nowrap">' + esc(snapshot.confirmedAt || '')
                + (snapshot.confirmedByName ? '<br>' + esc(snapshot.confirmedByName) : '') + '</td>'
                + '<td class="py-3 text-muted small">' + published + '</td>'
                + '<td class="px-3 py-3 text-end"><div class="d-flex flex-wrap justify-content-end gap-1">'
                + '<a class="btn btn-sm btn-outline-secondary" href="' + base + 'html">' + esc(t('dispatchMargin.snapshot.btn.html')) + '</a>'
                + '<a class="btn btn-sm btn-outline-secondary" href="' + base + 'pdf">' + esc(t('dispatchMargin.snapshot.btn.pdf')) + '</a>'
                + '<a class="btn btn-sm btn-outline-secondary" href="' + base + 'csv">' + esc(t('dispatchMargin.snapshot.btn.csv')) + '</a>'
                + '<button class="btn btn-sm btn-outline-primary" onclick="DispatchMargin.openPublication(' + snapshot.id + ')">'
                + esc(t('dispatchMargin.snapshot.btn.publication')) + '</button>'
                + '</div></td></tr>');
        });
    }

    function findSnapshot(id) {
        return currentSnapshots.find(function (s) { return s.id === id; });
    }

    function openPublication(id) {
        const snapshot = findSnapshot(id);
        if (!snapshot) return;
        $('#dm-publication-form')[0].reset();
        $('#dm-publication-snapshot-id').val(snapshot.id);
        $('#dm-publication-id').val('');
        $('#dm-publication-version').val(snapshot.version);
        publicationModal && publicationModal.show();
    }

    function editPublication(snapshotId, publicationId) {
        const snapshot = findSnapshot(snapshotId);
        const publication = snapshot && snapshot.publications.find(function (p) { return p.id === publicationId; });
        if (!publication) return;
        openPublication(snapshotId);
        $('#dm-publication-id').val(publication.id);
        // 種類の記録が無い移行行は未選択のままにし、選んでもらう。
        $('#dm-publication-place').val(publication.placeType === 'UNSPECIFIED' ? '' : publication.placeType);
        $('#dm-published-date').val(publication.publishedDate || '');
        $('#dm-published-url').val(publication.publishedUrl || '');
    }

    function savePublication() {
        const form = $('#dm-publication-form')[0];
        if (!form.reportValidity()) return;
        const publicationId = $('#dm-publication-id').val();
        const data = {
            placeType: $('#dm-publication-place').val() || null,
            publishedDate: $('#dm-published-date').val() || null,
            publishedUrl: $('#dm-published-url').val() || null,
            version: Number($('#dm-publication-version').val())
        };
        $.ajax({
            url: '/api/dispatch-management/margin/snapshots/' + $('#dm-publication-snapshot-id').val()
                + '/publications' + (publicationId ? '/' + publicationId : ''),
            method: publicationId ? 'PUT' : 'POST',
            contentType: 'application/json',
            data: JSON.stringify(data),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(t('dispatchMargin.msg.saved'));
                    publicationModal && publicationModal.hide();
                    loadSnapshots();
                } else {
                    Toast.error(res.message || t('common.msg.saveFail'));
                }
            },
            error: function (err) {
                Toast.error(errorMessage(err));
                if (err && err.status === 409) {
                    publicationModal && publicationModal.hide();
                    loadSnapshots();
                }
            }
        });
    }

    function deletePublication(snapshotId, publicationId) {
        const snapshot = findSnapshot(snapshotId);
        if (!snapshot) return;
        Swal.fire({
            title: t('common.deleteConfirmTitle'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('common.btn.delete'),
            cancelButtonText: t('common.btn.cancel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            $.ajax({
                url: '/api/dispatch-management/margin/snapshots/' + snapshotId + '/publications/' + publicationId
                    + '?version=' + snapshot.version,
                method: 'DELETE',
                success: function (res) {
                    if (res.code === 200) {
                        Toast.success(t('dispatchMargin.msg.deleted'));
                        loadSnapshots();
                    } else {
                        Toast.error(res.message || t('common.msg.deleteFail'));
                    }
                },
                error: function (err) {
                    Toast.error(errorMessage(err));
                    if (err && err.status === 409) {
                        loadSnapshots();
                    }
                }
            });
        });
    }

    $(document).ready(init);

    return {
        refreshOffices: refreshOffices,
        loadWages: loadWages,
        openWageModal: openWageModal,
        editWage: editWage,
        saveWage: saveWage,
        deleteWage: deleteWage,
        importCsv: importCsv,
        calculate: calculate,
        confirm: confirm,
        openPublication: openPublication,
        editPublication: editPublication,
        deletePublication: deletePublication,
        savePublication: savePublication
    };
})();
