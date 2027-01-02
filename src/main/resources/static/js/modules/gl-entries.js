/* 仕訳・下書き・取消・訂正・証憑 */
(function (root) {
    'use strict';

    /* 元データからの逆リンクで開く仕訳の選び方。
       請求書は売上計上（sourceType=INVOICE）を開く。入金・返還・振替が後から付いても
       最新の1件に化けないよう、取消されていない計上のうち最新のものを選ぶ。
       計上が無ければ（返還請求書だけ等）取消されていない最新の仕訳に落とす。 */
    function isActiveEntry(e) {
        return !!e && !e.reversed && e.entryType !== 'REVERSAL';
    }

    function lastOf(list) {
        return list.length ? list[list.length - 1] : null;
    }

    function pickInvoiceEntry(list) {
        const entries = Array.isArray(list) ? list : [];
        const accruals = entries.filter(function (e) { return e.sourceType === 'INVOICE'; });
        return lastOf(accruals.filter(isActiveEntry)) || lastOf(accruals)
            || lastOf(entries.filter(isActiveEntry)) || lastOf(entries);
    }

    /* 逆リンク先の仕訳の種類（選択一覧・関連リンクの表示名）。
       BP支払は計上と支払で sourceType が同じため sourceEvent で分ける。 */
    function sourceEntryKind(e) {
        if (!e) return '';
        if (e.entryType === 'REVERSAL') return 'REVERSAL';
        if (e.sourceType === 'BP_PAYMENT') {
            if (e.sourceEvent === 'BP_PAYMENT_ACCRUED') return 'BP_ACCRUED';
            if (e.sourceEvent === 'BP_PAYMENT_PAID') return 'BP_PAID';
        }
        return e.sourceType || '';
    }

    root.GLEntries = {
        pickInvoiceEntry: pickInvoiceEntry,
        sourceEntryKind: sourceEntryKind,
        isActiveEntry: isActiveEntry
    };

    if (typeof $ === 'undefined') return;

    $(function () {

    const tx = function (key, args) { return SES.i18n.t(key, args || []); };
    let entityId = null;
    let accounts = [];
    let bankAccounts = [];
    let taxCodes = [];
    let templates = [];
    let activeEntry = null;
    /* 逆リンクで来たときの同じ元データの仕訳一覧。詳細から他の仕訳へ辿れるようにする。 */
    let relatedSourceEntries = [];
    let directPost = null;
    let correctMode = false;
    let postedPage = 1;
    let lineSeq = 0;
    const POSTED_PAGE_SIZE = 50;

    function loadMasters() {
        if (!entityId) return $.Deferred().resolve().promise();
        const bankDeferred = $.Deferred();
        GL.api('/api/general-ledger/bank-statements/accounts?legalEntityId=' + entityId)
            .then(function (list) { bankAccounts = list || []; bankDeferred.resolve(); })
            .fail(function () { bankAccounts = []; bankDeferred.resolve(); });
        return $.when(
            /* 無効科目も読み込む。候補には出さないが、下書き明細が使っている科目は
               現在値として表示・保持する（出さないと科目欄が空に見える） */
            GL.api('/api/general-ledger/accounts?legalEntityId=' + entityId + '&includeDisabled=true').then(function (list) { accounts = list || []; }),
            GL.api('/api/general-ledger/tax-codes').then(function (list) { taxCodes = list || []; }),
            GL.api('/api/general-ledger/templates').then(function (list) {
                templates = list || [];
                const $sel = $('#enTemplateSelect').empty().append('<option value="">—</option>');
                templates.forEach(function (t) {
                    $sel.append('<option value="' + t.id + '">' + GL.esc(t.name) + '</option>');
                });
            }),
            bankDeferred.promise()
        );
    }

    function isEnabledAccount(a) {
        return a.enabled !== 0;
    }

    function accountLabel(a) {
        return a.code + ' ' + a.name
            + (isEnabledAccount(a) ? '' : '（' + SES.i18n.t('gl.account.disabled', '無効') + '）');
    }

    /* 文字入力からの解決は有効な科目だけ（無効科目を新規に選べないようにする）。
       明細の現在値である無効科目は隠しID側で保持する */
    function findEnabledAccountByText(val) {
        const code = val.split(' ')[0];
        return accounts.find(function (a) {
            return isEnabledAccount(a) && (a.code === code || (a.code + ' ' + a.name) === val || a.name === val);
        }) || null;
    }

    function isBankAccount(acct) {
        return !!acct && (acct.subledgerType === 'BANK_ACCOUNT' || acct.code === '1120');
    }

    function bankAccountLabel(a) {
        return ((a.bankName || '') + ' ' + (a.branchName || '') + ' ' + (a.accountNumber || '')).trim();
    }

    function bankAccountOptionsHtml(selectedId) {
        let html = '<option value="">—</option>';
        bankAccounts.forEach(function (a) {
            const sel = selectedId != null && String(selectedId) === String(a.bankAccountId) ? ' selected' : '';
            html += '<option value="' + GL.esc(a.bankAccountId) + '"' + sel + '>' + GL.esc(bankAccountLabel(a)) + '</option>';
        });
        return html;
    }

    function findSelectedAccount($tr) {
        const acctIdVal = $tr.find('.ln-acct-id').val();
        if (acctIdVal) {
            const byId = accounts.find(function (a) { return String(a.id) === String(acctIdVal); });
            if (byId) return byId;
        }
        const val = ($tr.find('.ln-acct-input').val() || '').trim();
        if (!val) return null;
        return findEnabledAccountByText(val);
    }

    function syncSubledgerControl($tr) {
        const acct = findSelectedAccount($tr);
        const bank = isBankAccount(acct);
        $tr.find('.ln-bank-account').toggleClass('d-none', !bank);
        $tr.find('.ln-partner').toggleClass('d-none', bank);
    }

    function loadDrafts() {
        if (!entityId) return;
        GL.api('/api/general-ledger/drafts?legalEntityId=' + entityId).then(function (list) {
            const $b = $('#glDraftBody').empty();
            if (!list || list.length === 0) {
                $b.append('<tr><td colspan="7" class="text-center text-muted py-3">' + GL.esc(tx('gl.js.empty')) + '</td></tr>');
                return;
            }
            list.forEach(function (d) {
                const balanced = Number(d.difference) === 0 && Number(d.totalDebit) > 0;
                $b.append('<tr><td>' + GL.esc(d.transactionDate) + '</td><td>' + GL.esc(GL.label('entryType', d.entryType)) + '</td>'
                    + '<td>' + GL.esc(d.summary) + '</td>'
                    + '<td class="text-end">' + GL.yen(d.totalDebit) + '</td>'
                    + '<td class="text-end">' + GL.yen(d.totalCredit) + '</td>'
                    + '<td class="text-end ' + (balanced ? 'text-success' : 'text-danger fw-bold') + '">' + GL.yen(d.difference) + '</td>'
                    + '<td class="text-nowrap">'
                    + '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-edit-draft me-1" data-id="' + d.id + '">' + GL.esc(tx('common.edit')) + '</button>'
                    + '<button type="button" data-gl-write class="btn btn-sm btn-primary btn-post-draft me-1" data-id="' + d.id + '" data-version="' + (d.version == null ? '' : d.version) + '"' + (balanced ? '' : ' disabled') + '>' + GL.esc(tx('gl.entries.js.post')) + '</button>'
                    + '<button type="button" data-gl-write class="btn btn-sm btn-outline-danger btn-del-draft" data-id="' + d.id + '">' + GL.esc(tx('common.delete')) + '</button>'
                    + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadPosted() {
        if (!entityId) return;
        if ($('#epFrom').val() && $('#epTo').val() && $('#epFrom').val() > $('#epTo').val()) {
            const text = tx('error.gl.validation.dateOrder');
            GL.notifyWarn(text);
            $('#glPostedBody').html('<tr><td colspan="8" class="text-center text-warning py-3">' + GL.esc(text) + '</td></tr>');
            $('#glPostedPager').empty();
            return;
        }
        const params = new URLSearchParams({ legalEntityId: entityId, page: postedPage, size: POSTED_PAGE_SIZE });
        if ($('#epFrom').val()) params.set('dateFrom', $('#epFrom').val());
        if ($('#epTo').val()) params.set('dateTo', $('#epTo').val());
        if ($('#epSummary').val()) params.set('summary', $('#epSummary').val());
        if ($('#epType').val()) params.set('entryType', $('#epType').val());

        GL.api('/api/general-ledger/books/journal?' + params.toString()).then(function (page) {
            const $b = $('#glPostedBody').empty();
            const list = (page && page.items) ? page.items : [];
            if (list.length === 0) {
                $b.append('<tr><td colspan="8" class="text-center text-muted py-3">' + GL.esc(tx('gl.js.empty')) + '</td></tr>');
                $('#glPostedPager').empty();
                return;
            }
            list.forEach(function (e) {
                $b.append('<tr><td>' + GL.esc(e.entryNumber) + '</td><td>' + GL.esc(e.transactionDate) + '</td>'
                    + '<td>' + GL.esc(GL.label('entryType', e.entryType)) + '</td><td>' + GL.esc(e.summary) + '</td>'
                    + '<td class="text-end">' + GL.yen(e.totalDebit) + '</td>'
                    + '<td class="text-end">' + GL.yen(e.totalCredit) + '</td>'
                    + '<td>' + GL.entryBadges(e) + '</td>'
                    + '<td><button type="button" class="btn btn-sm btn-outline-secondary btn-view-entry" data-id="' + e.id + '">' + GL.esc(tx('common.detail')) + '</button></td></tr>');
            });
            const total = Number(page.total || 0);
            const cur = Number(page.page || 1);
            const sz = Number(page.size || POSTED_PAGE_SIZE);
            const totalPages = Math.max(1, Math.ceil(total / sz));
            const start = (cur - 1) * sz + 1;
            const end = Math.min(total, cur * sz);
            $('#glPostedPager').html(
                '<span class="small text-muted">' + GL.esc(tx('gl.js.pager', [start, end, total])) + '</span>'
                + '<div class="btn-group btn-group-sm">'
                + '<button type="button" class="btn btn-outline-secondary" id="epPrev"' + (cur <= 1 ? ' disabled' : '') + '>' + GL.esc(tx('gl.js.prev')) + '</button>'
                + '<button type="button" class="btn btn-outline-secondary" id="epNext"' + (cur >= totalPages ? ' disabled' : '') + '>' + GL.esc(tx('gl.js.next')) + '</button>'
                + '</div>'
            );
        }).fail(GL.notifyError);
    }

    function loadPending() {
        if (!entityId) return;
        GL.api('/api/general-ledger/closing/pending?legalEntityId=' + entityId).then(function (list) {
            const $b = $('#glPendingBody').empty();
            if (!list || list.length === 0) {
                $b.append('<tr><td colspan="6" class="text-center text-muted py-3">' + GL.esc(tx('gl.js.empty')) + '</td></tr>');
                return;
            }
            list.forEach(function (p) {
                const badgeCls = p.status === 'PENDING' ? 'bg-warning text-dark'
                    : (p.status === 'RESOLVED' ? 'bg-success' : 'bg-secondary');
                const retryBtn = (p.status === 'PENDING' && p.postingRequestId)
                    ? '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary me-1 btn-retry-pending" data-id="' + p.id + '">' + GL.esc(SES.i18n.t('gl.pending.retry', 'もう一度作る')) + '</button>'
                    : '';
                const actionHtml = p.status === 'PENDING'
                    ? retryBtn + '<button type="button" data-gl-write class="btn btn-sm btn-outline-secondary btn-ignore-pending" data-id="' + p.id + '">' + GL.esc(SES.i18n.t('gl.pending.ignore', '無視する')) + '</button>'
                    : '';
                $b.append('<tr><td>' + GL.esc(p.workMonth) + '</td>'
                    + '<td>' + GL.esc(GL.label('sourceType', p.sourceType)) + ' #' + GL.esc(p.sourceId) + '</td>'
                    + '<td>' + GL.esc(p.reasonMessage) + '</td>'
                    + '<td><span class="badge ' + badgeCls + '">' + GL.esc(GL.label('pendingStatus', p.status)) + '</span></td>'
                    + '<td class="small">' + GL.esc(p.resolutionNote || '') + '</td>'
                    + '<td>' + actionHtml + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function accountSuggestItems() {
        return accounts.filter(isEnabledAccount).map(function (a) {
            return { value: a.code + ' ' + a.name, label: a.category, id: a.id, code: a.code };
        });
    }

    function taxOptionsHtml(selected) {
        let html = '<option value="">' + GL.esc(tx('gl.entries.js.none')) + '</option>';
        taxCodes.forEach(function (t) {
            const sel = selected === t.code ? ' selected' : '';
            html += '<option value="' + GL.esc(t.code) + '"' + sel + '>' + GL.esc(GL.taxCodeLabel(taxCodes, t.code)) + '</option>';
        });
        return html;
    }

    function addLineRow(data) {
        const d = data || { side: 'DEBIT', amount: '' };
        const acct = accounts.find(function (a) { return a.id === d.accountId; });
        const acctText = acct ? accountLabel(acct) : '';
        const $tr = $('<tr></tr>');
        const no = ++lineSeq;
        /* 1明細をカードにするため、列の見出しの代わりに欄ごとのラベルを付ける（#1724） */
        const cell = function (col, labelKey, field, required, html) {
            return '<td class="gl-col-' + col + '"><label class="gl-line-label" for="enLine' + no + field + '">' + GL.esc(tx(labelKey))
                + (required ? ' <span class="text-danger" title="' + GL.esc(tx('gl.entries.js.required')) + '">*</span>' : '') + '</label>' + html + '</td>';
        };
        const ids = function (field) { return ' id="enLine' + no + field + '" name="enLine' + no + field + '"'; };
        $tr.append(cell(2, 'gl.entry.side', 'Side', true, '<select' + ids('Side') + ' class="form-select form-select-sm ln-side">'
            + '<option value="DEBIT"' + (d.side === 'DEBIT' ? ' selected' : '') + '>' + GL.esc(GL.label('normalBalance', 'DEBIT')) + '</option>'
            + '<option value="CREDIT"' + (d.side === 'CREDIT' ? ' selected' : '') + '>' + GL.esc(GL.label('normalBalance', 'CREDIT')) + '</option>'
            + '</select>'));
        $tr.append(cell(4, 'gl.entry.account', 'Account', true, '<input type="text"' + ids('Account') + ' class="form-control form-control-sm ln-acct-input" data-suggest="gl-account" value="' + GL.esc(acctText) + '" placeholder="' + GL.esc(tx('gl.entries.js.accountPlaceholder')) + '">'
            + '<input type="hidden" class="ln-acct-id" value="' + GL.esc(d.accountId || '') + '">'));
        $tr.append(cell(2, 'gl.entry.amount', 'Amount', true, '<input type="number" step="1" min="1"' + ids('Amount') + ' class="form-control form-control-sm text-end ln-amount" value="' + GL.esc(d.amount || '') + '">'));
        $tr.append(cell(3, 'gl.entry.taxCode', 'Tax', false, '<select' + ids('Tax') + ' class="form-select form-select-sm ln-tax">' + taxOptionsHtml(d.taxCode) + '</select>'));
        $tr.append('<td class="gl-col-1 gl-line-remove"><button type="button" data-gl-write class="btn btn-sm btn-outline-danger ln-remove" aria-label="' + GL.esc(tx('gl.entries.js.removeLine')) + '" title="' + GL.esc(tx('gl.entries.js.removeLine')) + '">&times;</button></td>');
        $tr.append(cell(2, 'gl.entry.taxAmount', 'TaxAmount', false, '<input type="number" step="1" min="0"' + ids('TaxAmount') + ' class="form-control form-control-sm text-end ln-tax-amt" value="' + GL.esc(d.taxAmount || 0) + '">'));
        $tr.append(cell(2, 'gl.entry.partner', 'Partner', false, '<input type="text"' + ids('Partner') + ' class="form-control form-control-sm ln-partner" value="' + GL.esc(d.subledgerName || '') + '">'
            + '<select name="enLine' + no + 'Bank" aria-label="' + GL.esc(GL.label('subledgerType', 'BANK_ACCOUNT')) + '" class="form-select form-select-sm ln-bank-account d-none">' + bankAccountOptionsHtml(d.subledgerType === 'BANK_ACCOUNT' ? d.subledgerId : null) + '</select>'));
        $tr.append(cell(2, 'gl.entry.regNo', 'RegNo', false, '<input type="text" maxlength="20"' + ids('RegNo') + ' class="form-control form-control-sm ln-reg-no" value="' + GL.esc(d.counterpartyRegNo || '') + '" placeholder="T...">'));
        const invRegVal = (d.invoiceRegistered === 1 || d.invoiceRegistered === 0) ? String(d.invoiceRegistered) : '';
        $tr.append(cell(1, 'gl.entry.invReg', 'InvReg', false, '<select' + ids('InvReg') + ' class="form-select form-select-sm ln-inv-reg">'
            + '<option value=""' + (invRegVal === '' ? ' selected' : '') + '>—</option>'
            + '<option value="1"' + (invRegVal === '1' ? ' selected' : '') + '>' + GL.esc(tx('gl.entries.js.yes')) + '</option>'
            + '<option value="0"' + (invRegVal === '0' ? ' selected' : '') + '>' + GL.esc(tx('gl.entries.js.no')) + '</option>'
            + '</select>'));
        $tr.append(cell(1, 'gl.entry.qty', 'Qty', false, '<input type="number" step="0.01"' + ids('Qty') + ' class="form-control form-control-sm text-end ln-qty" value="' + GL.esc(d.quantity == null ? '' : d.quantity) + '">'));
        $tr.append(cell(2, 'gl.entry.unitPrice', 'UnitPrice', false, '<input type="number" step="0.01"' + ids('UnitPrice') + ' class="form-control form-control-sm text-end ln-unit-price" value="' + GL.esc(d.unitPrice == null ? '' : d.unitPrice) + '">'));
        $tr.append(cell(2, 'gl.entry.lineDesc', 'Desc', false, '<input type="text"' + ids('Desc') + ' class="form-control form-control-sm ln-desc" value="' + GL.esc(d.description || '') + '">'));
        $('#enLinesBody').append($tr);

        const inputEl = $tr.find('.ln-acct-input')[0];
        if (window.SES && SES.autocomplete && typeof SES.autocomplete.attach === 'function') {
            SES.autocomplete.attach(inputEl, {
                items: accountSuggestItems(),
                onSelect: function (item) {
                    $tr.find('.ln-acct-id').val(item.id);
                    $tr.find('.ln-acct-input').val(item.value);
                    syncSubledgerControl($tr);
                }
            });
        }
        $tr.find('.ln-acct-input').on('input change blur', function () {
            const val = $(this).val().trim();
            if (!val) {
                $tr.find('.ln-acct-id').val('');
                syncSubledgerControl($tr);
                return;
            }
            /* 明細の現在値（無効科目を含む）へ戻したときだけ、その科目を保持する。
               それ以外は有効な科目だけを解決する */
            const found = (acct && val === accountLabel(acct)) ? acct : findEnabledAccountByText(val);
            // 候補に無い文字へ書き換えた場合は古い科目IDを残さず空にする（中9）
            $tr.find('.ln-acct-id').val(found ? found.id : '');
            syncSubledgerControl($tr);
        });
        syncSubledgerControl($tr);
        recalcTotals();
    }

    function recalcTotals() {
        let debit = 0;
        let credit = 0;
        $('#enLinesBody tr').each(function () {
            const side = $(this).find('.ln-side').val();
            const amt = Number($(this).find('.ln-amount').val() || 0);
            if (side === 'DEBIT') debit += amt; else credit += amt;
        });
        const diff = debit - credit;
        $('#enDebitTotal').text(tx('gl.entries.js.yen', [GL.yen(debit)]));
        $('#enCreditTotal').text(tx('gl.entries.js.yen', [GL.yen(credit)]));
        $('#enDiff').text(tx('gl.entries.js.yen', [GL.yen(diff)]));
        const ok = debit > 0 && credit > 0 && diff === 0;
        const empty = debit === 0 && credit === 0;
        // 未入力は誤りではないため色を付けない。差額があるときだけ赤にする（#1724）
        $('#enDiffWrap').toggleClass('text-success', ok).toggleClass('text-danger', !ok && !empty);
        $('#btnPostEntry').prop('disabled', !ok);
        $('#enPostHint').text(ok ? '' : tx(empty || diff === 0 ? 'gl.entries.js.blockedEmpty' : 'gl.entries.js.blockedUnbalanced'));
    }

    function collectLines() {
        const lines = [];
        $('#enLinesBody tr').each(function () {
            const $tr = $(this);
            const acctVal = $tr.find('.ln-acct-input').val().trim();
            let acctId = $tr.find('.ln-acct-id').val();
            if (!acctId && acctVal) {
                const found = findEnabledAccountByText(acctVal);
                if (found) acctId = found.id;
            }
            const invRegRaw = $tr.find('.ln-inv-reg').val();
            const qtyRaw = $tr.find('.ln-qty').val();
            const unitPriceRaw = $tr.find('.ln-unit-price').val();
            const foundAcct = findSelectedAccount($tr);
            const bank = isBankAccount(foundAcct);
            const bankVal = $tr.find('.ln-bank-account').val();
            const bankObj = bank && bankVal ? bankAccounts.find(function (a) { return String(a.bankAccountId) === String(bankVal); }) : null;
            lines.push({
                side: $tr.find('.ln-side').val(),
                accountId: acctId ? Number(acctId) : null,
                amount: Number($tr.find('.ln-amount').val() || 0),
                taxCode: $tr.find('.ln-tax').val() || null,
                taxAmount: Number($tr.find('.ln-tax-amt').val() || 0),
                subledgerType: bank ? 'BANK_ACCOUNT' : null,
                subledgerId: bankObj ? Number(bankObj.bankAccountId) : null,
                subledgerName: bank ? (bankObj ? bankAccountLabel(bankObj) : null) : ($tr.find('.ln-partner').val() || null),
                counterpartyRegNo: $tr.find('.ln-reg-no').val().trim() || null,
                invoiceRegistered: invRegRaw === '' ? null : Number(invRegRaw),
                quantity: qtyRaw === '' ? null : Number(qtyRaw),
                unitPrice: unitPriceRaw === '' ? null : Number(unitPriceRaw),
                description: $tr.find('.ln-desc').val() || null
            });
        });
        return lines;
    }

    function calcLineTax($tr) {
        const code = $tr.find('.ln-tax').val();
        const amt = Number($tr.find('.ln-amount').val() || 0);
        const txDate = $('#enDate').val() || GL.today();
        if (!code || amt <= 0) {
            $tr.find('.ln-tax-amt').val(0);
            return;
        }
        GL.api('/api/general-ledger/tax-codes/preview?legalEntityId=' + entityId
            + '&taxCode=' + encodeURIComponent(code)
            + '&transactionDate=' + encodeURIComponent(txDate)
            + '&amount=' + amt).then(function (r) {
            $tr.find('.ln-tax-amt').val(r.deductibleTaxAmount);
        });
    }

    function sourceEntryKindLabel(e) {
        const kind = sourceEntryKind(e);
        if (kind === 'BP_ACCRUED') return SES.i18n.t('gl.entry.kind.bpAccrued', 'BP支払の計上');
        if (kind === 'BP_PAID') return SES.i18n.t('gl.entry.kind.bpPaid', 'BP支払の支払');
        if (kind === 'REVERSAL') return GL.label('entryType', 'REVERSAL');
        return GL.label('sourceType', kind);
    }

    function sourceEntryChoiceLabel(e) {
        return sourceEntryKindLabel(e) + ' #' + e.entryNumber + ' ' + (e.transactionDate || '')
            + ' ' + (e.summary || '') + ' ' + tx('gl.entries.js.yen', [GL.yen(e.totalDebit)])
            + (e.reversed ? '（' + SES.i18n.t('gl.entry.reversed', '取消済') + '）' : '');
    }

    /* BP支払・入金のように計上と支払など複数の仕訳がある元データは、
       最新の1件を勝手に開かず、一覧から選んでもらう。 */
    function chooseSourceEntry(list) {
        const html = '<div class="d-grid gap-2 text-start">'
            + list.map(function (e) {
                return '<button type="button" class="btn btn-outline-primary text-start btn-source-entry-choice" data-id="'
                    + e.id + '">' + GL.esc(sourceEntryChoiceLabel(e)) + '</button>';
            }).join('') + '</div>';
        Swal.fire({
            title: SES.i18n.t('gl.entry.chooseSourceEntry', '開く仕訳を選んでください'),
            html: html,
            showConfirmButton: false,
            showCancelButton: true,
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
            didOpen: function () {
                document.querySelectorAll('.btn-source-entry-choice').forEach(function (btn) {
                    btn.addEventListener('click', function () {
                        Swal.close();
                        openEntryDetail(Number(btn.getAttribute('data-id')));
                    });
                });
            }
        });
    }

    function openEntryDetail(id) {
        GL.api('/api/general-ledger/entries/' + id).then(function (e) {
            activeEntry = e;
            const links = [];
            // 「#n」は内部IDでなく仕訳番号。期が違うときだけ期番号も付ける（#1667）
            const entryLink = function (label, id, entryNumber, periodNumber) {
                let text = label;
                if (entryNumber != null) {
                    text += ' #' + entryNumber;
                    if (periodNumber != null && e.periodNumber != null && periodNumber !== e.periodNumber) {
                        text += SES.i18n.t('gl.entry.link.period', [periodNumber], '（第{0}期）');
                    }
                }
                return '<a href="#" class="btn-jump-entry me-2" data-id="' + id + '">' + GL.esc(text) + '</a>';
            };
            if (e.originalEntryId) links.push(entryLink(SES.i18n.t('gl.entry.link.original', '元仕訳'), e.originalEntryId, e.originalEntryNumber, e.originalPeriodNumber));
            if (e.reversalEntryId) links.push(entryLink(SES.i18n.t('gl.entry.link.reversal', '取消仕訳'), e.reversalEntryId, e.reversalEntryNumber, e.reversalPeriodNumber));
            if (e.linkedReversalEntryId) links.push(entryLink(SES.i18n.t('gl.entry.link.reversalOfThis', 'この仕訳の取消'), e.linkedReversalEntryId, e.linkedReversalEntryNumber, e.linkedReversalPeriodNumber));
            (e.linkedCorrections || []).forEach(function (c) {
                links.push(entryLink(SES.i18n.t('gl.entry.link.correction', '訂正仕訳'), c.id, c.entryNumber, c.periodNumber));
            });
            if (['INVOICE', 'INVOICE_PAYMENT', 'INVOICE_RETURN', 'INVOICE_PAYMENT_TRANSFER'].includes(e.sourceType) && e.sourceId && GL.canOpenMenu('invoice')) {
                links.push('<a href="/invoice?highlight=' + e.sourceId + '" class="me-2">' + GL.esc(SES.i18n.t('gl.entry.sourceInvoice', '請求書')) + ' #' + e.sourceId + '</a>');
            }
            if (e.sourceType === 'BP_PAYMENT' && e.sourceId && GL.canOpenMenu('invoice')) {
                links.push('<a href="/invoice?tab=bp-payment&bpPaymentId=' + e.sourceId + '" class="me-2">' + GL.esc(SES.i18n.t('gl.entry.sourceBpPayment', 'BP支払')) + ' #' + e.sourceId + '</a>');
            }
            if (e.sourceType === 'EXPENSE_REQUEST' && e.sourceId && GL.canOpenMenu('expenseManagement')) {
                links.push('<a href="/expenses?openId=' + e.sourceId + '" class="me-2">' + GL.esc(SES.i18n.t('gl.entry.sourceExpense', '経費')) + ' #' + e.sourceId + '</a>');
            }
            /* 同じ元データの他の仕訳（請求書なら入金・返還・振替、BP支払なら計上と支払）。 */
            relatedSourceEntries.forEach(function (rel) {
                if (rel.id !== e.id) {
                    links.push('<a href="#" class="btn-jump-entry me-2" data-id="' + rel.id + '">'
                        + GL.esc(sourceEntryChoiceLabel(rel)) + '</a>');
                }
            });

            let html = '<div class="row g-2 mb-3 small">'
                + '<div class="col-md-3"><strong>' + GL.esc(tx('gl.entry.number')) + ':</strong> ' + GL.esc(e.entryNumber) + '</div>'
                + '<div class="col-md-3"><strong>' + GL.esc(tx('gl.entry.txDate')) + ':</strong> ' + GL.esc(e.transactionDate) + '</div>'
                + '<div class="col-md-3"><strong>' + GL.esc(tx('gl.entry.type')) + ':</strong> ' + GL.esc(GL.label('entryType', e.entryType)) + ' ' + GL.entryBadges(e, true) + '</div>'
                + '<div class="col-md-3"><strong>' + GL.esc(tx('gl.entries.js.enteredAt')) + ':</strong> ' + GL.esc((e.enteredAt || '').replace('T', ' ').slice(0, 19)) + '</div>'
                + '<div class="col-md-6"><strong>' + GL.esc(tx('gl.entry.summary')) + ':</strong> ' + GL.esc(e.summary) + '</div>'
                + '<div class="col-md-3"><strong>' + GL.esc(tx('gl.entries.js.enteredBy')) + ':</strong> ' + GL.esc(e.enteredByName || '') + '</div>'
                + '<div class="col-md-3"><strong>' + GL.esc(tx('gl.entries.js.confirmedBy')) + ':</strong> ' + GL.esc(e.confirmedByName || '') + '</div>';
            if (e.reason) html += '<div class="col-12"><strong>' + GL.esc(tx('gl.common.reason')) + ':</strong> ' + GL.esc(e.reason) + '</div>';
            if (links.length) html += '<div class="col-12"><strong>' + GL.esc(SES.i18n.t('gl.entry.link.related', '関連リンク')) + ':</strong> ' + links.join(' ') + '</div>';
            html += '</div><div class="table-responsive"><table class="table table-sm table-bordered"><thead><tr>' + [['gl.entry.side'], ['gl.entry.account'], ['gl.entries.js.amount', true], ['gl.entry.taxCode'],
                ['gl.entry.taxAmount', true], ['gl.entry.partner'], ['gl.entry.lineDesc']].map(function (c) {
                return '<th' + (c[1] ? ' class="text-end"' : '') + '>' + GL.esc(tx(c[0])) + '</th>';
            }).join('') + '</tr></thead><tbody>';
            (e.lines || []).forEach(function (l) {
                html += '<tr><td>' + GL.esc(GL.label('normalBalance', l.side)) + '</td>'
                    + '<td>' + GL.esc(l.accountCode + ' ' + l.accountName) + '</td>'
                    + '<td class="text-end">' + GL.yen(l.amount) + '</td>'
                    + '<td class="small">' + GL.esc(l.taxCodeName || '—') + (l.taxRate ? ' (' + (Number(l.taxRate) * 100).toFixed(0) + '%)' : '') + '</td>'
                    + '<td class="text-end">' + GL.yen(l.taxAmount) + '</td>'
                    + '<td>' + GL.esc(l.subledgerName || '') + '</td>'
                    + '<td>' + GL.esc(l.description || '') + '</td></tr>';
            });
            html += '</tbody></table></div>';
            if (e.attachments && e.attachments.length > 0) {
                html += '<div class="mt-2 small"><strong>' + GL.esc(tx('gl.entries.js.evidence')) + ':</strong> ';
                e.attachments.forEach(function (att) {
                    html += '<a class="me-3" href="/api/general-ledger/attachments/' + att.id + '/download">' + GL.esc(att.originalName) + '</a>';
                });
                html += '</div>';
            }
            $('#glEntryDetailBody').html(html);
            const isManual = !e.sourceType || e.sourceType === 'MANUAL';
            // 取消だけができる仕訳（決算の税・固定資産の償却と除売却・前払費用の振替）。訂正すると台帳とずれる
            const isReverseOnly = ['YEAR_END_TAX_SETTLEMENT', 'YEAR_END_INCOME_TAX', 'DIVIDEND', 'FIXED_ASSET_DEPRECIATION',
                'FIXED_ASSET_DISPOSAL', 'DEFERRAL_TRANSFER'].indexOf(e.sourceType) >= 0;
            const canReverse = !e.reversed && e.entryType !== 'REVERSAL' && (isManual || isReverseOnly);
            const canCorrect = !e.reversed && e.entryType !== 'REVERSAL' && isManual;
            $('#btnOpenReverse').prop('disabled', !canReverse);
            $('#btnOpenCorrect').prop('disabled', !canCorrect);
            bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryDetailModal')).show();
        }).fail(GL.notifyError);
    }

    $('#btnNewEntry').on('click', function () {
        correctMode = false;
        $('#enDraftId').val('');
        $('#enDraftVersion').val('');
        $('#glEntryModalTitle').text(tx('gl.entries.new'));
        $('#enDate').val(GL.today());
        $('#enType option[value="CORRECTION"]').remove();
        $('#enType').prop('disabled', false).val('NORMAL');
        $('#enSummary').val('');
        $('#enPriorMonth').prop('checked', false);
        $('#enTemplateSelect').val('');
        $('#enLinesBody').empty();
        $('#btnSaveDraft').show();
        addLineRow({ side: 'DEBIT' });
        addLineRow({ side: 'CREDIT' });
        bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryModal')).show();
    });

    $('#enTemplateSelect').on('change', function () {
        const tid = Number($(this).val());
        const tpl = templates.find(function (t) { return t.id === tid; });
        if (!tpl) return;
        $('#enSummary').val(tpl.defaultSummary);
        $('#enLinesBody').empty();
        (tpl.lines || []).forEach(function (tl) {
            /* テンプレート適用は新規作成なので、無効科目は持ち込まず空欄で選び直させる */
            const acct = accounts.find(function (a) { return a.code === tl.accountCode && isEnabledAccount(a); });
            addLineRow({ side: tl.side, accountId: acct ? acct.id : null, taxCode: tl.taxCode, description: tl.description });
        });
    });

    $('#btnAddLine').on('click', function () { addLineRow({ side: 'DEBIT' }); });
    $(document).on('click', '.ln-remove', function () { $(this).closest('tr').remove(); recalcTotals(); });
    $(document).on('input change', '.ln-side, .ln-amount', recalcTotals);
    $(document).on('change', '.ln-tax, .ln-amount', function () { calcLineTax($(this).closest('tr')); });
    $('#enDate').on('change', function () {
        $('#enLinesBody tr').each(function () {
            if ($(this).find('.ln-tax').val()) {
                calcLineTax($(this));
            }
        });
    });

    function buildEntryPayload() {
        const verRaw = $('#enDraftVersion').val();
        return {
            legalEntityId: entityId,
            transactionDate: $('#enDate').val(),
            entryType: $('#enType').val(),
            summary: $('#enSummary').val(),
            priorMonthFlag: $('#enPriorMonth').is(':checked') ? 1 : 0,
            version: verRaw === '' ? null : Number(verRaw),
            lines: collectLines()
        };
    }

    $('#btnSaveDraft').on('click', function () {
        const id = $('#enDraftId').val();
        const body = buildEntryPayload();
        GL.api(id ? '/api/general-ledger/drafts/' + id : '/api/general-ledger/drafts', {
            method: id ? 'PUT' : 'POST',
            json: body
        }).then(function () {
            bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryModal')).hide();
            GL.notifyOk(tx('gl.entries.js.draftSaved'));
            loadDrafts();
        }).fail(GL.notifyError);
    });

    $('#btnPostEntry').on('click', function () {
        const id = $('#enDraftId').val();
        if (correctMode && activeEntry) {
            Swal.fire({
                title: tx('gl.entries.js.correctReasonTitle'),
                input: 'text',
                inputPlaceholder: tx('gl.entries.js.reasonPlaceholder'),
                showCancelButton: true,
                confirmButtonText: tx('gl.entries.js.correctConfirm'),
                cancelButtonText: tx('common.cancel'),
                inputValidator: function (v) { if (!v || !v.trim()) return tx('gl.entries.js.reasonRequired'); }
            }).then(function (r) {
                if (!r.isConfirmed) return;
                GL.api('/api/general-ledger/entries/' + activeEntry.id + '/correct', {
                    method: 'POST',
                    json: {
                        reason: r.value.trim(),
                        reversalDate: $('#enDate').val(),
                        correctedDate: $('#enDate').val(),
                        correctedSummary: $('#enSummary').val(),
                        correctedLines: collectLines()
                    }
                }).then(function () {
                    correctMode = false;
                    bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryModal')).hide();
                    GL.notifyOk(tx('gl.entries.js.corrected'));
                    loadPosted();
                }).fail(GL.notifyError);
            });
            return;
        }
        const body = buildEntryPayload();
        if (!id) {
            // 通信が切れて押し直しても 2 本計上しないよう、内容が同じ間は同じ依頼番号を送る（GL-R16）
            const content = JSON.stringify(body);
            if (!directPost || directPost.content !== content) {
                directPost = { content: content, key: GL.newRequestKey() };
            }
            body.requestKey = directPost.key;
        }
        GL.api(id ? '/api/general-ledger/drafts/' + id : '/api/general-ledger/entries', {
            method: id ? 'PUT' : 'POST',
            json: body
        }).then(function (res) {
            if (!id) {
                directPost = null;
                bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryModal')).hide();
                GL.notifyOk(tx('gl.entries.js.posted', [res.entryNumber]));
                loadPosted();
                return;
            }
            return GL.api('/api/general-ledger/drafts/' + id + '/post', {
                method: 'POST',
                json: { version: res && res.version != null ? res.version : null }
            }).then(function (posted) {
                bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryModal')).hide();
                GL.notifyOk(tx('gl.entries.js.posted', [posted.entryNumber]));
                loadDrafts();
                loadPosted();
            });
        }).fail(GL.notifyError);
    });

    $(document).on('click', '.btn-edit-draft', function () {
        correctMode = false;
        const id = Number($(this).data('id'));
        GL.api('/api/general-ledger/drafts/' + id).then(function (d) {
            $('#enDraftId').val(d.id);
            $('#enDraftVersion').val(d.version == null ? '' : d.version);
            $('#glEntryModalTitle').text(tx('gl.entries.js.editTitle'));
            $('#enDate').val(d.transactionDate);
            $('#enType option[value="CORRECTION"]').remove();
            $('#enType').prop('disabled', false).val(d.entryType);
            $('#enSummary').val(d.summary);
            $('#enPriorMonth').prop('checked', d.priorMonthFlag === 1);
            $('#enLinesBody').empty();
            $('#btnSaveDraft').show();
            (d.lines || []).forEach(addLineRow);
            bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryModal')).show();
        }).fail(GL.notifyError);
    });

    $(document).on('click', '.btn-post-draft', function () {
        const id = Number($(this).data('id'));
        const verRaw = $(this).attr('data-version');
        const payload = verRaw !== '' && verRaw != null ? { version: Number(verRaw) } : {};
        GL.api('/api/general-ledger/drafts/' + id + '/post', { method: 'POST', json: payload }).then(function (e) {
            GL.notifyOk(tx('gl.entries.js.posted', [e.entryNumber]));
            loadDrafts();
            loadPosted();
        }).fail(GL.notifyError);
    });

    $(document).on('click', '.btn-retry-pending', function () {
        const id = Number($(this).data('id'));
        GL.api('/api/general-ledger/auto-posting/pending/' + id + '/retry', { method: 'POST' })
            .then(function (r) {
                if (r && r.status === 'POSTED') {
                    GL.notifyOk(SES.i18n.t('gl.pending.retryPosted', '仕訳を作成しました'));
                } else {
                    GL.notifyWarn((r && r.reasonMessage) || SES.i18n.t('gl.pending.retryStillStopped', 'まだ停止中です。理由を確認してください'));
                }
                loadPending();
                loadPosted();
            }).fail(GL.notifyError);
    });

    $(document).on('click', '.btn-ignore-pending', function () {
        const id = Number($(this).data('id'));
        Swal.fire({
            title: tx('gl.entries.js.ignoreTitle'),
            input: 'text',
            inputPlaceholder: tx('gl.entries.js.reasonPlaceholder'),
            showCancelButton: true,
            confirmButtonText: tx('gl.pending.ignore'),
            cancelButtonText: tx('common.cancel'),
            inputValidator: function (v) { if (!v || !v.trim()) return tx('gl.entries.js.reasonRequired'); }
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/closing/pending/' + id + '/ignore', {
                method: 'POST',
                json: { reason: r.value.trim() }
            }).then(function () {
                GL.notifyOk(tx('gl.entries.js.ignored'));
                loadPending();
            }).fail(GL.notifyError);
        });
    });

    $(document).on('click', '.btn-del-draft', function () {
        const id = Number($(this).data('id'));
        Swal.fire({ title: tx('gl.entries.js.deleteDraftTitle'), icon: 'warning', showCancelButton: true, confirmButtonText: tx('common.delete'), cancelButtonText: tx('common.cancel') })
            .then(function (r) {
                if (!r.isConfirmed) return;
                GL.api('/api/general-ledger/drafts/' + id, { method: 'DELETE' }).then(function () {
                    GL.notifyOk(tx('gl.entries.js.draftDeleted'));
                    loadDrafts();
                }).fail(GL.notifyError);
            });
    });

    $(document).on('click', '.btn-view-entry', function (e) {
        e.preventDefault();
        /* 一覧から開くときは逆リンクの関連仕訳を持ち越さない。 */
        relatedSourceEntries = [];
        openEntryDetail(Number($(this).data('id')));
    });
    $(document).on('click', '.btn-jump-entry', function (e) {
        e.preventDefault();
        openEntryDetail(Number($(this).data('id')));
    });

    $('#btnOpenReverse').on('click', function () {
        if (!activeEntry) return;
        Swal.fire({
            title: tx('gl.entries.js.reverseTitle', [activeEntry.entryNumber]),
            input: 'text',
            inputPlaceholder: tx('gl.entries.js.reverseReason'),
            showCancelButton: true,
            confirmButtonText: tx('gl.entries.js.reverseConfirm'),
            cancelButtonText: tx('common.cancel'),
            inputValidator: function (v) { if (!v || !v.trim()) return tx('gl.entries.js.reasonRequired'); }
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/entries/' + activeEntry.id + '/reverse', {
                method: 'POST',
                json: { reason: r.value.trim(), reversalDate: GL.today() }
            }).then(function (rev) {
                bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryDetailModal')).hide();
                GL.notifyOk(tx('gl.entries.js.reversed', [rev.entryNumber]));
                loadPosted();
            }).fail(GL.notifyError);
        });
    });

    $('#btnOpenCorrect').on('click', function () {
        if (!activeEntry) return;
        const targetEntry = activeEntry;
        const detailEl = document.getElementById('glEntryDetailModal');
        const detailModal = bootstrap.Modal.getOrCreateInstance(detailEl);
        const showEdit = function () {
            correctMode = true;
            $('#enDraftId').val('');
            $('#glEntryModalTitle').text(tx('gl.entries.js.correctTitle', [targetEntry.entryNumber]));
            $('#enDate').val(targetEntry.transactionDate);
            // 訂正後の種別はサーバーが決める（決算整理は決算整理のまま、それ以外は CORRECTION）。
            // 画面も保存される種別を表示し、変えられないようにする（#1670）
            const correctedType = targetEntry.entryType === 'CLOSING_ADJ' ? 'CLOSING_ADJ' : 'CORRECTION';
            if (!$('#enType option[value="' + correctedType + '"]').length) {
                $('#enType').append('<option value="' + correctedType + '">' + GL.esc(GL.label('entryType', correctedType)) + '</option>');
            }
            $('#enType').val(correctedType).prop('disabled', true);
            $('#enSummary').val(targetEntry.summary);
            $('#enLinesBody').empty();
            $('#btnSaveDraft').hide();
            (targetEntry.lines || []).forEach(addLineRow);
            bootstrap.Modal.getOrCreateInstance(document.getElementById('glEntryModal')).show();
        };
        if (detailEl.classList.contains('show')) {
            $(detailEl).one('hidden.bs.modal', showEdit);
            detailModal.hide();
        } else {
            showEdit();
        }
    });

    $('#btnUploadEntryAtt').on('click', function () {
        if (!activeEntry) return;
        const file = $('#enAttachmentFile')[0].files[0];
        if (!file) return;
        const fd = new FormData();
        fd.append('file', file);
        GL.api('/api/general-ledger/entries/' + activeEntry.id + '/attachments', {
            method: 'POST',
            data: fd,
            processData: false,
            contentType: false
        }).then(function () {
            GL.notifyOk(tx('gl.entries.js.attached'));
            $('#enAttachmentFile').val('');
            openEntryDetail(activeEntry.id);
        }).fail(GL.notifyError);
    });

    $('#btnIntegrityCheck').on('click', function () {
        if (!GL.requireEntityId(entityId)) return;
        const url = '/api/general-ledger/integrity-check?legalEntityId=' + entityId;
        GL.api(url).then(function (r) {
            const $a = $('#glIntegrityAlert').removeClass('d-none alert-success alert-danger');
            if (r.ok) {
                $a.addClass('alert-success').text(tx('gl.entries.js.integrityOk'));
            } else {
                $a.addClass('alert-danger').text(tx('gl.entries.js.integrityNg', [r.mismatchCount]));
            }
        }).fail(GL.notifyError);
    });

    $(document).on('click', '#epPrev', function () { if (postedPage > 1) { postedPage--; loadPosted(); } });
    $(document).on('click', '#epNext', function () { postedPage++; loadPosted(); });
    $('#searchForm').on('submit', function (e) { e.preventDefault(); postedPage = 1; loadPosted(); });
    $('#epReset').on('click', function () { postedPage = 1; $('#epFrom,#epTo,#epSummary,#epType').val(''); loadPosted(); });

    const queryParams = new URLSearchParams(window.location.search);
    const openInvoiceId = queryParams.get('invoiceId');
    const openEntryId = queryParams.get('entryId');
    const openBpPaymentId = queryParams.get('bpPaymentId');
    const openInvoicePaymentId = queryParams.get('invoicePaymentId');
    // 帳簿の行から来た場合は、その法人の仕訳として開く（閲覧可否は詳細APIの法人scopeで判定する）
    if (queryParams.get('legalEntityId') && /^\d+$/.test(queryParams.get('legalEntityId'))) {
        window.sessionStorage.setItem('gl_legal_entity_id', queryParams.get('legalEntityId'));
    }
    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        loadMasters().then(function () { loadDrafts(); loadPosted(); loadPending(); });
    }).then(function (id) {
        entityId = id;
        loadMasters().then(function () {
            loadDrafts();
            loadPosted();
            loadPending();
            if (openEntryId && /^\d+$/.test(openEntryId)) {
                openEntryDetail(Number(openEntryId));
            } else {
                // 元データ（請求書・BP支払・入金）からの逆リンク（#1660）。
                // 請求書は売上計上（INVOICE）の仕訳を開き、入金・返還・振替は詳細の関連リンクで辿る。
                // BP支払・入金は計上と支払など複数の仕訳がありうるため、複数なら一覧から選ぶ。
                const openKind = openBpPaymentId && /^\d+$/.test(openBpPaymentId) ? 'bpPayment'
                    : openInvoicePaymentId && /^\d+$/.test(openInvoicePaymentId) ? 'invoicePayment'
                        : openInvoiceId && /^\d+$/.test(openInvoiceId) ? 'invoice' : null;
                const openSource = openKind === 'bpPayment'
                    ? '/api/general-ledger/entries/by-bp-payment/' + openBpPaymentId
                    : openKind === 'invoicePayment'
                        ? '/api/general-ledger/entries/by-invoice-payment/' + openInvoicePaymentId
                        : openKind === 'invoice'
                            ? '/api/general-ledger/entries/by-invoice/' + openInvoiceId
                            : null;
                if (openSource) {
                    GL.api(openSource + '?legalEntityId=' + entityId)
                        .then(function (list) {
                            if (!list || list.length === 0) return;
                            relatedSourceEntries = list;
                            if (openKind === 'invoice') {
                                const picked = pickInvoiceEntry(list);
                                if (picked) openEntryDetail(picked.id);
                            } else if (list.length === 1) {
                                openEntryDetail(list[0].id);
                            } else {
                                chooseSourceEntry(list);
                            }
                        });
                }
            }
        });
    }).fail(GL.notifyError);
    });
})(typeof window !== 'undefined' ? window : globalThis);
