/**
 * 給与情報（freee人事労務 給与・賞与参照）画面。
 *
 * <ul>
 *   <li>接続状態の4状態（未設定/接続済み/再認可必要/設定不備）を区別し、管理者だけに接続・再接続・解除を出す</li>
 *   <li>対応付けは内部要員とfreee従業員のselect選択式。生ID入力は行わない</li>
 *   <li>給与・賞与は年・月・種別を指定して取得。二重送信防止とloading表示</li>
 *   <li>金額はnull（計算中・未確定）と0円を区別する。項目明細は区分付きで全件表示（同名も保持）</li>
 *   <li>金額・氏名・外部IDをconsoleへ出力しない</li>
 * </ul>
 */
(() => {
    'use strict';

    const esc = v => $('<div>').text(v == null ? '' : v).html();
    const t = (key, fallback) => SES.i18n.t(key, fallback);
    const yen = v => v == null ? '' : Number(v).toLocaleString('ja-JP') + t('payroll.amount.suffix', '円');
    /** nullは「—」（計算中/未確定）、0は「0円」として区別する。 */
    const amountCell = v => v == null
        ? '<span class="badge bg-warning-subtle text-warning-emphasis">' + esc(t('payroll.calc.calculating', '計算中')) + '</span>'
        : yen(v);

    const categoryLabel = category => SES.i18n.t('payroll.category.' + category, String(category));

    /** JSON成否で判定する接続解除。opaque 302を成功扱いしない（HFP-01-BUG-02）。 */
    async function disconnectFreee() {
        const confirmed = await Swal.fire({
            title: t('payroll.disconnect.confirmTitle', 'freee接続を解除しますか？'),
            text: t('payroll.disconnect.confirmText', 'freee側のtokenを失効させ、このシステムの接続情報を削除します。対応付けは削除されません。'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('payroll.disconnect.confirmButton', '解除する'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        });
        if (!confirmed.value) {
            return;
        }
        try {
            await SES.api.delete('/integrations/freee');
            SES.toast.success(t('payroll.disconnect.done', '接続を解除しました'));
            await load();
        } catch (e) {
            // SES.apiが業務エラーをtoast済み。成功toastは出さない。
        }
    }

    /**
     * 接続ボタンの表示制御。HTML hidden属性は使わず、hiddenプロパティとdisplayを同期する
     * （[hidden]{display:none!important} がjQuery .show()を無効化するため）。
     */
    function setBtnVisible($btn, visible) {
        if (!$btn || !$btn.length) {
            return;
        }
        $btn.prop('hidden', !visible);
        if (visible) {
            $btn.css('display', '');
        } else {
            $btn.css('display', 'none');
        }
    }

    function renderStatus(status) {
        const badge = $('#statusBadge');
        const companyName = $('#companyName');
        const action = $('#statusAction');
        const connectBtn = $('#connectBtn');
        const reconnectBtn = $('#reconnectBtn');
        const disconnectBtn = $('#disconnectBtn');
        const isAdmin = connectBtn.length > 0 || reconnectBtn.length > 0 || disconnectBtn.length > 0;

        setBtnVisible(connectBtn, false);
        setBtnVisible(reconnectBtn, false);
        setBtnVisible(disconnectBtn, false);
        companyName.text(status.companyName || '');
        action.text(status.action || '');

        if (status.status === 'CONNECTED') {
            badge.removeClass('bg-secondary bg-warning bg-danger').addClass('bg-success').text(t('payroll.status.connected', '接続済み'));
            if (isAdmin) {
                setBtnVisible(disconnectBtn, true);
            }
        } else if (status.status === 'REAUTH_REQUIRED') {
            badge.removeClass('bg-secondary bg-success bg-danger').addClass('bg-warning').text(t('payroll.status.reauthRequired', '再認可が必要'));
            if (isAdmin) {
                setBtnVisible(reconnectBtn, true);
            }
        } else if (status.status === 'MISCONFIGURED') {
            // 設定不備のまま認可へ進んでも失敗して戻るだけのため、接続ボタンは出さない
            // （案内は status.action の文言で出す）。
            badge.removeClass('bg-secondary bg-success bg-warning').addClass('bg-danger').text(t('payroll.status.misconfigured', '設定不備'));
        } else {
            badge.removeClass('bg-success bg-warning bg-danger').addClass('bg-secondary').text(t('payroll.status.disconnected', '未接続'));
            if (isAdmin) {
                setBtnVisible(connectBtn, true);
            }
        }
        const isConnected = status && (status.connected === true || status.status === 'CONNECTED');
        $('#linkForm button[type="submit"], #unlinkBtn, #statementFetchBtn, #dryRunBtn').prop('disabled', !isConnected);
        $('#linkEngineerId, #linkEmployeeId, #dryRunEngineerIds').prop('disabled', !isConnected);
        if (!isConnected) {
            $('#statementMessage').removeClass('text-danger').addClass('text-muted')
                .text(t('payroll.connection.requiredHint', 'freee接続完了後に対応付けおよび明細取得を実行できます。'));
        }
    }

    function linkStateBadge(e) {
        if (e.linkState === 'LINKED') {
            return '<span class="badge bg-success-subtle text-success-emphasis">' + esc(t('payroll.linkState.linked', '対応済み')) + '</span>'
                + (e.linkedEngineerName ? ' ' + esc(e.linkedEngineerName) : '');
        }
        if (e.linkState === 'RECONFIRM_REQUIRED') {
            let html = '<span class="badge bg-warning-subtle text-warning-emphasis">' + esc(t('payroll.linkState.reconfirm', '要再確認')) + '</span>';
            if (e.linkedEngineerName) {
                html += ' ' + esc(e.linkedEngineerName);
            }
            if (e.linkedEngineerId) {
                html += ' <button type="button" class="btn btn-outline-danger btn-sm py-0"'
                    + ' data-unlink-engineer-id="' + esc(e.linkedEngineerId) + '">' + esc(t('payroll.linkState.unlinkButton', '解除')) + '</button>';
            }
            return html;
        }
        return '<span class="badge bg-secondary-subtle text-secondary-emphasis">' + esc(t('payroll.linkState.unlinked', '未対応')) + '</span>';
    }

    function renderEmployees(employees) {
        const container = $('#payrollEmployees');
        if (!employees || employees.length === 0) {
            container.html('<p class="text-muted mb-0">' + esc(t('payroll.employee.empty', '従業員がいません（全期間従業員0件）')) + '</p>');
            return;
        }
        const rows = employees.map(e => {
            const retire = e.retireDate
                ? '<span class="badge bg-secondary-subtle text-secondary-emphasis">' + esc(t('payroll.employee.retired', '退職')) + '</span>' : '';
            const payrollOut = e.payrollCalculation === false
                ? '<span class="badge bg-secondary-subtle text-secondary-emphasis">' + esc(t('payroll.employee.payrollExcluded', '給与対象外')) + '</span>' : '';
            return '<tr>'
                + '<td>' + esc(e.num) + '</td>'
                + '<td>' + esc(e.displayName) + '</td>'
                + '<td>' + retire + ' ' + payrollOut + '</td>'
                + '<td>' + linkStateBadge(e) + '</td>'
                + '</tr>';
        }).join('');
        container.html('<table class="table table-sm table-striped align-middle mb-0">'
            + '<caption class="visually-hidden">' + esc(t('payroll.employee.listCaption', 'freee従業員一覧')) + '</caption>'
            + '<thead><tr><th scope="col">' + esc(t('payroll.employee.number', '従業員番号')) + '</th><th scope="col">' + esc(t('payroll.employee.displayName', '表示名')) + '</th>'
            + '<th scope="col">' + esc(t('payroll.employee.state', '在退職・対象')) + '</th><th scope="col">' + esc(t('payroll.employee.linkState', '対応付け状態')) + '</th></tr></thead>'
            + '<tbody>' + rows + '</tbody></table>');
        container.find('button[data-unlink-engineer-id]').on('click', async function () {
            const engineerId = $(this).data('unlink-engineer-id');
            await unlinkEngineer(engineerId);
        });
    }

    async function unlinkEngineer(engineerId) {
        if (!engineerId) {
            SES.toast.warning(t('payroll.unlink.selectEngineer', '解除する内部要員を選択してください'));
            return;
        }
        const confirmed = await Swal.fire({
            title: t('payroll.unlink.confirmTitle', '対応付けを解除しますか？'),
            text: t('payroll.unlink.confirmText', '選択した内部要員のfreee従業員対応付けを解除します。'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('payroll.disconnect.confirmButton', '解除する'),
            cancelButtonText: t('common.cancel', 'キャンセル')
        });
        if (!confirmed.value) {
            return;
        }
        try {
            await SES.api.delete('/api/payroll/links/' + encodeURIComponent(engineerId));
            SES.toast.success(t('payroll.unlink.done', '対応付けを解除しました'));
            await load();
        } catch (err) {
            // SES.apiがエラー内容をtoast済み
        }
    }

    function fillCandidateSelect(candidates) {
        const sel = $('#linkEngineerId');
        const options = (candidates || []).map(c =>
            '<option value="' + esc(c.id) + '">' + esc(c.fullName) + '</option>').join('');
        sel.html('<option value="">' + esc(t('common.select', '選択してください')) + '</option>' + options);
        // ドライラン対象（#1762）も同じ候補から複数選択する
        $('#dryRunEngineerIds').html(options);
    }

    function fillEmployeeSelect(employees) {
        const sel = $('#linkEmployeeId');
        const options = (employees || []).map(e =>
            '<option value="' + esc(e.id) + '">' + esc(e.num + ' ' + e.displayName) + '</option>').join('');
        sel.html('<option value="">' + esc(t('common.select', '選択してください')) + '</option>' + options);
    }

    async function load() {
        let status;
        try {
            status = await SES.api.get('/api/payroll/status');
        } catch (e) {
            renderStatus({ status: 'DISCONNECTED', companyName: '', action: '' });
            return;
        }
        renderStatus(status);

        if (!status.connected) {
            $('#payrollEmployees').html('<p class="text-muted mb-0">' + esc(t('payroll.employee.afterConnect', '接続後に従業員を取得できます')) + '</p>');
            fillCandidateSelect([]);
            fillEmployeeSelect([]);
            return;
        }
        try {
            const [employees, candidates] = await Promise.all([
                SES.api.get('/api/payroll/employees'),
                SES.api.get('/api/payroll/engineer-candidates')
            ]);
            renderEmployees(employees);
            fillCandidateSelect(candidates);
            fillEmployeeSelect(employees);
        } catch (e) {
            $('#payrollEmployees').html('<p class="text-danger mb-0">' + esc(t('payroll.employee.loadFailed', '従業員情報の取得に失敗しました。時間を置いて再実行してください')) + '</p>');
        }
    }

    function detailRows(items) {
        if (!items || items.length === 0) {
            return '<p class="text-muted mb-0">' + esc(t('payroll.detail.noItems', '明細項目がありません（計算中または未設定）')) + '</p>';
        }
        return '<div class="table-responsive"><table class="table table-sm mb-0">'
            + '<thead><tr><th scope="col">' + esc(t('payroll.detail.category', '区分')) + '</th><th scope="col">' + esc(t('payroll.detail.itemName', '項目名')) + '</th><th scope="col" class="text-end">' + esc(t('payroll.detail.amount', '金額')) + '</th></tr></thead>'
            + '<tbody>' + items.map(it =>
                '<tr><td>' + esc(categoryLabel(it.category)) + '</td>'
                + '<td>' + esc(it.name) + '</td>'
                + '<td class="text-end">' + amountCell(it.amount) + '</td></tr>').join('')
            + '</tbody></table></div>';
    }

    function openDetail(s) {
        // .text() はHTMLとして解釈しないため、氏名をescapeすると二重エスケープ表示になる
        $('#statementDetailModalLabel').text(
            (s.type === 'bonus' ? t('payroll.statement.bonusDetail', '賞与明細') : t('payroll.statement.salaryDetail', '給与明細')) + ' - ' + (s.engineerName || ''));
        $('#statementDetailBody').html(detailRows(s.items));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('statementDetailModal')).show();
    }

    function renderStatements(list, year, month, type, containerSel, messageSel) {
        const message = $(messageSel || '#statementMessage');
        const container = $(containerSel || '#payrollStatements');
        if (!list || list.length === 0) {
            message.removeClass('text-danger').addClass('text-muted').text(t('payroll.statement.empty', '該当する明細がありません'));
            container.html('');
            return;
        }
        message.text('');
        const salaryExtra = type === 'salary'
            ? '<th scope="col" class="text-end">' + esc(t('payroll.statement.employerShare', '会社負担')) + '</th>' : '';
        const rows = list.map(s => {
            // #649: 確定は fixed === true のときだけ。null・未設定を確定と誤表示しない。
            const statusBadge = s.calculationStatus === 'calculating'
                ? '<span class="badge bg-warning-subtle text-warning-emphasis">' + esc(t('payroll.calc.calculating', '計算中')) + '</span>'
                : (s.fixed !== true
                    ? '<span class="badge bg-secondary-subtle text-secondary-emphasis">' + esc(t('payroll.calc.unfixed', '未確定')) + '</span>'
                    : '<span class="badge bg-success-subtle text-success-emphasis">' + esc(t('payroll.calc.fixed', '確定')) + '</span>');
            const payDate = s.payDate || '—';
            const detailBtn = '<button type="button" class="btn btn-outline-secondary btn-sm" data-statement-id="' + esc(s.employeeId) + '">' + esc(t('payroll.statement.detail', '明細')) + '</button>';
            return '<tr>'
                + '<td>' + esc(s.engineerName) + '</td>'
                + '<td>' + esc(s.employeeNumber || '') + '</td>'
                + '<td>' + esc(payDate) + '</td>'
                + '<td>' + statusBadge + '</td>'
                + '<td class="text-end">' + amountCell(s.grossAmount) + '</td>'
                + '<td class="text-end">' + amountCell(s.deductionAmount) + '</td>'
                + (type === 'salary' ? '<td class="text-end">' + amountCell(s.employerShareAmount) + '</td>' : '')
                + '<td class="text-end fw-bold">' + amountCell(s.netAmount) + '</td>'
                + '<td>' + detailBtn + '</td>'
                + '</tr>';
        }).join('');
        container.html('<table class="table table-sm table-striped align-middle mb-0">'
            + '<caption class="visually-hidden">' + esc(SES.i18n.t('payroll.statement.listCaption',
                type === 'bonus' ? t('payroll.statement.type.bonus', '賞与') : t('payroll.statement.type.salary', '給与'),
                String(year), String(month))) + '</caption>'
            + '<thead><tr><th scope="col">' + esc(t('payroll.link.engineer', '内部要員')) + '</th><th scope="col">' + esc(t('payroll.employee.number', '従業員番号')) + '</th><th scope="col">' + esc(t('payroll.statement.payDate', '支払日')) + '</th>'
            + '<th scope="col">' + esc(t('payroll.statement.status', '状態')) + '</th><th scope="col" class="text-end">' + esc(t('payroll.statement.gross', '総支給額')) + '</th>'
            + '<th scope="col" class="text-end">' + esc(t('payroll.statement.deductionTotal', '控除合計')) + '</th>' + salaryExtra
            + '<th scope="col" class="text-end">' + esc(t('payroll.statement.net', '差引支給額')) + '</th><th scope="col">' + esc(t('common.actions', '操作')) + '</th></tr></thead>'
            + '<tbody>' + rows + '</tbody></table>');

        container.find('button[data-statement-id]').on('click', function () {
            const id = $(this).data('statement-id');
            const found = list.find(x => x.employeeId === String(id));
            if (found) {
                openDetail(found);
            }
        });
    }

    /** OAuth callbackのredirect（?connected=1 / ?error=<kind>&reason=<message key>）を表示し、URLから除去する。 */
    function showOAuthResult() {
        const params = new URLSearchParams(window.location.search);
        if (!params.has('connected') && !params.has('error')) {
            return;
        }
        if (params.get('connected') === '1') {
            SES.toast.success(SES.i18n.t('payroll.oauth.connected', 'freeeに接続しました'));
        } else {
            const kind = params.get('error');
            const reason = params.get('reason');
            let text;
            if (reason && /^error\.payroll\.[A-Za-z]{1,60}$/.test(reason)) {
                text = SES.i18n.t(reason);
            } else if (kind === 'denied') {
                text = SES.i18n.t('payroll.oauth.denied', 'freee側で連携が許可されませんでした');
            } else if (kind === 'state') {
                text = SES.i18n.t('payroll.oauth.state', '認可の有効期限が切れたか、別の画面から開始されました。もう一度接続してください');
            } else if (kind === 'config') {
                text = SES.i18n.t('error.payroll.configIncomplete');
            } else {
                text = SES.i18n.t('error.payroll.oauthFailed');
            }
            Swal.fire({
                icon: 'error',
                title: SES.i18n.t('payroll.oauth.failedTitle', 'freee接続に失敗しました'),
                text: text
            });
        }
        window.history.replaceState(null, '', window.location.pathname);
    }

    function init() {
        showOAuthResult();
        $('#connectBtn, #reconnectBtn').on('click', () => {
            window.location.href = '/integrations/freee/authorize';
        });
        $('#disconnectBtn').on('click', disconnectFreee);

        $('#linkForm').on('submit', async e => {
            e.preventDefault();
            const engineerId = $('#linkEngineerId').val();
            const employeeId = $('#linkEmployeeId').val();
            if (!engineerId || !employeeId) {
                SES.toast.warning(t('payroll.link.selectBoth', '内部要員とfreee従業員を選択してください'));
                return;
            }
            try {
                await SES.api.put('/api/payroll/links/' + encodeURIComponent(engineerId)
                    + '?employeeId=' + encodeURIComponent(employeeId));
                SES.toast.success(t('payroll.link.done', '対応付けしました'));
                await load();
            } catch (err) {
                // SES.apiがエラー内容をtoast済み
            }
        });

        $('#unlinkBtn').on('click', async () => {
            await unlinkEngineer($('#linkEngineerId').val());
        });

        const now = new Date();
        $('#statementYear').val(now.getFullYear());
        $('#statementMonth').val(now.getMonth() + 1);

        $('#statementForm').on('submit', async e => {
            e.preventDefault();
            const year = $('#statementYear').val();
            const month = $('#statementMonth').val();
            const type = $('#statementType').val();
            const btn = $('#statementFetchBtn');
            const message = $('#statementMessage');
            btn.prop('disabled', true);
            message.removeClass('text-danger text-muted').text(t('common.loading', '読み込み中...'));
            try {
                const list = await SES.api.get('/api/payroll/statements',
                    { year: year, month: month, type: type });
                renderStatements(list, year, month, type);
            } catch (err) {
                message.addClass('text-danger')
                    .text(t('payroll.statement.loadFailed', '明細の取得に失敗しました。接続状態・権限・プランをご確認のうえ、時間を置いて再実行してください'));
            } finally {
                btn.prop('disabled', false);
            }
        });

        $('#dryRunForm').on('submit', async e => {
            e.preventDefault();
            const engineerIds = ($('#dryRunEngineerIds').val() || []).map(Number);
            if (engineerIds.length === 0) {
                SES.toast.warning(t('payroll.dryRun.selectTarget', '対象要員を1名以上選択してください'));
                return;
            }
            const year = Number($('#statementYear').val());
            const month = Number($('#statementMonth').val());
            const type = $('#statementType').val();
            const btn = $('#dryRunBtn');
            const message = $('#dryRunMessage');
            btn.prop('disabled', true);
            message.removeClass('text-danger text-muted').text(t('common.loading', '読み込み中...'));
            try {
                const result = await SES.api.post('/api/payroll/statements/dry-run',
                    { engineerIds: engineerIds, year: year, month: month, type: type });
                const statements = (result && result.statements) || [];
                if (statements.length === 0) {
                    message.removeClass('text-danger').addClass('text-muted')
                        .text(t('payroll.dryRun.empty', '対象要員の明細がありませんでした'));
                    $('#dryRunResults').html('');
                } else {
                    renderStatements(statements, year, month, type, '#dryRunResults', '#dryRunMessage');
                }
                const missing = (result && result.missingEngineerIds) || [];
                if (missing.length > 0) {
                    const nameOf = id => {
                        const opt = $('#dryRunEngineerIds option[value="' + id + '"]');
                        return opt.length ? opt.text() : '#' + id;
                    };
                    message.removeClass('text-danger').addClass('text-muted').text(
                        t('payroll.dryRun.missing', '明細が返らなかった対象要員（未対応付け・当該月の明細なし等）:')
                        + ' ' + missing.map(nameOf).join(', '));
                }
            } catch (err) {
                message.addClass('text-danger')
                    .text(t('payroll.dryRun.loadFailed', 'ドライランに失敗しました。接続状態・権限・対象者をご確認のうえ、時間を置いて再実行してください'));
            } finally {
                btn.prop('disabled', false);
            }
        });

        load();
    }

    $(document).ready(init);
})();
