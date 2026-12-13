/**
 * 顧客ヘルススコア・CSダッシュボード JS (100点減点モデル)
 * 画面文言は SES.i18n.t（messages の customerSuccess.* 等）から取る（RB-I18N P3-N2-8）。
 */
(function (window, $) {
    'use strict';

    function t(key, ...args) {
        return SES.i18n.t(key, ...args);
    }

    function escapeHtml(str) {
        if (str === null || str === undefined || str === '') return '';
        return String(str)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#039;');
    }

    // 欠損データのコード→表示名。未知のコードは将来の追加に備えてコードへfallbackする。
    function missingInputLabel(code) {
        const labels = {
            'SLA': t('customerSuccess.health.missing.sla'),
            'SLA_BREACH_TIMESTAMP_HISTORICAL_UNKNOWN': t('customerSuccess.health.missing.slaHistoricalUnknown'),
            'CSAT': t('customerSuccess.health.missing.csat'),
            'INVOICE': t('customerSuccess.health.missing.invoice'),
            'QBR': t('customerSuccess.health.missing.qbr')
        };
        return labels[code] || String(code);
    }

    // 要因内訳の項目→表示名と値の単位。表示順は減点の内訳として固定する。
    function factorRows(breakdown) {
        const definitions = [
            ['openP0Deduction', t('customerSuccess.health.factor.openP0'), 'points'],
            ['openP1Deduction', t('customerSuccess.health.factor.openP1'), 'points'],
            ['slaBreachDeduction', t('customerSuccess.health.factor.slaBreach'), 'points'],
            ['slaBreachHistoricalUnknownCount', t('customerSuccess.health.factor.slaHistoricalUnknown'), 'count'],
            ['csatDeduction', t('customerSuccess.health.factor.csat'), 'points'],
            ['arDeduction', t('customerSuccess.health.factor.ar'), 'points'],
            ['qbrDeduction', t('customerSuccess.health.factor.qbr'), 'points']
        ];
        const rows = [];
        const known = {};
        definitions.forEach(function (def) {
            known[def[0]] = true;
            if (Object.prototype.hasOwnProperty.call(breakdown, def[0])) {
                const value = breakdown[def[0]];
                rows.push({
                    label: def[1],
                    value: def[2] === 'count'
                        ? t('customerSuccess.health.countUnit', value)
                        : t('customerSuccess.health.points', value)
                });
            }
        });
        Object.keys(breakdown).forEach(function (k) {
            if (!known[k]) {
                rows.push({ label: k, value: String(breakdown[k]) });
            }
        });
        return rows;
    }

    function getHealthBadge(status, score) {
        if (status === 'HEALTHY') {
            return `<span class="badge bg-success"><i class="bi bi-check-circle-fill me-1"></i>${escapeHtml(t('customerSuccess.health.badge.healthy', score))}</span>`;
        } else if (status === 'WARNING') {
            return `<span class="badge bg-warning text-dark"><i class="bi bi-exclamation-triangle-fill me-1"></i>${escapeHtml(t('customerSuccess.health.badge.warning', score))}</span>`;
        } else {
            return `<span class="badge bg-danger"><i class="bi bi-exclamation-octagon-fill me-1"></i>${escapeHtml(t('customerSuccess.health.badge.critical', score))}</span>`;
        }
    }

    // 定例会記録一覧の状態（#354）
    let qbrPage = 1;
    const qbrPageSize = 10;
    let qbrTotal = 0;
    let qbrCustomerId = null;
    let qbrCustomerName = '';

    function init() {
        loadHealthData();
        loadCustomerOptions();
        loadQbrList();

        // モーダルを開くたびに候補を取り直す（選択中の顧客は保持する。#356）。
        $('#qbrModal').on('show.bs.modal', function () {
            const $select = $('#qbrCustomerId');
            loadCustomerOptions($select.val(), $select.find('option:selected').text());
        });

        $('#btnOpenQbrModal').on('click', function () {
            resetQbrForm();
        });

        $('#btnSearchQbr').on('click', function () {
            qbrPage = 1;
            loadQbrList();
        });

        $('#qbrKeyword').on('keydown', function (e) {
            if (e.key === 'Enter' && !e.isComposing && e.keyCode !== 229) {
                e.preventDefault();
                qbrPage = 1;
                loadQbrList();
            }
        });

        $('#btnClearQbrCustomerFilter').on('click', function () {
            qbrCustomerId = null;
            qbrCustomerName = '';
            qbrPage = 1;
            updateQbrFilterChip();
            loadQbrList();
        });

        $('#btnQbrPrevPage').on('click', function () {
            if (qbrPage > 1) {
                qbrPage--;
                loadQbrList();
            }
        });

        $('#btnQbrNextPage').on('click', function () {
            if (qbrPage * qbrPageSize < qbrTotal) {
                qbrPage++;
                loadQbrList();
            }
        });

        $('#btnSearchHealth').on('click', function () {
            loadHealthData();
        });

        // 顧客名の検索欄で Enter を押しても検索する（#359）。IME変換確定のEnterでは検索しない。
        $('#healthKeyword').on('keydown', function (e) {
            if (e.key === 'Enter' && !e.isComposing && e.keyCode !== 229) {
                e.preventDefault();
                loadHealthData();
            }
        });

        $('#btnGenerateSnapshot').on('click', function () {
            generateSnapshot();
        });

        $('#qbrForm').on('submit', function (e) {
            e.preventDefault();
            saveQbr();
        });
    }

    /**
     * 定例会記録の顧客候補を顧客名で選べるようにする（#356）。
     * 候補は tenant・営業範囲で絞られた /api/customers/options を使う。
     * 現在値が候補に無い場合（範囲外になった・無効化された等）も黙って消さず、
     * 選択中の顧客として保持する。
     */
    function loadCustomerOptions(selectedId, selectedName) {
        $.ajax({
            url: '/api/customers/options',
            type: 'GET',
            success: function (res) {
                if (res.code !== 200) {
                    showCustomerLoadError();
                    return;
                }
                const $select = $('#qbrCustomerId').empty();
                $select.append(`<option value="">${escapeHtml(t('customerSuccess.qbr.selectCustomer'))}</option>`);
                let found = false;
                (res.data || []).forEach(function (c) {
                    if (selectedId && String(c.id) === String(selectedId)) found = true;
                    $select.append(`<option value="${c.id}">${escapeHtml(c.name)}</option>`);
                });
                if (selectedId && !found) {
                    const label = selectedName && selectedName !== t('customerSuccess.qbr.selectCustomer')
                        ? selectedName : t('customerSuccess.qbr.selectedCustomer');
                    $select.append(`<option value="${escapeHtml(selectedId)}">${escapeHtml(label)}</option>`);
                }
                $select.val(selectedId || '');
            },
            error: function () {
                showCustomerLoadError();
            }
        });
    }

    function showCustomerLoadError() {
        if (window.Toast) {
            window.Toast.error(t('customerSuccess.qbr.customerLoadFailed'));
        } else {
            Swal.fire(t('common.error'), t('customerSuccess.qbr.customerLoadFailed'), 'error');
        }
    }

    function loadHealthData() {
        const keyword = $('#healthKeyword').val();
        const status = $('#healthStatusFilter').val();
        const $tbody = $('#healthTableBody');
        $tbody.html(`<tr><td colspan="9" class="text-center text-muted py-4">${escapeHtml(t('common.loading'))}</td></tr>`);

        $.ajax({
            url: '/api/customer-success/health',
            type: 'GET',
            data: { keyword: keyword, healthStatus: status },
            success: function (res) {
                if (res.code === 200) {
                    renderHealthTable(res.data || []);
                } else {
                    $tbody.html(`<tr><td colspan="9" class="text-center text-danger py-4">${escapeHtml(res.message || t('customerSuccess.health.loadError'))}</td></tr>`);
                }
            },
            error: function () {
                $tbody.html(`<tr><td colspan="9" class="text-center text-danger py-4">${escapeHtml(t('error.networkError'))}</td></tr>`);
            }
        });
    }

    function renderHealthTable(list) {
        const $tbody = $('#healthTableBody').empty();
        if (list.length === 0) {
            $tbody.html(`<tr><td colspan="9" class="text-center text-muted py-4">${escapeHtml(t('customerSuccess.health.empty'))}</td></tr>`);
            return;
        }

        list.forEach(function (d) {
            const scoreBar = `
                <div class="progress" style="height: 20px;">
                    <div class="progress-bar ${d.healthScore >= 80 ? 'bg-success' : (d.healthScore >= 50 ? 'bg-warning text-dark' : 'bg-danger')}"
                         role="progressbar" style="width: ${d.healthScore}%;" aria-valuenow="${d.healthScore}" aria-valuemin="0" aria-valuemax="100">
                        ${escapeHtml(t('customerSuccess.health.points', d.healthScore))}
                    </div>
                </div>
            `;

            const missingBadge = (d.missingInputs && d.missingInputs.length > 0)
                ? `<span class="badge bg-secondary" title="${escapeHtml(t('customerSuccess.health.missingTitle'))}">${escapeHtml(d.missingInputs.map(missingInputLabel).join(', '))}</span>`
                : '<span class="text-muted small">-</span>';

            const overdueBadge = d.arOverdueFlag
                ? `<span class="badge bg-danger">${escapeHtml(t('customerSuccess.health.overdue'))}</span>`
                : `<span class="badge bg-success-subtle text-success">${escapeHtml(t('customerSuccess.health.noOverdue'))}</span>`;

            const tr = `
                <tr>
                    <td><strong>${escapeHtml(d.customerName)}</strong></td>
                    <td style="min-width: 140px;">${scoreBar}</td>
                    <td>${getHealthBadge(d.healthStatus, d.healthScore)}</td>
                    <td><span class="badge ${d.openCriticalIssuesCount > 0 ? 'bg-danger' : 'bg-secondary'}">${escapeHtml(t('customerSuccess.health.count', d.openCriticalIssuesCount || 0))}</span></td>
                    <td><span class="badge ${d.slaBreachCount30d > 0 ? 'bg-warning text-dark' : 'bg-secondary'}">${escapeHtml(t('customerSuccess.health.count', d.slaBreachCount30d || 0))}</span></td>
                    <td><strong>${escapeHtml(d.avgCsatScore ? t('customerSuccess.health.csatValue', d.avgCsatScore) : t('customerSuccess.health.csatNone'))}</strong></td>
                    <td>${overdueBadge}</td>
                    <td>${missingBadge}</td>
                    <td class="text-end">
                        <button type="button" class="btn btn-outline-info btn-sm btn-show-factors"
                                data-customer-id="${d.customerId}"
                                data-customer-name="${escapeHtml(d.customerName)}"
                                data-score="${d.healthScore}"
                                data-explanation="${escapeHtml(d.factorsExplanation || '')}"
                                data-breakdown='${escapeHtml(JSON.stringify(d.factorBreakdown || {}))}'>
                            <i class="bi bi-info-circle me-1"></i>${escapeHtml(t('customerSuccess.health.factors'))}
                        </button>
                        <button type="button" class="btn btn-outline-secondary btn-sm btn-show-qbrs"
                                data-customer-id="${d.customerId}"
                                data-customer-name="${escapeHtml(d.customerName)}">
                            <i class="bi bi-journal-text me-1"></i>${escapeHtml(t('customerSuccess.qbr.showRecords'))}
                        </button>
                    </td>
                </tr>
            `;
            $tbody.append(tr);
        });

        $('.btn-show-qbrs').on('click', function () {
            qbrCustomerId = $(this).data('customer-id');
            qbrCustomerName = $(this).data('customer-name');
            qbrPage = 1;
            updateQbrFilterChip();
            loadQbrList();
            const card = document.getElementById('qbrListCard');
            if (card && card.scrollIntoView) card.scrollIntoView({ behavior: 'smooth' });
        });

        $('.btn-show-factors').on('click', function () {
            const custName = $(this).data('customer-name');
            const score = $(this).data('score');
            const explanation = $(this).data('explanation');
            const breakdown = $(this).data('breakdown');

            let detailHtml = `<p><strong>${escapeHtml(t('customerSuccess.health.totalScore'))}</strong> ${escapeHtml(t('customerSuccess.health.points', score))}</p>`;
            detailHtml += `<p><strong>${escapeHtml(t('customerSuccess.health.deductions'))}</strong> ${escapeHtml(explanation || t('customerSuccess.health.noDeduction'))}</p>`;
            detailHtml += `<hr/><p class="mb-1 text-muted small"><strong>${escapeHtml(t('customerSuccess.health.detailMetrics'))}</strong></p><ul>`;
            factorRows(breakdown || {}).forEach(function (row) {
                detailHtml += `<li>${escapeHtml(row.label)}: ${escapeHtml(row.value)}</li>`;
            });
            detailHtml += `</ul>`;

            Swal.fire({
                titleText: t('customerSuccess.health.factorsTitle', String(custName)),
                html: detailHtml,
                icon: 'info',
                confirmButtonText: t('common.close')
            });
        });
    }

    function generateSnapshot() {
        Swal.fire({
            title: t('customerSuccess.health.generateSnapshot'),
            text: t('customerSuccess.snapshot.confirm'),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: t('customerSuccess.snapshot.create'),
            cancelButtonText: t('common.cancel')
        }).then(function (result) {
            if (result.isConfirmed) {
                $.ajax({
                    url: '/api/customer-success/health/snapshots',
                    type: 'POST',
                    headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
                    success: function (res) {
                        if (res.code === 200) {
                            if (window.Toast) {
                                window.Toast.success(t('customerSuccess.snapshot.created'));
                            } else {
                                Swal.fire(t('customerSuccess.snapshot.done'), t('customerSuccess.snapshot.created'), 'success');
                            }
                            loadHealthData();
                        } else {
                            Swal.fire(t('common.error'), res.message || t('customerSuccess.snapshot.failed'), 'error');
                        }
                    },
                    error: function (xhr) {
                        const msg = xhr.responseJSON ? xhr.responseJSON.message : t('error.networkError');
                        Swal.fire(t('common.error'), msg, 'error');
                    }
                });
            }
        });
    }

    function updateQbrFilterChip() {
        const $chip = $('#qbrCustomerFilterChip');
        if (qbrCustomerId) {
            $('#qbrCustomerFilterLabel').text(t('customerSuccess.qbr.filterCustomer', String(qbrCustomerName || '')));
            $chip.removeClass('d-none').addClass('d-flex');
        } else {
            $chip.addClass('d-none').removeClass('d-flex');
        }
    }

    function loadQbrList() {
        const $tbody = $('#qbrTableBody');
        $tbody.html(`<tr><td colspan="5" class="text-center text-muted py-4">${escapeHtml(t('common.loading'))}</td></tr>`);
        $.ajax({
            url: '/api/customer-success/qbrs',
            type: 'GET',
            data: {
                current: qbrPage,
                size: qbrPageSize,
                customerId: qbrCustomerId || '',
                keyword: $('#qbrKeyword').val() || ''
            },
            success: function (res) {
                if (res.code === 200 && res.data) {
                    qbrTotal = res.data.total || 0;
                    // 最終ページの最後の1件を削除した直後などは前のページへ戻る。
                    if ((res.data.records || []).length === 0 && qbrTotal > 0 && qbrPage > 1) {
                        qbrPage--;
                        loadQbrList();
                        return;
                    }
                    renderQbrList(res.data.records || []);
                } else {
                    $tbody.html(`<tr><td colspan="5" class="text-center text-danger py-4">${escapeHtml(res.message || t('customerSuccess.qbr.loadError'))}</td></tr>`);
                }
            },
            error: function () {
                $tbody.html(`<tr><td colspan="5" class="text-center text-danger py-4">${escapeHtml(t('error.networkError'))}</td></tr>`);
            }
        });
    }

    function renderQbrList(list) {
        const $tbody = $('#qbrTableBody').empty();
        if (list.length === 0) {
            $tbody.html(`<tr><td colspan="5" class="text-center text-muted py-4">${escapeHtml(t('customerSuccess.qbr.empty'))}</td></tr>`);
        } else {
            list.forEach(function (q) {
                $tbody.append(`
                <tr>
                    <td>${escapeHtml(q.meetingDate || '-')}</td>
                    <td><strong>${escapeHtml(q.customerName || '-')}</strong></td>
                    <td>${escapeHtml(q.title || '-')}</td>
                    <td>${escapeHtml(q.attendees || '-')}</td>
                    <td class="text-end">
                        <button type="button" class="btn btn-outline-info btn-sm btn-qbr-detail" data-qbr-id="${q.id}">
                            <i class="bi bi-eye me-1"></i>${escapeHtml(t('common.detail'))}
                        </button>
                        <button type="button" class="btn btn-outline-primary btn-sm btn-qbr-edit" data-qbr-id="${q.id}">
                            <i class="bi bi-pencil me-1"></i>${escapeHtml(t('common.edit'))}
                        </button>
                        <button type="button" class="btn btn-outline-danger btn-sm btn-qbr-delete"
                                data-qbr-id="${q.id}" data-qbr-title="${escapeHtml(q.title || '')}">
                            <i class="bi bi-trash me-1"></i>${escapeHtml(t('common.delete'))}
                        </button>
                    </td>
                </tr>`);
            });
        }
        const from = qbrTotal === 0 ? 0 : (qbrPage - 1) * qbrPageSize + 1;
        const to = Math.min(qbrPage * qbrPageSize, qbrTotal);
        $('#qbrPageInfo').text(t('common.page.info', qbrTotal, from, to));
        $('#btnQbrPrevPage').prop('disabled', qbrPage <= 1);
        $('#btnQbrNextPage').prop('disabled', qbrPage * qbrPageSize >= qbrTotal);

        $('.btn-qbr-detail').on('click', function () {
            openQbrDetail($(this).data('qbr-id'));
        });
        $('.btn-qbr-edit').on('click', function () {
            openQbrEdit($(this).data('qbr-id'));
        });
        $('.btn-qbr-delete').on('click', function () {
            deleteQbr($(this).data('qbr-id'), $(this).data('qbr-title'));
        });
    }

    function fetchQbr(id, onSuccess) {
        $.ajax({
            url: '/api/customer-success/qbrs/' + encodeURIComponent(id),
            type: 'GET',
            success: function (res) {
                if (res.code === 200 && res.data) {
                    onSuccess(res.data);
                } else {
                    Swal.fire(t('common.error'), res.message || t('customerSuccess.qbr.loadError'), 'error');
                }
            },
            error: function (xhr) {
                const msg = xhr.responseJSON ? xhr.responseJSON.message : t('error.networkError');
                Swal.fire(t('common.error'), msg, 'error');
            }
        });
    }

    function detailRow(labelKey, value) {
        return `<div class="row mb-2"><div class="col-md-3 text-muted">${escapeHtml(t(labelKey))}</div>`
            + `<div class="col-md-9" style="white-space: pre-wrap;">${escapeHtml(value || '-')}</div></div>`;
    }

    function openQbrDetail(id) {
        fetchQbr(id, function (q) {
            $('#qbrDetailBody').html(
                detailRow('customerSuccess.health.col.customer', q.customerName)
                + detailRow('customerSuccess.qbr.meetingDate', q.meetingDate)
                + detailRow('customerSuccess.qbr.title', q.title)
                + detailRow('customerSuccess.qbr.attendees', q.attendees)
                + detailRow('customerSuccess.qbr.agenda', q.agenda)
                + detailRow('customerSuccess.qbr.minutes', q.minutes)
                + detailRow('customerSuccess.qbr.actionItems', q.actionItems)
                + detailRow('common.createdBy', q.createdByName)
                + detailRow('common.createdAt', q.createdAt ? String(q.createdAt).replace('T', ' ').substring(0, 16) : '-')
            );
            bootstrap.Modal.getOrCreateInstance(document.getElementById('qbrDetailModal')).show();
        });
    }

    function resetQbrForm() {
        $('#qbrForm')[0].reset();
        $('#qbrId').val('');
        $('#qbrModalTitle').text(t('customerSuccess.qbr.modalTitle'));
    }

    function openQbrEdit(id) {
        fetchQbr(id, function (q) {
            resetQbrForm();
            $('#qbrId').val(q.id);
            const $customerSelect = $('#qbrCustomerId');
            if ($customerSelect.find('option[value="' + q.customerId + '"]').length === 0) {
                $customerSelect.append(`<option value="${q.customerId}">${escapeHtml(q.customerName || t('customerSuccess.qbr.selectedCustomer'))}</option>`);
            }
            $customerSelect.val(q.customerId);
            $('#qbrMeetingDate').val(q.meetingDate || '');
            $('#qbrTitle').val(q.title || '');
            $('#qbrAttendees').val(q.attendees || '');
            $('#qbrAgenda').val(q.agenda || '');
            $('#qbrMinutes').val(q.minutes || '');
            $('#qbrActionItems').val(q.actionItems || '');
            $('#qbrModalTitle').text(t('customerSuccess.qbr.editTitle'));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('qbrModal')).show();
        });
    }

    function deleteQbr(id, title) {
        Swal.fire({
            title: t('customerSuccess.qbr.deleteConfirmTitle'),
            text: t('customerSuccess.qbr.deleteConfirmText', String(title || '')),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('common.delete'),
            cancelButtonText: t('common.cancel'),
            confirmButtonColor: '#dc3545'
        }).then(function (result) {
            if (!result.isConfirmed) return;
            $.ajax({
                url: '/api/customer-success/qbrs/' + encodeURIComponent(id),
                type: 'DELETE',
                headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
                success: function (res) {
                    if (res.code === 200) {
                        if (window.Toast) window.Toast.success(t('customerSuccess.qbr.deleted'));
                        loadQbrList();
                        loadHealthData();
                    } else {
                        Swal.fire(t('common.error'), res.message || t('error.saveFailed'), 'error');
                    }
                },
                error: function (xhr) {
                    const msg = xhr.responseJSON ? xhr.responseJSON.message : t('error.networkError');
                    Swal.fire(t('common.error'), msg, 'error');
                }
            });
        });
    }

    function saveQbr() {
        const qbrId = $('#qbrId').val();
        const payload = {
            customerId: $('#qbrCustomerId').val() ? Number($('#qbrCustomerId').val()) : null,
            title: $('#qbrTitle').val(),
            meetingDate: $('#qbrMeetingDate').val(),
            attendees: $('#qbrAttendees').val(),
            agenda: $('#qbrAgenda').val(),
            minutes: $('#qbrMinutes').val(),
            actionItems: $('#qbrActionItems').val()
        };

        $.ajax({
            url: qbrId ? '/api/customer-success/qbrs/' + encodeURIComponent(qbrId) : '/api/customer-success/qbrs',
            type: qbrId ? 'PUT' : 'POST',
            contentType: 'application/json',
            headers: window.SES && window.SES.csrf ? window.SES.csrf.header() : {},
            data: JSON.stringify(payload),
            success: function (res) {
                if (res.code === 200) {
                    $('#qbrModal').modal('hide');
                    resetQbrForm();
                    const message = qbrId ? t('customerSuccess.qbr.updated') : t('customerSuccess.qbr.saved');
                    if (window.Toast) {
                        window.Toast.success(message);
                    } else {
                        Swal.fire(t('customerSuccess.qbr.savedTitle'), message, 'success');
                    }
                    loadQbrList();
                    loadHealthData();
                } else {
                    Swal.fire(t('common.error'), res.message || t('error.saveFailed'), 'error');
                }
            },
            error: function (xhr) {
                const msg = xhr.responseJSON ? xhr.responseJSON.message : t('error.networkError');
                Swal.fire(t('common.error'), msg, 'error');
            }
        });
    }

    $(document).ready(init);
})(window, jQuery);
