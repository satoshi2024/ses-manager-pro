(function (window, $) {
    'use strict';

    var organizations = [];
    var assignments = [];
    var users = [];
    var costCenters = [];
    var legalEntityPreview = null;
    var legalEntityNames = {};
    /** 編集中の組織・原価部門の状態（新しい登録は有効）。編集の保存で無効を有効へ戻さない。 */
    var organizationStatus = '有効';
    var costCenterStatus = '有効';
    /** 編集モーダルを開く取得の世代。連続クリックで古い応答が後から開かないようにする。 */
    var organizationEditGeneration = 0;

    function message(key, fallback) {
        return window.SES && SES.i18n && SES.i18n.t ? SES.i18n.t(key) : fallback;
    }

    // DBの日本語値（種別・状態）は表示時だけ変換する（#688）。種別は自由入力のため未知の値はそのまま出す。
    var ORGANIZATION_TYPE_KEYS = {
        '法人': 'organization.type.legal', '事業部': 'organization.type.division',
        '部': 'organization.type.department', '課': 'organization.type.section',
        'チーム': 'organization.type.team'
    };

    function organizationTypeLabel(type) {
        var key = ORGANIZATION_TYPE_KEYS[type];
        return key ? message(key, type) : (type || '');
    }

    function organizationStatusLabel(status) {
        if (status === '有効') { return message('organization.active', '有効'); }
        if (status === '無効') { return message('organization.inactive', '無効'); }
        return status || '';
    }

    function asOf() {
        return $('#organizationAsOf').val();
    }

    // ---------- 組織ツリー ----------

    function loadOrganizations() {
        // 無効化した組織も一覧に残し、「有効化」で戻せるようにする（#304）。
        var params = asOf() ? {asOf: asOf(), includeInactive: true} : {includeInactive: true};
        $.get('/api/organizations', params)
            .done(function (res) {
                if (res.code !== 200) { showError(res.message); return; }
                organizations = res.data || [];
                renderOrganizations();
                renderOrganizationOptions();
                loadCostCenters();
                loadLegalEntityNames();
            })
            .fail(function (xhr) { showError(errorText(xhr, 'organization.loadFailed', '組織一覧の取得に失敗しました')); });
    }

    /** 親子関係を辿って階層順に並べ、名称のインデントで木構造を表現する。 */
    function toTreeOrder(items) {
        var childrenOf = {};
        var known = {};
        items.forEach(function (item) { known[item.id] = true; });
        items.forEach(function (item) {
            var parentKey = item.parentId && known[item.parentId] ? item.parentId : 'root';
            (childrenOf[parentKey] = childrenOf[parentKey] || []).push(item);
        });
        var ordered = [];
        function walk(key, depth) {
            (childrenOf[key] || []).sort(function (a, b) {
                return String(a.code || '').localeCompare(String(b.code || ''));
            }).forEach(function (item) {
                ordered.push({item: item, depth: depth});
                walk(item.id, depth + 1);
            });
        }
        walk('root', 0);
        // scope の都合で親が見えない組織も必ず1回は出す（取りこぼすと編集不能になる）。
        if (ordered.length !== items.length) {
            var shown = {};
            ordered.forEach(function (row) { shown[row.item.id] = true; });
            items.forEach(function (item) {
                if (!shown[item.id]) { ordered.push({item: item, depth: 0}); }
            });
        }
        return ordered;
    }

    function renderOrganizations() {
        var rows = toTreeOrder(organizations).map(function (row) {
            var item = row.item;
            var indent = new Array(row.depth + 1).join('　') + (row.depth > 0 ? '└ ' : '');
            var toggleLabel = item.status === '有効' ? message('organization.disable', '無効化') : message('organization.enable', '有効化');
            var action = '<button class="btn btn-sm btn-outline-info me-1" onclick="editOrganization(' + item.id + ')" title="' + escapeAttr(message('common.edit', '編集')) + '"><i class="bi bi-pencil"></i></button>'
                + '<button class="btn btn-sm btn-outline-warning me-1" onclick="openMergeModal(' + item.id + ')" title="' + escapeAttr(message('organization.merge', '統合')) + '"><i class="bi bi-sign-merge-left"></i></button>'
                + '<button class="btn btn-sm btn-outline-secondary me-1" onclick="toggleOrganizationStatus(' + item.id + ', \'' + (item.status === '有効' ? '無効' : '有効') + '\')">' + escapeHtml(toggleLabel) + '</button>'
                + '<button class="btn btn-sm btn-outline-danger" onclick="deleteOrganization(' + item.id + ')" title="' + escapeAttr(message('common.delete', '削除')) + '"><i class="bi bi-trash"></i></button>';
            var statusBadge = item.status === '有効'
                ? '<span class="badge bg-success">' + escapeHtml(organizationStatusLabel(item.status)) + '</span>'
                : '<span class="badge bg-secondary">' + escapeHtml(organizationStatusLabel(item.status)) + '</span>';
            return '<tr><td>' + escapeHtml(indent) + escapeHtml(item.name) + '</td><td>' + escapeHtml(item.code)
                + '</td><td>' + escapeHtml(organizationTypeLabel(item.type)) + '</td><td>' + legalEntityCell(item.legalEntityId)
                + '</td><td>' + escapeHtml(item.validFrom) + '</td><td>' + statusBadge
                + '</td><td class="text-end">' + action + '</td></tr>';
        }).join('');
        $('#organizationTableBody').html(rows || '<tr><td colspan="7" class="text-center text-muted">—</td></tr>');
        attachLegalEntityCandidates();
    }

    // ---------- 法人 ----------

    function legalEntityEditable() {
        return $('#organizationPageConfig').attr('data-legal-entity-editable') === 'true';
    }

    function legalEntityCell(value) {
        return value == null
            ? '<span class="text-warning">' + escapeHtml(message('organization.legalEntity.unset', '未設定')) + '</span>'
            : '<span data-legal-entity-name="' + escapeAttr(value) + '">' + escapeHtml(legalEntityLabel(value)) + '</span>'
                + ' <span class="text-muted small">(' + escapeHtml(value) + ')</span>';
    }

    /** 番号だけでは何の法人か分からないため、名前を添える（#1756）。候補APIに無い時は、一覧の法人（最上位の組織）の名前を使う。 */
    function legalEntityName(value) {
        var name = legalEntityNames[String(value)];
        if (name) { return name; }
        var owners = organizations.filter(function (item) { return String(item.legalEntityId) === String(value); });
        var owner = owners.find(function (item) { return item.type === '法人'; })
            || owners.find(function (item) { return !item.parentId; });
        return owner ? owner.name : '';
    }

    /** 一覧は名前を待たずに出し、正式名称が取れたら欄だけを書き直す。取れなくても組織の名前で出ている。 */
    function loadLegalEntityNames() {
        $.get('/api/autocomplete/legal-entities').done(function (res) {
            if (!res || res.code !== 200) { return; }
            legalEntityNames = {};
            (res.data || []).forEach(function (item) { legalEntityNames[String(item.id)] = item.name; });
            $('[data-legal-entity-name]').each(function () {
                $(this).text(legalEntityLabel($(this).attr('data-legal-entity-name')));
            });
        });
    }

    function legalEntityLabel(value) {
        return legalEntityName(value) || message('organization.legalEntity.unnamed', '法人名が未登録');
    }

    /** 組織に既に付いている番号（重複なし・昇順）。1社の企業では1つだけになる。 */
    function usedLegalEntityIds() {
        var seen = {};
        organizations.forEach(function (item) {
            if (item.legalEntityId != null) { seen[item.legalEntityId] = true; }
        });
        return Object.keys(seen).sort(function (a, b) { return Number(a) - Number(b); });
    }

    function attachLegalEntityCandidates() {
        var items = usedLegalEntityIds().map(function (id) {
            var owner = organizations.find(function (item) { return String(item.legalEntityId) === id; });
            return {value: id, label: owner ? owner.name : ''};
        });
        ['organizationLegalEntity', 'costCenterLegalEntity', 'assignLegalEntityId'].forEach(function (id) {
            var input = document.getElementById(id);
            if (input && window.SES && SES.autocomplete) { SES.autocomplete.attach(input, {items: items}); }
        });
        // 番号は管理者だけが決める。ほかの利用者には見せるだけにする（保存では今の値をそのまま送る）。
        $('#organizationLegalEntity, #costCenterLegalEntity').prop('readonly', !legalEntityEditable());
    }

    /** 新しい組織の番号の初期値: 親の番号。親が無ければ、使われている番号が1つだけの時にその番号。 */
    function defaultLegalEntity(parentId) {
        var parent = organizations.find(function (item) { return String(item.id) === String(parentId); });
        if (parent) { return parent.legalEntityId == null ? '' : parent.legalEntityId; }
        var used = usedLegalEntityIds();
        return used.length === 1 ? used[0] : '';
    }

    /** 番号の入力を読む。空は null（更新では変更しない）。数字以外・範囲外は undefined。 */
    function readLegalEntity(selector) {
        var text = String($(selector).val() || '').trim();
        if (text === '') { return null; }
        if (!/^[1-9][0-9]{0,8}$/.test(text)) { return undefined; }
        return Number(text);
    }

    function legalEntityOrError(selector) {
        var value = readLegalEntity(selector);
        if (value === undefined) {
            showError(message('error.organization.legalEntity.invalid', '法人の番号は1以上の整数（9桁まで）で入力してください'));
        }
        return value;
    }

    function openLegalEntityAssignModal() {
        legalEntityPreview = null;
        $('#legalEntityAssignResult').empty();
        $('#legalEntityAssignExecute').prop('disabled', true);
        var used = usedLegalEntityIds();
        $('#assignLegalEntityId').val(used.length === 0 ? '1' : (used.length === 1 ? used[0] : ''));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('legalEntityAssignModal')).show();
    }

    function previewLegalEntityAssign() {
        var value = legalEntityOrError('#assignLegalEntityId');
        legalEntityPreview = null;
        $('#legalEntityAssignExecute').prop('disabled', true);
        if (value === undefined) { return; }
        if (value === null) {
            showError(message('error.organization.legalEntity.invalid', '法人の番号は1以上の整数（9桁まで）で入力してください'));
            return;
        }
        $.get('/api/organizations/legal-entity/preview', {legalEntityId: value})
            .done(function (res) {
                if (res.code !== 200) { showError(res.message); return; }
                legalEntityPreview = res.data;
                renderLegalEntityPreview(res.data);
            })
            .fail(function (xhr) { showError(errorText(xhr, 'organization.legalEntity.assign.failed', '割り当てられませんでした')); });
    }

    function recordCategoryLabel(category) {
        var keys = {
            CUSTOMER: 'organization.legalEntity.record.customer',
            ENGINEER: 'organization.legalEntity.record.engineer',
            PROJECT: 'organization.legalEntity.record.project',
            CONTRACT: 'organization.legalEntity.record.contract',
            INVOICE: 'organization.legalEntity.record.invoice',
            SALES: 'organization.legalEntity.record.sales',
            INTAKE: 'organization.legalEntity.record.intake',
            ATTENDANCE: 'organization.legalEntity.record.attendance',
            CALENDAR: 'organization.legalEntity.record.calendar',
            INTEGRATION: 'organization.legalEntity.record.integration',
            ACCOUNT: 'organization.legalEntity.record.account',
            ASSET: 'organization.legalEntity.record.asset',
            DOCUMENT: 'organization.legalEntity.record.document',
            IMPORT: 'organization.legalEntity.record.importJob',
            AI: 'organization.legalEntity.record.ai',
            RETENTION: 'organization.legalEntity.record.retention',
            ISSUER_PROFILE: 'organization.legalEntity.record.issuerProfile',
            BP_ORDER: 'organization.legalEntity.record.bpOrder',
            LABOR: 'organization.legalEntity.record.labor',
            GENERAL_LEDGER: 'organization.legalEntity.record.generalLedger'
        };
        return message(keys[category] || 'organization.legalEntity.record.other', category);
    }

    function recordList(records) {
        return (records || []).map(function (record) {
            return escapeHtml(recordCategoryLabel(record.category) + ' ' + record.recordCount);
        }).join(' / ');
    }

    function renderLegalEntityPreview(preview) {
        var html = '<div class="table-responsive"><table class="table table-dark table-sm mb-2"><tbody>'
            + previewRow('organization.legalEntity.assign.count.organization', preview.organizationCount)
            + previewRow('organization.legalEntity.assign.count.change', preview.organizationChange)
            + previewRow('organization.legalEntity.assign.count.unset', preview.organizationUnset)
            + previewRow('organization.legalEntity.assign.count.different', preview.organizationDifferent)
            + previewRow('organization.legalEntity.assign.count.costCenter', preview.costCenterChange)
            + '</tbody></table></div>';
        if (preview.otherRecords && preview.otherRecords.length) {
            html += alertHtml('danger', message('organization.legalEntity.assign.blockedByRecords', '別の法人の番号が付いた記録があるため、割り当てられません'))
                + '<div class="small text-danger mb-2">' + recordList(preview.otherRecords) + '</div>';
        }
        if (preview.codeConflicts && preview.codeConflicts.length) {
            html += alertHtml('danger', message('organization.legalEntity.assign.blockedByCode', '同じコードで期間の重なる組織または原価部門があるため、割り当てられません'))
                + '<div class="small text-danger mb-2">' + escapeHtml(preview.codeConflicts.join(', ')) + '</div>';
        }
        if (preview.recordsWithoutLegalEntity && preview.recordsWithoutLegalEntity.length) {
            html += alertHtml('warning', message('organization.legalEntity.assign.recordsWithout', '法人の番号の無い記録があります。この操作では番号を付けません'))
                + '<div class="small text-warning mb-2">' + recordList(preview.recordsWithoutLegalEntity) + '</div>';
        }
        var nothing = preview.organizationChange === 0 && preview.costCenterChange === 0;
        if (preview.organizationCount === 0) {
            html += alertHtml('info', message('organization.legalEntity.assign.noOrganization', '組織がまだありません。先に組織を登録してください'));
        } else if (nothing) {
            html += alertHtml('info', message('organization.legalEntity.assign.nothing', '全ての組織と原価部門に、この番号が付いています'));
        }
        $('#legalEntityAssignResult').html(html);
        $('#legalEntityAssignExecute').prop('disabled', !preview.assignable || nothing);
    }

    function previewRow(key, count) {
        return '<tr><td>' + escapeHtml(message(key, key)) + '</td><td class="text-end">' + escapeHtml(count) + '</td></tr>';
    }

    function alertHtml(kind, text) {
        return '<div class="alert alert-' + kind + ' py-2 mb-2">' + escapeHtml(text) + '</div>';
    }

    function executeLegalEntityAssign() {
        var preview = legalEntityPreview;
        if (!preview) { return; }
        var text = SES.i18n.t('organization.legalEntity.assign.confirm', [preview.legalEntityId, preview.organizationChange, preview.costCenterChange]);
        confirmThen(text, 'common.continue', '続行する', function () {
            $('#legalEntityAssignExecute').prop('disabled', true);
            $.ajax({
                url: '/api/organizations/legal-entity/assign', method: 'POST', contentType: 'application/json',
                data: JSON.stringify({
                    legalEntityId: preview.legalEntityId,
                    fingerprint: preview.fingerprint
                })
            }).done(function (res) {
                if (res.code !== 200) { showError(res.message); return; }
                bootstrap.Modal.getOrCreateInstance(document.getElementById('legalEntityAssignModal')).hide();
                Toast.success(message('organization.legalEntity.assign.done', '全ての組織に法人を割り当てました'));
                loadOrganizations();
            }).fail(function (xhr) {
                showError(errorText(xhr, 'organization.legalEntity.assign.failed', '割り当てられませんでした'));
            });
        });
    }

    function organizationOptionHtml(selectedId, includeBlank, sourceItems) {
        var source = sourceItems || organizations;
        var html = includeBlank ? '<option value="">—</option>' : '';
        // 新規に選べる候補は有効な組織だけ（一覧には無効も残る。#304）。
        var selectable = source.filter(function (item) { return item.status === '有効'; });
        // ただし現在値（編集中の親組織・原価部門の組織）が無効でも選択肢に残す。
        // 除外すると保存時に親が黙って null 化したり、空 option の無い原価部門では
        // 先頭の別組織へ黙って付け替わってしまう。基準日・scope で一覧に無い場合も
        // ID だけの option で現在値を保持する。
        if (selectedId !== '' && selectedId != null
                && !selectable.some(function (item) { return String(item.id) === String(selectedId); })) {
            var current = source.find(function (item) { return String(item.id) === String(selectedId); });
            selectable = selectable.concat([current || {id: selectedId, code: '', name: '#' + selectedId, status: '無効'}]);
        }
        return html + toTreeOrder(selectable).map(function (row) {
            var indent = new Array(row.depth + 1).join('　');
            var selected = String(row.item.id) === String(selectedId) ? ' selected' : '';
            var inactive = row.item.status === '有効' ? ''
                : '（' + message('organization.inactive', '無効') + '）';
            return '<option value="' + row.item.id + '"' + selected + '>'
                + escapeHtml(indent + row.item.code + ' ' + row.item.name + inactive) + '</option>';
        }).join('');
    }

    function renderOrganizationOptions() {
        $('#organizationParent').html(organizationOptionHtml('', true));
        $('#assignmentOrganization').html(organizationOptionHtml('', false));
        $('#costCenterOrganization').html(organizationOptionHtml('', false));
        $('#mergeTargetId').html(organizationOptionHtml('', false));
    }

    /** 親組織の無い（最上位の）組織を登録できるか。サーバーの判定（error.organization.rootNotAllowed）と同じ。 */
    function canCreateRootOrganization() {
        return $('#organizationPageConfig').attr('data-root-creatable') !== 'false';
    }

    function openOrganizationModal() {
        organizationStatus = '有効';
        $('#organizationId').val(''); $('#organizationVersion').val('0');
        $('#organizationCode').val(''); $('#organizationName').val(''); $('#organizationType').val('部');
        $('#organizationParent').html(organizationOptionHtml('', true));
        $('#organizationValidFrom').val(localDateString()); $('#organizationValidTo').val('');
        $('#organizationLegalEntity').val(defaultLegalEntity(''));
        $('#organizationParentHelp').toggleClass('d-none', canCreateRootOrganization());
        $('#organizationModalTitle').text(message('organization.new', '組織登録'));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('organizationModal')).show();
    }

    function editOrganization(id) {
        // 一覧の status / parentId は基準日（asOf）時点の値で、version は現在版。
        // そのまま編集モーダルへ入れて保存すると、過去の状態・親へ現在状態が
        // 巻き戻ってしまう（CAS は現在版なので通る）。編集は現在状態への更新
        // なので、現在値を取り直してから開く。取得できない時は開かない
        // （基準日の値で保存させない）。親候補も現在の一覧で作る。
        var generation = ++organizationEditGeneration;
        $.get('/api/organizations/' + id)
            .done(function (res) {
                if (generation !== organizationEditGeneration) { return; }
                if (res.code !== 200 || !res.data) {
                    showError(res.message || message('organization.loadFailed', '組織一覧の取得に失敗しました'));
                    return;
                }
                var item = res.data;
                $.get('/api/organizations', {includeInactive: true})
                    .done(function (listRes) {
                        if (generation !== organizationEditGeneration) { return; }
                        openOrganizationEditModal(item,
                            listRes.code === 200 && listRes.data ? listRes.data : null);
                    })
                    .fail(function () {
                        if (generation !== organizationEditGeneration) { return; }
                        openOrganizationEditModal(item, null);
                    });
            })
            .fail(function (xhr) { showError(errorText(xhr, 'organization.loadFailed', '組織一覧の取得に失敗しました')); });
    }

    // 自分自身と配下の組織は親に選べない（循環になる）。
    function withoutSelfAndDescendants(items, id) {
        var excluded = {};
        excluded[id] = true;
        var added = true;
        while (added) {
            added = false;
            items.forEach(function (entry) {
                if (!excluded[entry.id] && entry.parentId != null && excluded[entry.parentId]) {
                    excluded[entry.id] = true;
                    added = true;
                }
            });
        }
        return items.filter(function (entry) { return !excluded[entry.id]; });
    }

    function openOrganizationEditModal(item, currentOrganizations) {
        openOrganizationModal();
        organizationStatus = item.status || '有効';
        $('#organizationId').val(item.id); $('#organizationVersion').val(item.version == null ? 0 : item.version);
        $('#organizationCode').val(item.code); $('#organizationName').val(item.name);
        // 種別はサーバー側で自由入力（20文字まで）のため、固定の選択肢に無い現在値も残す。
        // そのまま val() すると未選択になり、保存で種別が黙って消える（必須エラーになる）。
        var typeSelect = $('#organizationType');
        if (item.type && !typeSelect.find('option').filter(function () { return this.value === item.type; }).length) {
            typeSelect.append($('<option>').val(item.type).text(item.type));
        }
        typeSelect.val(item.type);
        $('#organizationParent').html(organizationOptionHtml(item.parentId || '', true,
            withoutSelfAndDescendants(currentOrganizations || organizations, item.id)));
        $('#organizationValidFrom').val(item.validFrom); $('#organizationValidTo').val(item.validTo || '');
        $('#organizationLegalEntity').val(item.legalEntityId == null ? '' : item.legalEntityId);
        // 案内は登録の時だけ（既にある最上位の組織は、範囲内なら編集できる）。
        $('#organizationParentHelp').addClass('d-none');
        $('#organizationModalTitle').text(message('organization.edit', '組織編集'));
    }

    function saveOrganization() {
        var id = $('#organizationId').val();
        // 送ると必ず断られる登録は、送る前に止める（#1777）。
        if (!id && !$('#organizationParent').val() && !canCreateRootOrganization()) {
            showError(message('organization.parent.rootNotCreatable',
                '最上位の組織は作成できません。親組織を選んでください。最上位の組織が必要な時は、管理者に依頼してください。'));
            return;
        }
        var legalEntityId = legalEntityOrError('#organizationLegalEntity');
        if (legalEntityId === undefined) { return; }
        var payload = {
            legalEntityId: legalEntityId,
            code: $('#organizationCode').val(),
            name: $('#organizationName').val(),
            type: $('#organizationType').val(),
            parentId: $('#organizationParent').val() || null,
            validFrom: $('#organizationValidFrom').val(),
            validTo: $('#organizationValidTo').val() || null,
            status: organizationStatus,
            version: Number($('#organizationVersion').val() || 0)
        };
        if (!requireFields({'#organizationCode': 'organization.code', '#organizationName': 'organization.name',
            '#organizationValidFrom': 'organization.validFrom'})) { return; }
        send(id ? '/api/organizations/' + id : '/api/organizations', id ? 'PUT' : 'POST', payload, 'organizationModal',
            'organization.saveFailed', '組織の保存に失敗しました', loadOrganizations);
    }

    function toggleOrganizationStatus(id, status) {
        var item = organizations.find(function (entry) { return String(entry.id) === String(id); });
        if (!item) { showError(message('organization.saveFailed', '組織の保存に失敗しました')); return; }
        var version = item.version == null ? 0 : item.version;
        $.ajax({url: '/api/organizations/' + id + '/status?status=' + encodeURIComponent(status)
                + '&version=' + encodeURIComponent(version), method: 'PUT'})
            .done(function (res) { if (res.code === 200) { loadOrganizations(); } else { showError(res.message); } })
            .fail(function (xhr) { showError(errorText(xhr, 'organization.saveFailed', '組織の保存に失敗しました')); });
    }

    function deleteOrganization(id) {
        confirmThen(message('organization.deleteConfirm', 'この組織を削除しますか？'), 'common.delete', '削除', function () {
            $.ajax({url: '/api/organizations/' + id, method: 'DELETE'})
                .done(function (res) { if (res.code === 200) { loadOrganizations(); } else { showError(res.message); } })
                .fail(function (xhr) { showError(errorText(xhr, 'organization.saveFailed', '組織の保存に失敗しました')); });
        });
    }

    function openMergeModal(id) {
        var item = organizations.find(function (entry) { return entry.id === id; });
        if (!item) return;
        $('#mergeSourceId').val(item.id);
        $('#mergeSourceVersion').val(item.version == null ? 0 : item.version);
        $('#mergeTargetId').html(organizationOptionHtml('', false));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('organizationMergeModal')).show();
    }

    function mergeOrganization() {
        var id = $('#mergeSourceId').val();
        var payload = {targetOrganizationId: Number($('#mergeTargetId').val()), version: Number($('#mergeSourceVersion').val() || 0)};
        send('/api/organizations/' + id + '/merge', 'POST', payload, 'organizationMergeModal',
            'organization.saveFailed', '組織の保存に失敗しました', loadOrganizations);
    }

    // ---------- 所属・上長 ----------

    function loadUsers() {
        $.get('/api/autocomplete/assignable-users').done(function (res) {
            if (res.code !== 200) { showError(res.message); return; }
            users = res.data || [];
            var options = users.map(function (user) {
                // ロールはDB値が日本語のため表示言語へ写す（#725。未知のロールは値そのもの）。
                var roleLabel = window.SES && SES.i18n && SES.i18n.e ? SES.i18n.e('userRole', user.role) : user.role;
                return '<option value="' + user.id + '">' + escapeHtml((user.realName || user.username) + ' (' + roleLabel + ')') + '</option>';
            }).join('');
            $('#assignmentUser').html(options);
            $('#assignmentManager').html('<option value="">—</option>' + options);
            loadAssignments();
        }).fail(function (xhr) { showError(errorText(xhr, 'organization.assignment.loadFailed', '所属一覧の取得に失敗しました')); });
    }

    function loadAssignments() {
        var userId = $('#assignmentUser').val();
        if (!userId) { $('#assignmentTableBody').html('<tr><td colspan="6" class="text-center text-muted">—</td></tr>'); return; }
        // #1140: 過去・未来の期間も出し、開始日を間違えた異動を直せるようにする。
        $.get('/api/organizations/' + userId + '/assignments', {includeHistory: true})
            .done(function (res) {
                if (res.code !== 200) { showError(res.message); return; }
                assignments = res.data || [];
                renderAssignments();
            })
            .fail(function (xhr) { showError(errorText(xhr, 'organization.assignment.loadFailed', '所属一覧の取得に失敗しました')); });
    }

    function renderAssignments() {
        var orgById = {};
        organizations.forEach(function (item) { orgById[item.id] = item; });
        var userById = {};
        users.forEach(function (user) { userById[user.id] = user; });
        var rows = assignments.map(function (item) {
            var org = orgById[item.organizationId];
            var manager = userById[item.managerUserId];
            var period = (item.validFrom || '') + ' 〜 ' + (item.validTo || '');
            var primary = item.primaryFlag === 1
                ? '<span class="badge bg-info text-dark">' + escapeHtml(message('organization.assignment.primary', '主所属')) + '</span>' : '';
            var version = item.version == null ? 0 : item.version;
            var action = '<button class="btn btn-sm btn-outline-info me-1" onclick="editAssignment(' + item.id + ')">'
                + escapeHtml(message('common.edit', '編集')) + '</button>'
                + '<button class="btn btn-sm btn-outline-danger me-1" onclick="deleteAssignmentPeriod(' + item.id + ', ' + version + ')">'
                + escapeHtml(message('organization.assignment.deletePeriod', '期間を削除')) + '</button>'
                + (item.validTo ? '' : '<button class="btn btn-sm btn-outline-warning" onclick="releaseAssignment(' + item.id + ', ' + version + ')">'
                + escapeHtml(message('organization.assignment.release', '所属解除')) + '</button>');
            return '<tr><td>' + escapeHtml(org ? org.name : item.organizationId) + '</td><td>' + escapeHtml(item.positionName || '—')
                + '</td><td>' + escapeHtml(manager ? (manager.realName || manager.username) : '—') + '</td><td>' + primary
                + '</td><td>' + escapeHtml(period) + '</td><td class="text-end text-nowrap">' + action + '</td></tr>';
        }).join('');
        $('#assignmentTableBody').html(rows || '<tr><td colspan="6" class="text-center text-muted">—</td></tr>');
    }

    function openAssignmentModal(transferMode) {
        if (!$('#assignmentUser').val()) { showError(message('organization.assignment.loadFailed', '所属一覧の取得に失敗しました')); return; }
        $('#assignmentTransferMode').val(transferMode ? '1' : '');
        $('#assignmentEditId').val('');
        $('#assignmentValidTo').val('');
        // 異動は「今の主所属を閉じて新しい所属を開く」操作なので、現在の主所属の版番号を持ち回る。
        var currentPrimary = assignments.filter(function (item) { return item.primaryFlag === 1 && !item.validTo; })[0];
        $('#assignmentVersion').val(currentPrimary && currentPrimary.version != null ? currentPrimary.version : 0);
        $('#assignmentOrganization').html(organizationOptionHtml('', false));
        $('#assignmentPosition').val('');
        $('#assignmentManager').val('');
        $('#assignmentValidFrom').val(localDateString());
        $('#assignmentPrimary').prop('checked', !!transferMode);
        $('#assignmentModalTitle').text(transferMode
            ? message('organization.assignment.transfer', '異動')
            : message('organization.assignment.new', '所属登録'));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('assignmentModal')).show();
    }

    function saveAssignment() {
        var userId = $('#assignmentUser').val();
        var transfer = $('#assignmentTransferMode').val() === '1';
        var editId = $('#assignmentEditId').val();
        var payload = {
            organizationId: Number($('#assignmentOrganization').val()),
            positionName: $('#assignmentPosition').val() || null,
            managerUserId: $('#assignmentManager').val() ? Number($('#assignmentManager').val()) : null,
            primaryFlag: $('#assignmentPrimary').is(':checked') ? 1 : 0,
            validFrom: $('#assignmentValidFrom').val(),
            validTo: $('#assignmentValidTo').val() || null,
            version: Number($('#assignmentVersion').val() || 0)
        };
        if (editId) {
            send('/api/organizations/' + userId + '/assignments/' + editId, 'PUT', payload,
                'assignmentModal', 'organization.saveFailed', '組織の保存に失敗しました', loadAssignments);
            return;
        }
        var url = '/api/organizations/' + userId + (transfer ? '/transfer' : '/assignments');
        send(url, 'POST', payload, 'assignmentModal', 'organization.saveFailed', '組織の保存に失敗しました', loadAssignments);
    }

    /** 所属期間の訂正（#1140）。開始日を間違えた異動もここで直す。 */
    function editAssignment(assignmentId) {
        var item = assignments.find(function (entry) { return entry.id === assignmentId; });
        if (!item) return;
        $('#assignmentTransferMode').val('');
        $('#assignmentEditId').val(item.id);
        $('#assignmentVersion').val(item.version == null ? 0 : item.version);
        $('#assignmentOrganization').html(organizationOptionHtml(item.organizationId || '', false));
        $('#assignmentPosition').val(item.positionName || '');
        $('#assignmentManager').val(item.managerUserId || '');
        $('#assignmentValidFrom').val(item.validFrom || '');
        $('#assignmentValidTo').val(item.validTo || '');
        $('#assignmentPrimary').prop('checked', item.primaryFlag === 1);
        $('#assignmentModalTitle').text(message('organization.assignment.edit', '所属期間の訂正'));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('assignmentModal')).show();
    }

    /** 誤登録した所属期間そのものの削除（#1140）。 */
    function deleteAssignmentPeriod(assignmentId, version) {
        var userId = $('#assignmentUser').val();
        confirmThen(message('organization.assignment.deletePeriodConfirm',
            'この所属期間を削除しますか？期間が無かったことになります。'),
            'organization.assignment.deletePeriod', '期間を削除', function () {
                $.ajax({
                    url: '/api/organizations/' + userId + '/assignments/' + assignmentId
                        + '/period?version=' + encodeURIComponent(version),
                    method: 'DELETE'
                }).done(function (res) {
                    if (res.code === 200) { Toast.success(message('common.saveSuccess', '保存しました')); loadAssignments(); }
                    else { showError(res.message); }
                }).fail(function (xhr) { showError(errorText(xhr, 'organization.saveFailed', '組織の保存に失敗しました')); });
            });
    }

    function releaseAssignment(assignmentId, version) {
        var userId = $('#assignmentUser').val();
        confirmThen(message('organization.assignment.releaseConfirm', 'この所属を解除しますか？'), 'organization.assignment.release', '所属解除', function () {
            $.ajax({
                url: '/api/organizations/' + userId + '/assignments/' + assignmentId + '?version=' + encodeURIComponent(version),
                method: 'DELETE'
            }).done(function (res) {
                if (res.code === 200) { Toast.success(message('common.saveSuccess', '保存しました')); loadAssignments(); }
                else { showError(res.message); }
            }).fail(function (xhr) { showError(errorText(xhr, 'organization.saveFailed', '組織の保存に失敗しました')); });
        });
    }

    // ---------- 原価部門 ----------

    function loadCostCenters() {
        $.get('/api/organizations/cost-centers', asOf() ? {asOf: asOf()} : {})
            .done(function (res) {
                if (res.code !== 200) { showError(res.message); return; }
                costCenters = res.data || [];
                renderCostCenters();
            })
            .fail(function (xhr) { showError(errorText(xhr, 'organization.costCenter.loadFailed', '原価部門一覧の取得に失敗しました')); });
    }

    function renderCostCenters() {
        var orgById = {};
        organizations.forEach(function (item) { orgById[item.id] = item; });
        var rows = costCenters.map(function (item) {
            var org = orgById[item.organizationId];
            var action = '<button class="btn btn-sm btn-outline-info me-1" onclick="editCostCenter(' + item.id + ')"><i class="bi bi-pencil"></i></button>'
                + '<button class="btn btn-sm btn-outline-danger" onclick="deleteCostCenter(' + item.id + ')"><i class="bi bi-trash"></i></button>';
            return '<tr><td>' + escapeHtml(item.code) + '</td><td>' + escapeHtml(item.name) + '</td><td>'
                + escapeHtml(org ? org.name : (item.organizationId || '—')) + '</td><td>' + legalEntityCell(item.legalEntityId)
                + '</td><td>' + escapeHtml(organizationStatusLabel(item.status))
                + '</td><td class="text-end">' + action + '</td></tr>';
        }).join('');
        $('#costCenterTableBody').html(rows || '<tr><td colspan="6" class="text-center text-muted">—</td></tr>');
    }

    function openCostCenterModal() {
        costCenterStatus = '有効';
        $('#costCenterId').val(''); $('#costCenterVersion').val('0');
        $('#costCenterCode').val(''); $('#costCenterName').val('');
        $('#costCenterOrganization').html(organizationOptionHtml('', false));
        $('#costCenterValidFrom').val(localDateString());
        $('#costCenterLegalEntity').val(defaultLegalEntity($('#costCenterOrganization').val()));
        bootstrap.Modal.getOrCreateInstance(document.getElementById('costCenterModal')).show();
    }

    function editCostCenter(id) {
        var item = costCenters.find(function (entry) { return entry.id === id; });
        if (!item) return;
        openCostCenterModal();
        costCenterStatus = item.status || '有効';
        $('#costCenterId').val(item.id); $('#costCenterVersion').val(item.version == null ? 0 : item.version);
        $('#costCenterCode').val(item.code); $('#costCenterName').val(item.name);
        $('#costCenterOrganization').html(organizationOptionHtml(item.organizationId || '', false));
        $('#costCenterValidFrom').val(item.validFrom);
        $('#costCenterLegalEntity').val(item.legalEntityId == null ? '' : item.legalEntityId);
    }

    function saveCostCenter() {
        var id = $('#costCenterId').val();
        var legalEntityId = legalEntityOrError('#costCenterLegalEntity');
        if (legalEntityId === undefined) { return; }
        var payload = {
            legalEntityId: legalEntityId,
            code: $('#costCenterCode').val(),
            name: $('#costCenterName').val(),
            organizationId: Number($('#costCenterOrganization').val()),
            validFrom: $('#costCenterValidFrom').val(),
            validTo: null,
            status: costCenterStatus,
            version: Number($('#costCenterVersion').val() || 0)
        };
        if (!requireFields({'#costCenterCode': 'organization.code', '#costCenterName': 'organization.name',
            '#costCenterValidFrom': 'organization.validFrom'})) { return; }
        send(id ? '/api/organizations/cost-centers/' + id : '/api/organizations/cost-centers', id ? 'PUT' : 'POST',
            payload, 'costCenterModal', 'organization.costCenter.loadFailed', '原価部門一覧の取得に失敗しました', loadCostCenters);
    }

    function deleteCostCenter(id) {
        confirmThen(message('organization.deleteConfirm', 'この組織を削除しますか？'), 'common.delete', '削除', function () {
            $.ajax({url: '/api/organizations/cost-centers/' + id, method: 'DELETE'})
                .done(function (res) { if (res.code === 200) { loadCostCenters(); } else { showError(res.message); } })
                .fail(function (xhr) { showError(errorText(xhr, 'organization.costCenter.loadFailed', '原価部門一覧の取得に失敗しました')); });
        });
    }

    // ---------- 共通 ----------

    /** 必須の入力漏れは、認証アプリの確認を求める前に知らせる（#1810）。 */
    function requireFields(fields) {
        var missing = Object.keys(fields).find(function (selector) { return !String($(selector).val() || '').trim(); });
        if (!missing) { return true; }
        showError(SES.i18n.t('validation.required', message(fields[missing], '')));
        return false;
    }

    function send(url, method, payload, modalId, failKey, failFallback, onSuccess) {
        $.ajax({url: url, method: method, contentType: 'application/json', data: JSON.stringify(payload)})
            .done(function (res) {
                if (res.code !== 200) { showError(res.message); return; }
                var modal = bootstrap.Modal.getInstance(document.getElementById(modalId));
                if (modal) { modal.hide(); }
                Toast.success(message('common.saveSuccess', '保存しました'));
                onSuccess();
            })
            .fail(function (xhr) {
                var data = xhr && xhr.responseJSON && xhr.responseJSON.data;
                if (xhr && xhr.status === 409 && data && data.confirmationRequired) {
                    confirmLegalEntity(data, function () {
                        send(url, method, $.extend({}, payload, {confirmed: true}), modalId, failKey, failFallback, onSuccess);
                    });
                    return;
                }
                showError(errorText(xhr, failKey, failFallback));
            });
    }

    /** 法人の番号が混ざる・空のままになる保存。影響を示し、続ける時だけ送り直す（判断はサーバー）。 */
    function confirmLegalEntity(data, callback) {
        var unset = message('organization.legalEntity.unset', '未設定');
        var lines = [SES.i18n.t('organization.legalEntity.mixed.numbers', [(data.currentLegalEntityIds || []).join(', '),
            data.legalEntityId == null ? unset : data.legalEntityId])];
        if (data.legalEntityId == null) {
            lines.push(message('organization.legalEntity.mixed.unsetImpact', '番号の無い組織は、法人ごとの設定の対象になりません'));
        } else {
            lines.push(message('organization.legalEntity.mixed.impact', '組織の法人が2種類以上になると、登録が止まります'));
            lines.push(message('organization.legalEntity.assign.impact.feature', 'データの取込が自動で閉じることがあります'));
        }
        // 番号を揃える操作は管理者だけが持つ。ほかの利用者には依頼を案内する。
        lines.push(legalEntityEditable()
            ? message('organization.legalEntity.mixed.fix', '全ての組織の番号は「全ての組織に法人を割り当てる」で揃えられます')
            : message('organization.legalEntity.mixed.askAdministrator', '番号を決める・揃える時は、管理者に依頼してください'));
        Swal.fire({
            title: message('organization.legalEntity.mixed.title', '法人の番号を確認してください'),
            html: '<div class="text-start">' + lines.map(function (line) { return '<p>' + escapeHtml(line) + '</p>'; }).join('') + '</div>',
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: message('organization.legalEntity.mixed.continue', 'この番号で保存する'),
            cancelButtonText: message('common.cancel', 'キャンセル')
        }).then(function (result) {
            if (result.isConfirmed) { callback(); }
        });
    }

    /**
     * 確認ダイアログ。ボタンは操作に合わせた文言を明示する（#308）。
     * common.js の既定（common.ok / common.btn.cancel）に任せると確定ボタンが
     * 英語の「OK」になるため、削除・解除・続行の文言キーを呼び出し側から渡す。
     */
    function confirmThen(text, confirmKey, confirmFallback, callback) {
        if (!window.Swal) { callback(); return; }
        Swal.fire({
            title: text,
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: message(confirmKey, confirmFallback),
            cancelButtonText: message('common.cancel', 'キャンセル')
        }).then(function (result) {
            if (result.isConfirmed) { callback(); }
        });
    }

    function errorText(xhr, key, fallback) {
        return (xhr && xhr.responseJSON && xhr.responseJSON.message) || message(key, fallback);
    }

    function escapeHtml(value) { return $('<div>').text(value == null ? '' : value).html(); }
    function escapeAttr(value) { return String(value == null ? '' : value).replace(/"/g, '&quot;'); }
    function localDateString() {
        var now = new Date();
        var pad = function (value) { return String(value).padStart(2, '0'); };
        return now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate());
    }
    function showError(text) {
        if (window.Toast && Toast.error) { Toast.error(text || 'Error'); }
        else if (window.Swal) { Swal.fire({icon: 'error', text: text || 'Error'}); }
    }

    window.loadOrganizations = loadOrganizations;
    window.openOrganizationModal = openOrganizationModal;
    window.editOrganization = editOrganization;
    window.saveOrganization = saveOrganization;
    window.toggleOrganizationStatus = toggleOrganizationStatus;
    window.deleteOrganization = deleteOrganization;
    window.openMergeModal = openMergeModal;
    window.mergeOrganization = mergeOrganization;
    window.loadAssignments = loadAssignments;
    window.openAssignmentModal = openAssignmentModal;
    window.saveAssignment = saveAssignment;
    window.releaseAssignment = releaseAssignment;
    window.editAssignment = editAssignment;
    window.deleteAssignmentPeriod = deleteAssignmentPeriod;
    window.openCostCenterModal = openCostCenterModal;
    window.editCostCenter = editCostCenter;
    window.saveCostCenter = saveCostCenter;
    window.deleteCostCenter = deleteCostCenter;
    window.openLegalEntityAssignModal = openLegalEntityAssignModal;
    window.previewLegalEntityAssign = previewLegalEntityAssign;
    window.executeLegalEntityAssign = executeLegalEntityAssign;

    $(function () {
        $('#organizationAsOf').val(localDateString());
        $('#organizationParent').on('change', function () {
            // 子は親と同じ法人にする（違う番号はサーバーが拒否する）。登録の時だけ初期値を合わせる。
            if (!$('#organizationId').val()) { $('#organizationLegalEntity').val(defaultLegalEntity($(this).val())); }
        });
        $('#costCenterOrganization').on('change', function () {
            $('#costCenterLegalEntity').val(defaultLegalEntity($(this).val()));
        });
        $('#assignLegalEntityId').on('input change', function () {
            // 番号を変えたら件数を確認し直すまで割り当てられない。
            legalEntityPreview = null;
            $('#legalEntityAssignExecute').prop('disabled', true);
        });
        loadOrganizations();
        loadUsers();
    });
}(window, jQuery));
