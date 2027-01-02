/* 銀行明細CSV・対応づけ・残高照合（#1573） */
(function () {
    'use strict';

    var accounts = [];
    var previewedFile = null;

    function t(key, fallback) {
        return (window.SES && SES.i18n) ? SES.i18n.t(key, fallback) : fallback;
    }

    function accountId() {
        var v = $('#glBankAccountSelect').val();
        return v ? Number(v) : null;
    }

    function currentAccount() {
        var id = accountId();
        return accounts.filter(function (a) { return a.bankAccountId === id; })[0] || null;
    }

    function directionLabel(direction) {
        return GL.label('bankDirection', direction);
    }

    function statusLabel(status) {
        if (status === 'POSTED') return t('gl.bank.statusPosted', '仕訳済');
        if (status === 'EXCLUDED') return t('gl.bank.statusExcluded', '対象外');
        return t('gl.bank.statusUnprocessed', '未処理');
    }

    // 同BP・同額が複数あっても区別できるよう対象月・要員・案件・日付・IDを出す（#1663）
    function candidateDetail(c) {
        var parts = [];
        if (c.targetMonth) parts.push(t('gl.bank.candidateTargetMonth', '対象月') + ' ' + c.targetMonth);
        if (c.personName) parts.push(t('gl.bank.candidatePerson', '要員') + ' ' + c.personName);
        if (c.projectName) parts.push(t('gl.bank.candidateProject', '案件') + ' ' + c.projectName);
        if (c.date) {
            var dateLabel = t('gl.bank.date', '日付');
            if (c.type === 'BP_PAYMENT' || c.type === 'EXPENSE_REQUEST') dateLabel = t('gl.bank.candidatePaidDate', '支払日');
            else if (c.type === 'INVOICE_PAYMENT') dateLabel = t('gl.bank.candidateReceivedDate', '入金日');
            else if (c.type === 'INVOICE') dateLabel = t('gl.bank.candidateDueDate', '期日');
            else if (c.type === 'GL_ENTRY') dateLabel = t('gl.bank.candidateEntryDate', '仕訳日');
            parts.push(dateLabel + ' ' + c.date);
        }
        if (c.targetId != null && c.type !== 'ACCOUNT') parts.push('#' + c.targetId);
        return parts.join(' / ');
    }

    function isAmountMismatch(c) {
        return !c.amountMatch && c.type !== 'ACCOUNT';
    }

    function isSplitTarget(c) {
        return c.type === 'INVOICE' || c.type === 'INVOICE_PAYMENT';
    }

    function candidateLineHtml(c) {
        var label = GL.esc(c.label || GL.label('sourceType', c.type)) + ' ' + GL.yen(c.amount);
        var detail = candidateDetail(c);
        if (detail) label += ' <span class="text-muted">（' + GL.esc(detail) + '）</span>';
        if (c.type !== 'ACCOUNT') {
            label += c.amountMatch
                ? ' <span class="badge bg-success">' + GL.esc(t('gl.bank.amountMatch', '金額一致')) + '</span>'
                : ' <span class="badge bg-warning text-dark">' + GL.esc(t('gl.bank.amountMismatch', '金額不一致')) + '</span>';
        }
        if (c.alreadyPaid) label += '（' + GL.esc(t('gl.bank.alreadyPaid', '支払済（つなぐだけ）')) + '）';
        return '<div class="small">' + label + '</div>';
    }

    function candidateHtml(candidates, truncated) {
        if (!candidates || candidates.length === 0) {
            return '<span class="text-muted">' + GL.esc(t('gl.bank.noCandidates', '候補なし')) + '</span>';
        }
        var matched = candidates.filter(function (c) { return !isAmountMismatch(c); });
        var mismatched = candidates.filter(isAmountMismatch);
        var html = matched.map(candidateLineHtml).join('');
        if (mismatched.length > 0) {
            // 金額不一致は合算・一部支払の可能性として分けて畳む（誤対応づけ防止、#1663）
            html += '<details class="small mt-1"><summary class="text-warning">'
                + GL.esc(t('gl.bank.amountMismatchCandidates', '金額が一致しない候補（合算・一部支払の可能性）'))
                + ' (' + mismatched.length + ')</summary>'
                + mismatched.map(candidateLineHtml).join('') + '</details>';
        }
        if (truncated) {
            // 上限で打ち切ったことを黙って隠さない（続きの候補は表示されていない）
            html += '<div class="small text-warning mt-1">'
                + GL.esc(t('gl.bank.candidatesTruncated', '候補が多いため先頭50件だけ表示しています（続きは表示されません）'))
                + '</div>';
        }
        return html;
    }

    /** 勘定科目コードの候補（コードと名称）。手で打っても、候補から選んでもよい（#1796）。 */
    function loadRuleAccountOptions(entityId) {
        return GL.api('/api/general-ledger/accounts?legalEntityId=' + entityId).then(function (list) {
            SES.autocomplete.attach(document.getElementById('glBankRuleAccount'), {
                minChars: 0, matchLabel: true,
                items: (list || []).map(function (a) { return { value: a.code, label: a.name }; })
            });
        }, function () { /* 候補が無くても手で入力できる */ });
    }

    function loadAccounts(entityId) {
        loadRuleAccountOptions(entityId);
        var prevId = accountId();
        return GL.api('/api/general-ledger/bank-statements/accounts?legalEntityId=' + entityId)
            .then(function (list) {
                accounts = list || [];
                var $sel = $('#glBankAccountSelect');
                $sel.empty();
                accounts.forEach(function (a) {
                    var label = (a.bankName || '') + ' ' + (a.branchName || '') + ' ' + (a.accountNumber || '');
                    $sel.append('<option value="' + GL.esc(a.bankAccountId) + '">' + GL.esc(label.trim()) + '</option>');
                });
                if (!accounts.length) {
                    $sel.append('<option value="">' + GL.esc(t('gl.bank.noAccountOption', '（口座未登録）')) + '</option>');
                }
                if (prevId != null && accounts.some(function (a) { return a.bankAccountId === prevId; })) {
                    $sel.val(String(prevId));
                }
                renderAccountSummary();
                return reloadAll();
            })
            .catch(GL.notifyError);
    }

    function renderAccountSummary() {
        var a = currentAccount();
        // 口座が決まるまで、口座に対する操作を押せないようにする（#1727）
        $('#btnSaveBankSetting,#btnBankPreview,#btnBankReconcile,#btnAddBankRule').prop('disabled', !a);
        if (!a) {
            if (accounts.length) {
                $('#glBankAccountSummary').text(t('gl.bank.selectAccountFirst', '口座を選んでください'));
            } else {
                $('#glBankAccountSummary').html('<div class="alert alert-warning py-2 mb-0">' + GL.noticeHtml(
                    t('gl.bank.noAccount', '銀行口座が登録されていません。発行法人プロフィールで口座を登録してください（保存には認証アプリの確認が要ります）。'),
                    'system-config', '/system-config/issuer-profile', 'gl.link.issuerProfile', '発行法人プロフィールを開く') + '</div>');
            }
            return;
        }
        $('#glBankBranchNumber').val(a.branchNumber || '');
        $('#glBankDepositSource').val(a.depositSource || 'FREEE');
        $('#glBankFreeeWalletableId').val(a.freeeWalletableId != null ? a.freeeWalletableId : '');
        $('#glBankAccountSummary').html(
            GL.esc(t('gl.bank.bankBalance', '銀行の残高')) + ': ' + GL.yen(a.bankBalance)
            + ' / ' + GL.esc(t('gl.bank.glBalance', '会計の預金残高')) + ': ' + GL.yen(a.glBalance)
            + ' / ' + GL.esc(t('gl.bank.diff', '差')) + ': ' + GL.yen(a.balanceDiff)
            + ' / ' + GL.esc(t('gl.bank.unprocessedCount', '未処理件数')) + ': ' + GL.esc(a.unprocessedCount || 0)
            + ' / ' + GL.esc(t('gl.bank.lastPeriodTo', '取込済み対象日の終わり')) + ': ' + GL.esc(a.lastPeriodTo || '-'));
    }

    function reloadAll() {
        if (!accountId()) {
            showEmptyLists();
            return loadRules();
        }
        return $.when(loadLines(), loadImports(), loadRules(), loadReconciliation());
    }

    function emptyRow(cols, message) {
        return '<tr><td colspan="' + cols + '" class="text-center text-muted py-3">' + GL.esc(message || t('gl.js.empty', 'ありません')) + '</td></tr>';
    }

    function showEmptyLists() {
        $('#glBankPreviewBody').html(emptyRow(6, t('gl.bank.noPreview', 'CSVを読み取ると、ここに明細が出ます')));
        $('#glBankLinesBody').html(emptyRow(8, t('gl.bank.noLines', '明細がありません')));
        $('#glBankImportsBody').html(emptyRow(7));
        $('#glBankReconcileSummary,#glBankOnlyList,#glGlOnlyList').empty();
        $('#glUnassignedGlWrap').addClass('d-none');
    }

    function loadLines() {
        // 口座が無いまま呼ぶと bankAccountId=null の依頼になり400が返る（#1727）
        if (!accountId()) return $.Deferred().resolve().promise();
        var status = $('#glBankStatusFilter').val() || '';
        var url = '/api/general-ledger/bank-statements/lines?bankAccountId=' + accountId()
            + (status ? '&status=' + encodeURIComponent(status) : '');
        return GL.api(url).then(function (lines) {
            var $body = $('#glBankLinesBody');
            $body.empty();
            if (!lines || lines.length === 0) {
                $body.append(emptyRow(8, t('gl.bank.noLines', '明細がありません')));
                return;
            }
            lines.forEach(function (line) {
                $body.append(lineRow(line));
            });
        }).catch(GL.notifyError);
    }

    function lineRow(line) {
        var actions = '';
        if (line.status === 'UNPROCESSED') {
            var orderedCandidates = (line.candidates || []).filter(function (c) { return !isAmountMismatch(c); })
                .concat((line.candidates || []).filter(isAmountMismatch));
            var mismatchHeadingShown = false;
            // 1 つの入金を分けられるのは、請求書か登録済みの入金の候補が 2 つ以上ある時だけ（#1858）
            var canSplit = line.direction === 'DEPOSIT' && orderedCandidates.filter(isSplitTarget).length >= 2;
            orderedCandidates.forEach(function (c) {
                if (isAmountMismatch(c) && !mismatchHeadingShown) {
                    mismatchHeadingShown = true;
                    actions += '<div class="small text-warning mt-1">'
                        + GL.esc(t('gl.bank.amountMismatchCandidates', '金額が一致しない候補（合算・一部支払の可能性）')) + '</div>';
                }
                var detail = candidateDetail(c);
                var detailText = detail ? '（' + GL.esc(detail) + '）' : '';
                if (canSplit && isSplitTarget(c)) {
                    actions += '<input type="checkbox" data-gl-write class="form-check-input me-1 bank-split-check" data-line="' + line.lineId
                        + '" data-type="' + c.type + '" data-id="' + c.targetId + '" data-amount="' + GL.esc(c.amount || 0)
                        + '" data-label="' + GL.esc(c.label || '') + '" aria-label="'
                        + GL.esc(t('gl.bank.splitSelect', '分ける相手に選ぶ') + ' ' + (c.label || '')) + '">';
                }
                if (c.type === 'INVOICE') {
                    actions += '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary me-1 mb-1 btn-match-invoice" data-line="'
                        + line.lineId + '" data-invoice="' + c.targetId + '" data-balance="' + GL.esc(c.amount || 0)
                        + '" data-line-amount="' + GL.esc(line.amount || 0) + '">'
                        + GL.esc(t('gl.bank.matchInvoice', '請求書へ対応づける')) + ' ' + GL.esc(c.label || '') + ' ' + GL.yen(c.amount) + detailText + '</button>';
                } else if (c.type === 'INVOICE_PAYMENT') {
                    actions += '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary me-1 mb-1 btn-match-existing" data-line="'
                        + line.lineId + '" data-link-type="INVOICE_PAYMENT" data-target="' + c.targetId + '">'
                        + GL.esc(t('gl.bank.matchExistingPayment', '既存入金につなぐ')) + ' ' + GL.esc(c.label || '') + ' ' + GL.yen(c.amount) + detailText + '</button>';
                } else if (c.type === 'GL_ENTRY') {
                    actions += '<button type="button" data-gl-write class="btn btn-sm btn-outline-secondary me-1 mb-1 btn-match-existing" data-line="'
                        + line.lineId + '" data-link-type="GL_ENTRY" data-target="' + c.targetId + '">'
                        + GL.esc(t('gl.bank.matchExistingEntry', '既存仕訳につなぐ')) + ' ' + GL.esc(c.label || '') + ' ' + GL.yen(c.amount) + detailText + '</button>';
                } else if (c.type === 'BP_PAYMENT' || c.type === 'EXPENSE_REQUEST') {
                    actions += '<label class="small me-2"><input type="checkbox" class="bank-pay-check" data-line="'
                        + line.lineId + '" data-type="' + c.type + '" data-id="' + c.targetId
                        + '" data-amount="' + GL.esc(c.amount || 0)
                        + '" data-label="' + GL.esc(c.label || '')
                        + '" data-already-paid="' + (c.alreadyPaid ? '1' : '0') + '"> '
                        + GL.esc(c.label) + ' ' + GL.yen(c.amount) + detailText + '</label>';
                } else if (c.type === 'ACCOUNT') {
                    actions += '<button type="button" data-gl-write class="btn btn-sm btn-outline-success me-1 mb-1 btn-match-account" data-line="'
                        + line.lineId + '" data-code="' + GL.esc(c.accountCode) + '" data-tax="' + GL.esc(c.taxCode || '') + '">'
                        + GL.esc(c.label) + '</button>';
                } else if (c.type === 'TRANSFER') {
                    actions += '<button type="button" data-gl-write class="btn btn-sm btn-outline-info me-1 mb-1 btn-match-transfer" data-line="'
                        + line.lineId + '" data-other="' + c.targetId + '">'
                        + GL.esc(t('gl.bank.matchTransfer', '口座間振替にする')) + ' ' + GL.yen(c.amount) + detailText + '</button>';
                }
            });
            if (canSplit) {
                actions += '<button type="button" data-gl-write class="btn btn-sm btn-primary me-1 mb-1 btn-match-split" data-line="'
                    + line.lineId + '" data-amount="' + GL.esc(line.amount || 0) + '">'
                    + GL.esc(t('gl.bank.matchSplit', '選んだ請求書へ分けて対応づける')) + '</button>';
            }
            if (line.direction === 'WITHDRAWAL') {
                actions += '<button type="button" data-gl-write class="btn btn-sm btn-primary me-1 mb-1 btn-match-payments" data-line="'
                    + line.lineId + '" data-amount="' + GL.esc(line.amount || 0) + '">'
                    + GL.esc(t('gl.bank.matchPayments', 'BP支払・経費へ対応づける')) + '</button>';
            }
            actions += '<span class="d-inline-flex gap-1 mb-1"><input class="form-control form-control-sm bank-account-code" data-line="'
                + line.lineId + '" style="width:90px;" placeholder="6200">'
                + '<button type="button" data-gl-write class="btn btn-sm btn-outline-secondary btn-match-account-manual" data-line="'
                + line.lineId + '">' + GL.esc(t('gl.bank.matchAccount', '科目を選んで仕訳にする')) + '</button></span>'
                + '<button type="button" data-gl-write class="btn btn-sm btn-outline-warning ms-1 mb-1 btn-exclude-line" data-line="'
                + line.lineId + '">' + GL.esc(t('gl.bank.exclude', '対象外にする')) + '</button>';
        } else {
            actions += '<button type="button" data-gl-write class="btn btn-sm btn-outline-danger mb-1 btn-unlink-line" data-line="'
                + line.lineId + '">' + GL.esc(t('gl.bank.unlink', '解除（未処理へ戻す）')) + '</button>';
        }
        return '<tr><td>' + GL.esc(line.txDate) + '</td>'
            + '<td>' + GL.esc(directionLabel(line.direction)) + '</td>'
            + '<td class="text-end">' + GL.yen(line.amount) + '</td>'
            + '<td class="text-end">' + GL.yen(line.balanceAfter) + '</td>'
            + '<td>' + GL.esc(line.description || '') + '</td>'
            + '<td>' + GL.esc(statusLabel(line.status)) + '</td>'
            + '<td>' + candidateHtml(line.candidates, line.candidatesTruncated) + '</td>'
            + '<td>' + actions + '</td></tr>';
    }

    function loadImports() {
        if (!accountId()) return $.Deferred().resolve().promise();
        return GL.api('/api/general-ledger/bank-statements/imports?bankAccountId=' + accountId())
            .then(function (imports) {
                var $body = $('#glBankImportsBody');
                $body.empty();
                if (!imports || !imports.length) $body.append(emptyRow(7));
                (imports || []).forEach(function (imp) {
                    $body.append('<tr><td>' + GL.esc(imp.periodFrom) + '〜' + GL.esc(imp.periodTo) + '</td>'
                        + '<td>' + GL.esc(imp.fileName) + '</td>'
                        + '<td class="text-end">' + GL.yen(imp.openingBalance) + '</td>'
                        + '<td class="text-end">' + GL.yen(imp.closingBalance) + '</td>'
                        + '<td class="text-end">' + GL.esc(imp.lineCount) + '</td>'
                        + '<td>' + GL.esc(GL.dateTime(imp.importedAt)) + '</td>'
                        + '<td><a class="btn btn-sm btn-outline-secondary" href="/api/general-ledger/bank-statements/imports/'
                        + imp.importId + '/original">' + GL.esc(t('gl.bank.downloadOriginal', '元のファイルを落とす')) + '</a></td></tr>');
                });
            }).catch(GL.notifyError);
    }

    function loadRules() {
        var entityId = GL.currentEntityId();
        if (!entityId) return $.Deferred().resolve().promise();
        return GL.api('/api/general-ledger/bank-statements/rules?legalEntityId=' + entityId)
            .then(function (rules) {
                var html = (rules || []).map(function (r) {
                    return '<div class="d-flex justify-content-between border-bottom py-1"><span>'
                        + GL.esc(r.pattern) + ' → ' + GL.esc(r.accountCode) + ' ' + GL.esc(r.accountName || '')
                        + '（' + GL.esc(directionLabel(r.direction)) + '）</span>'
                        + '<button type="button" data-gl-write class="btn btn-sm btn-outline-danger btn-delete-rule" data-id="'
                        + r.ruleId + '">' + GL.esc(t('common.delete', '削除')) + '</button></div>';
                }).join('');
                $('#glBankRulesList').html(html || '<div class="text-muted">' + GL.esc(t('gl.js.empty', 'ありません')) + '</div>');
            }).catch(GL.notifyError);
    }

    function loadReconciliation() {
        if (!accountId()) return $.Deferred().resolve().promise();
        var asOf = $('#glBankAsOf').val() || GL.today();
        return GL.api('/api/general-ledger/bank-statements/reconciliation?bankAccountId=' + accountId()
            + '&asOf=' + encodeURIComponent(asOf))
            .then(function (r) {
                $('#glBankReconcileSummary').html(
                    GL.esc(t('gl.bank.bankBalance', '銀行の残高')) + ': ' + GL.yen(r.bankBalance)
                    + ' / ' + GL.esc(t('gl.bank.glBalance', '会計の預金残高')) + ': ' + GL.yen(r.glBalance)
                    + ' / ' + GL.esc(t('gl.bank.diff', '差')) + ': ' + GL.yen(r.diff)
                    + ' <span class="badge ' + (r.matched ? 'bg-success' : 'bg-danger') + '">'
                    + GL.esc(r.matched ? t('gl.bank.matched', '一致') : t('gl.bank.notMatched', '不一致')) + '</span>');
                $('#glBankOnlyList').html((r.bankOnly || []).map(function (l) {
                    return '<div>' + GL.esc(l.txDate) + ' ' + GL.esc(directionLabel(l.direction)) + ' '
                        + GL.yen(l.amount) + ' ' + GL.esc(l.description || '')
                        + '（' + GL.esc(statusLabel(l.status)) + '）</div>';
                }).join(''));
                $('#glGlOnlyList').html((r.glOnly || []).map(function (g) {
                    return '<div>' + GL.esc(g.txDate || '') + ' ' + GL.entryLink(g.entryId, '#' + (g.entryNumber || ''), GL.currentEntityId())
                        + ' ' + GL.esc(GL.label('normalBalance', g.side)) + ' ' + GL.yen(g.amount) + ' ' + GL.esc(g.summary || '') + '</div>';
                }).join(''));
                var unassigned = r.unassignedGl || [];
                $('#glUnassignedGlWrap').toggleClass('d-none', !(r.unassignedGlCount > 0));
                $('#glUnassignedGlList').html(unassigned.map(function (g) {
                    return '<div>' + GL.esc(g.txDate || '') + ' ' + GL.entryLink(g.entryId, '#' + (g.entryNumber || ''), GL.currentEntityId())
                        + ' ' + GL.esc(GL.label('normalBalance', g.side)) + ' ' + GL.yen(g.amount) + ' ' + GL.esc(g.summary || '') + '</div>';
                }).join(''));
            }).catch(GL.notifyError);
    }

    function selectedFile() {
        var input = document.getElementById('glBankCsvFile');
        return input && input.files && input.files.length > 0 ? input.files[0] : null;
    }

    function postFile(url, file) {
        // 上限（サーバーの max-file-size=10MB）超過は送る前に理由と分け方を示す（#1664）
        if (file && file.size > 10 * 1024 * 1024) {
            return $.Deferred().reject({ message: t('error.import.csvTooLarge',
                'CSVファイルが大きすぎます（10MBまで）。期間や対象を分けて、10MB以内のCSVで取り込んでください。') }).promise();
        }
        var form = new FormData();
        form.append('file', file);
        return GL.api(url + '?bankAccountId=' + accountId(), {
            method: 'POST', data: form, processData: false, contentType: false
        });
    }

    function preview() {
        var file = selectedFile();
        if (!file || !accountId()) {
            GL.notifyWarn(t('gl.bank.selectAccountFirst', '口座を選んでください'));
            return;
        }
        postFile('/api/general-ledger/bank-statements/preview', file).then(function (p) {
            previewedFile = file;
            $('#btnBankImport').prop('disabled', false);
            var warnings = (p.warnings || []).map(function (w) {
                return '<div class="text-warning">' + GL.esc(t('gl.bank.gapWarning', '前回取込との間に空白期間があります: {0}').replace('{0}', w)) + '</div>';
            }).join('');
            $('#glBankPreviewSummary').html(
                GL.esc(t('gl.bank.period', '対象日')) + ': ' + GL.esc(p.periodFrom) + '〜' + GL.esc(p.periodTo)
                + ' / ' + GL.esc(t('gl.bank.openingBalance', '始まりの残高')) + ': ' + GL.yen(p.openingBalance)
                + ' / ' + GL.esc(t('gl.bank.closingBalance', '終わりの残高')) + ': ' + GL.yen(p.closingBalance)
                + ' / ' + GL.esc(t('gl.bank.lineCount', '明細件数')) + ': ' + GL.esc(p.lineCount)
                + '（' + GL.esc(t('gl.bank.newLines', '新規')) + ' ' + GL.esc(p.newLineCount)
                + ' / ' + GL.esc(t('gl.bank.duplicateLines', '重なり（除く）')) + ' ' + GL.esc(p.duplicateLineCount) + '）'
                + warnings);
            var $body = $('#glBankPreviewBody');
            $body.empty();
            (p.lines || []).forEach(function (line) {
                $body.append('<tr><td>' + GL.esc(line.txDate) + '</td>'
                    + '<td>' + GL.esc(directionLabel(line.direction)) + '</td>'
                    + '<td class="text-end">' + GL.yen(line.amount) + '</td>'
                    + '<td class="text-end">' + GL.yen(line.balanceAfter) + '</td>'
                    + '<td>' + GL.esc(line.description || '')
                    + (line.duplicate ? ' <span class="badge bg-secondary">' + GL.esc(t('gl.bank.duplicateBadge', '重なり')) + '</span>' : '')
                    + '</td><td>' + candidateHtml(line.candidates, line.candidatesTruncated) + '</td></tr>');
            });
        }).catch(GL.notifyError);
    }

    function importFile() {
        if (!previewedFile) return;
        postFile('/api/general-ledger/bank-statements/import', previewedFile).then(function () {
            GL.notifyOk(t('gl.bank.imported', '取り込みました'));
            previewedFile = null;
            $('#btnBankImport').prop('disabled', true);
            $('#glBankPreviewBody').html(emptyRow(6, t('gl.bank.noPreview', 'CSVを読み取ると、ここに明細が出ます')));
            $('#glBankPreviewSummary').empty();
            loadAccounts(GL.currentEntityId());
            // 取り込んだ明細の対応づけへそのまま移る（#1729 タブ化）
            var linesTab = document.querySelector('button[data-bs-target="#tab-bank-lines"]');
            if (linesTab && window.bootstrap && bootstrap.Tab) new bootstrap.Tab(linesTab).show();
        }).catch(GL.notifyError);
    }

    function askAmount(title, initialValue) {
        var init = initialValue == null ? 0 : initialValue;
        if (!window.Swal) return $.Deferred().resolve(init).promise();
        return Swal.fire({
            title: title, input: 'number', inputValue: init,
            showCancelButton: true, confirmButtonText: t('common.confirm', '確認'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        }).then(function (r) {
            return r.isConfirmed ? Number(r.value || 0) : null;
        });
    }

    /** 請求の残高と入金の差を、手数料の上限（システム設定）までなら手数料の初期値にする。 */
    function defaultDepositFee(balance, paid) {
        var diff = balance - paid;
        var a = currentAccount();
        var limit = a && a.feeLimit != null ? Number(a.feeLimit) : 0;
        return diff > 0 && diff <= limit ? diff : 0;
    }

    /** 1 つの入金を複数の請求書・登録済みの入金へ分ける画面（#1858）。 */
    function openSplitDialog(lineId, lineAmount, targets) {
        var rest = lineAmount - targets.reduce(function (sum, x) {
            return sum + (x.type === 'INVOICE_PAYMENT' ? x.amount : 0);
        }, 0);
        var rows = targets.map(function (x, i) {
            if (x.type === 'INVOICE_PAYMENT') {
                return '<tr><td class="text-start small">' + GL.esc(t('gl.bank.splitRegistered', '登録済みの入金')) + ' ' + GL.esc(x.label) + '</td>'
                    + '<td class="text-end">' + GL.yen(x.amount) + '</td><td class="text-end text-muted">-</td></tr>';
            }
            var part = Math.max(0, Math.min(x.amount, rest));
            rest -= part;
            var fee = part > 0 ? defaultDepositFee(x.amount, part) : 0;
            return '<tr><td class="text-start small">' + GL.esc(x.label) + '<div class="text-muted">'
                + GL.esc(t('gl.bank.splitBalance', '請求の残高')) + ' ' + GL.yen(x.amount) + '</div></td>'
                + '<td><input type="number" min="0" step="1" class="form-control form-control-sm text-end bank-split-amount" data-i="' + i
                + '" value="' + part + '" aria-label="' + GL.esc(t('gl.bank.splitAmount', '充てる金額') + ' ' + x.label) + '"></td>'
                + '<td><input type="number" min="0" step="1" class="form-control form-control-sm text-end bank-split-fee" data-i="' + i
                + '" value="' + fee + '" aria-label="' + GL.esc(t('gl.bank.fee', '差し引かれた振込手数料') + ' ' + x.label) + '"></td></tr>';
        }).join('');
        function collect() {
            var total = 0;
            var invoices = [];
            var paymentIds = [];
            targets.forEach(function (x, i) {
                if (x.type === 'INVOICE_PAYMENT') {
                    paymentIds.push(x.id);
                    total += x.amount;
                    return;
                }
                var amount = Number($('.bank-split-amount[data-i="' + i + '"]').val() || 0);
                total += amount;
                invoices.push({ invoiceId: x.id, amount: amount, fee: Number($('.bank-split-fee[data-i="' + i + '"]').val() || 0) });
            });
            return { total: total, body: { invoices: invoices, paymentIds: paymentIds } };
        }
        function showTotal() {
            var total = collect().total;
            $('#glBankSplitTotal').text(t('gl.bank.splitTotal', '充てた合計') + ' ' + GL.yen(total)
                + ' / ' + t('gl.bank.splitLineAmount', '入金額') + ' ' + GL.yen(lineAmount))
                .toggleClass('text-danger', total !== lineAmount);
        }
        Swal.fire({
            title: t('gl.bank.matchSplit', '選んだ請求書へ分けて対応づける'),
            width: 640,
            html: '<table class="table table-sm align-middle mb-2"><thead><tr><th class="text-start">'
                + GL.esc(t('gl.bank.splitTarget', '対応づける相手')) + '</th><th>' + GL.esc(t('gl.bank.splitAmount', '充てる金額'))
                + '</th><th>' + GL.esc(t('gl.bank.fee', '差し引かれた振込手数料')) + '</th></tr></thead><tbody>' + rows
                + '</tbody></table><div id="glBankSplitTotal" class="small" role="status"></div>',
            showCancelButton: true,
            confirmButtonText: t('common.confirm', '確認'),
            cancelButtonText: t('common.cancel', 'キャンセル'),
            didOpen: function () {
                $('.bank-split-amount').on('input', showTotal);
                showTotal();
            },
            preConfirm: function () {
                var data = collect();
                if (data.body.invoices.some(function (x) { return !(x.amount > 0); })) {
                    Swal.showValidationMessage(GL.esc(t('error.gl.bank.splitAmountInvalid', '充てる金額は1円以上の整数で入力してください')));
                    return false;
                }
                if (data.total !== lineAmount) {
                    Swal.showValidationMessage(GL.esc(t('gl.bank.splitTotalHint', '充てる金額の合計を入金額と同じにしてください')));
                    return false;
                }
                return data.body;
            }
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/bank-statements/lines/' + lineId + '/match-invoices', {
                method: 'POST', json: r.value
            }).then(afterMatch).catch(GL.notifyError);
        });
    }

    function afterMatch() {
        GL.notifyOk(t('gl.bank.done', '対応づけました'));
        loadAccounts(GL.currentEntityId());
    }

    $(function () {
        $('#glBankAsOf').val(GL.today());
        $('#glBankPreviewBody').html(emptyRow(6, t('gl.bank.noPreview', 'CSVを読み取ると、ここに明細が出ます')));
        GL.loadLegalEntities('#glLegalEntitySelect', function (entityId) { loadAccounts(entityId); })
            .then(function (entityId) { if (entityId) loadAccounts(entityId); })
            .catch(GL.notifyError);

        $('#glBankAccountSelect').on('change', function () {
            renderAccountSummary();
            previewedFile = null;
            $('#btnBankImport').prop('disabled', true);
            reloadAll();
        });
        $('#glBankStatusFilter').on('change', loadLines);
        $('#btnBankPreview').on('click', preview);
        $('#btnBankImport').on('click', importFile);
        $('#btnBankReconcile').on('click', loadReconciliation);

        $('#btnSaveBankSetting').on('click', function () {
            var walletRaw = ($('#glBankFreeeWalletableId').val() || '').trim();
            GL.api('/api/general-ledger/bank-statements/accounts/' + accountId() + '/setting', {
                method: 'PUT',
                json: {
                    branchNumber: $('#glBankBranchNumber').val(),
                    depositSource: $('#glBankDepositSource').val(),
                    freeeWalletableId: walletRaw === '' ? null : Number(walletRaw)
                }
            }).then(function () {
                GL.notifyOk(t('gl.bank.settingSaved', '口座設定を保存しました'));
                loadAccounts(GL.currentEntityId());
            }).catch(GL.notifyError);
        });

        $('#btnAddBankRule').on('click', function () {
            // 薄い文字の例は入力値ではない。どの欄が空かを送る前に示す（#1796）
            if (!String($('#glBankRulePattern').val() || '').trim()) {
                GL.notifyWarn(t('gl.bank.rulePatternRequired', '摘要の文字列を入力してください'));
                $('#glBankRulePattern').trigger('focus');
                return;
            }
            if (!String($('#glBankRuleAccount').val() || '').trim()) {
                GL.notifyWarn(t('gl.bank.ruleAccountRequired', '勘定科目コードを入力してください（欄の薄い文字は入力例です）'));
                $('#glBankRuleAccount').trigger('focus');
                return;
            }
            GL.api('/api/general-ledger/bank-statements/rules', {
                method: 'POST',
                json: {
                    legalEntityId: GL.currentEntityId(),
                    bankAccountId: accountId(),
                    direction: $('#glBankRuleDirection').val(),
                    matchType: 'CONTAINS',
                    pattern: $('#glBankRulePattern').val(),
                    accountCode: $('#glBankRuleAccount').val().trim(),
                    taxCode: $('#glBankRuleTax').val() || null
                }
            }).then(function () {
                GL.notifyOk(t('gl.bank.ruleSaved', '規則を足しました'));
                loadRules();
                loadLines();
            }).catch(GL.notifyError);
        });

        $(document).on('click', '.btn-delete-rule', function () {
            var ruleId = $(this).data('id');
            var label = $(this).closest('div').find('span').first().text().trim();
            SES.util.confirm(
                SES.i18n.t('gl.bank.ruleDeleteConfirm', [label],
                    '摘要規則「' + label + '」を削除しますか？'),
                function () {
                    GL.api('/api/general-ledger/bank-statements/rules/' + ruleId, { method: 'DELETE' })
                        .then(function () { loadRules(); loadLines(); })
                        .catch(GL.notifyError);
                },
                { title: SES.i18n.t('common.deleteConfirmTitle', '削除確認'),
                  confirmButtonText: SES.i18n.t('common.delete', '削除'),
                  confirmButtonColor: '#dc3545' });
        });

        $(document).on('click', '.btn-match-invoice', function () {
            var lineId = $(this).data('line');
            var invoiceId = $(this).data('invoice');
            // 手数料欄の初期値は残高との差（#1709）。上限を超える差は手数料ではなく一部の入金なので 0 にする（#1856）
            var defaultFee = defaultDepositFee(Number($(this).data('balance') || 0), Number($(this).data('line-amount') || 0));
            askAmount(t('gl.bank.fee', '差し引かれた振込手数料'), defaultFee).then(function (fee) {
                if (fee === null) return;
                GL.api('/api/general-ledger/bank-statements/lines/' + lineId + '/match-invoice', {
                    method: 'POST', json: { invoiceId: invoiceId, fee: fee }
                }).then(afterMatch).catch(GL.notifyError);
            });
        });

        $(document).on('click', '.btn-match-split', function () {
            var lineId = $(this).data('line');
            var targets = [];
            $('.bank-split-check[data-line="' + lineId + '"]:checked').each(function () {
                targets.push({
                    type: String($(this).data('type')), id: Number($(this).data('id')),
                    amount: Number($(this).data('amount') || 0), label: String($(this).data('label') || '')
                });
            });
            if (targets.length < 2) {
                GL.notifyWarn(t('error.gl.bank.splitNeedsTwo', '分ける相手を2つ以上選んでください'));
                return;
            }
            if (!window.Swal) return;
            openSplitDialog(lineId, Number($(this).data('amount') || 0), targets);
        });

        $(document).on('click', '.btn-match-payments', function () {
            var lineId = $(this).data('line');
            var lineAmount = Number($(this).data('amount') || 0);
            var bpIds = [];
            var expenseIds = [];
            var unpaidExpenses = [];
            var selectedTotal = 0;
            var shownPaidBpIds = [];
            var shownPaidExpenseIds = [];
            $('.bank-pay-check[data-line="' + lineId + '"]:checked').each(function () {
                var amt = Number($(this).data('amount') || 0);
                if (String($(this).data('already-paid')) === '1') {
                    ($(this).data('type') === 'BP_PAYMENT' ? shownPaidBpIds : shownPaidExpenseIds).push(Number($(this).data('id')));
                }
                if ($(this).data('type') === 'BP_PAYMENT') {
                    bpIds.push(Number($(this).data('id')));
                } else {
                    expenseIds.push(Number($(this).data('id')));
                    if (String($(this).data('already-paid')) !== '1') {
                        unpaidExpenses.push({ label: String($(this).data('label') || ''), amount: amt });
                    }
                }
                selectedTotal += amt;
            });
            var proceed = function () {
                var defaultFee = Math.max(0, lineAmount - selectedTotal);
                askAmount(t('gl.bank.feeAmount', '振込手数料（差額）'), defaultFee).then(function (fee) {
                    if (fee === null) return;
                    GL.api('/api/general-ledger/bank-statements/lines/' + lineId + '/match-payments', {
                        method: 'POST', json: {
                            bpPaymentIds: bpIds, expenseIds: expenseIds, feeAmount: fee,
                            shownPaidBpPaymentIds: shownPaidBpIds, shownPaidExpenseIds: shownPaidExpenseIds
                        }
                    }).then(afterMatch).catch(function (err) {
                        GL.notifyError(err);
                        // 支払の状態が変わっていた時は、今の状態で選び直せるよう読み直す（#1868）
                        if (err && err.status === 409) loadLines();
                    });
                });
            };
            if (unpaidExpenses.length > 0 && window.Swal) {
                var listHtml = '<ul class="text-start small mb-0 mt-2">' + unpaidExpenses.map(function (item) {
                    return '<li>' + GL.esc(item.label) + ' ' + GL.yen(item.amount) + '</li>';
                }).join('') + '</ul>';
                Swal.fire({
                    icon: 'warning',
                    title: t('gl.bank.expenseConfirmTitle', '経費の対応づけ確認'),
                    html: GL.esc(t('gl.bank.expenseConfirmWarning', '未払の経費を支払済にすると、後からこの画面では未処理へ戻せません。経費番号と金額を確認して続行しますか？')) + listHtml,
                    showCancelButton: true,
                    confirmButtonText: t('common.confirm', '確認'),
                    cancelButtonText: t('common.cancel', 'キャンセル')
                }).then(function (r) {
                    if (r.isConfirmed) proceed();
                });
                return;
            }
            proceed();
        });

        $(document).on('click', '.btn-match-existing', function () {
            var lineId = $(this).data('line');
            GL.api('/api/general-ledger/bank-statements/lines/' + lineId + '/match-existing', {
                method: 'POST',
                json: {
                    linkType: $(this).data('link-type'),
                    targetId: Number($(this).data('target'))
                }
            }).then(afterMatch).catch(GL.notifyError);
        });

        $(document).on('click', '.btn-unlink-line', function () {
            var lineId = $(this).data('line');
            if (!window.Swal) return;
            Swal.fire({
                title: t('gl.bank.unlinkConfirm', 'この明細の対応づけを解除しますか？'),
                input: 'text',
                showCancelButton: true, confirmButtonText: t('common.confirm', '確認'),
                cancelButtonText: t('common.cancel', 'キャンセル')
            }).then(function (r) {
                if (!r.isConfirmed) return;
                GL.api('/api/general-ledger/bank-statements/lines/' + lineId + '/unlink', {
                    method: 'POST', json: { reason: r.value || '' }
                }).then(function () {
                    GL.notifyOk(t('gl.bank.unlinked', '解除しました'));
                    loadAccounts(GL.currentEntityId());
                }).catch(GL.notifyError);
            });
        });

        $(document).on('click', '.btn-match-account', function () {
            GL.api('/api/general-ledger/bank-statements/lines/' + $(this).data('line') + '/match-account', {
                method: 'POST',
                json: { accountCode: $(this).data('code'), taxCode: $(this).data('tax') || null }
            }).then(afterMatch).catch(GL.notifyError);
        });

        $(document).on('click', '.btn-match-account-manual', function () {
            var lineId = $(this).data('line');
            var code = $('.bank-account-code[data-line="' + lineId + '"]').val();
            GL.api('/api/general-ledger/bank-statements/lines/' + lineId + '/match-account', {
                method: 'POST', json: { accountCode: code, saveRule: true }
            }).then(afterMatch).catch(GL.notifyError);
        });

        $(document).on('click', '.btn-match-transfer', function () {
            GL.api('/api/general-ledger/bank-statements/lines/' + $(this).data('line') + '/match-transfer', {
                method: 'POST', json: { otherLineId: Number($(this).data('other')) }
            }).then(afterMatch).catch(GL.notifyError);
        });

        $(document).on('click', '.btn-exclude-line', function () {
            var lineId = $(this).data('line');
            if (!window.Swal) return;
            Swal.fire({
                title: t('gl.bank.exclude', '対象外にする'), input: 'text',
                showCancelButton: true, confirmButtonText: t('common.confirm', '確認'),
                cancelButtonText: t('common.cancel', 'キャンセル')
            }).then(function (r) {
                if (!r.isConfirmed) return;
                GL.api('/api/general-ledger/bank-statements/lines/' + lineId + '/exclude', {
                    method: 'POST', json: { reason: r.value }
                }).then(afterMatch).catch(GL.notifyError);
            });
        });
    });
})();
