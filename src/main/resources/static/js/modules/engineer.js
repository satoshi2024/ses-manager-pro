// 駅名 -> 紐づく pref（「都道府県 路線」形式）の一覧。同名駅が複数路線に存在するため配列で保持する。
window.stationIndex = {};

// 候補者管理からの「エンジニアとして登録」導線で渡される変換元候補者ID
// (保存完了後にPUT /api/candidates/{id}/converted-engineerで紐付けるために保持する)
let prefillCandidateId = null;

const ENGINEER_STATUS_VALUES = ['稼動中', 'Bench', '提案中', '退場予定'];

/** 旧bookmarkの「待機」だけをDB正規値へ寄せ、未知値はfilterへ適用しない。 */
function normalizeEngineerListStatus(status) {
    if (status === '待機') return 'Bench';
    return ENGINEER_STATUS_VALUES.includes(status) ? status : '';
}

/** Dashboard導線・bookmarkのstatusを初回API取得より先にselectへ反映する。 */
function applyEngineerListQueryFilters() {
    const params = new URLSearchParams(window.location.search);
    const status = normalizeEngineerListStatus(params.get('status'));
    // f.status（#1238の復元）がある場合はそちらを優先し、素statusで上書きしない
    if (status && !params.has('f.status')) {
        $('#searchStatus').val(status);
    }
}

/**
 * 所属組織・原価部門セレクトで保持すべき現在値（#268）。
 * 選択肢APIは有効なマスタしか返さないため、無効化・期間終了・スコープ外の現在値は
 * 選択肢に存在しない。そのまま .val() しても未選択になり、ALWAYS更新で保存時に
 * NULLへ消えてしまう。現在値をここに保持し、選択肢に無ければ「(現在の値: #ID)」の
 * optionを補って選択状態にすることで、触らなければ原値のまま保存される。
 * 選択肢の非同期読込が編集表示より後に完了しても、読込後に再適用して値を失わない。
 */
const engineerMasterSelectValues = {
    '#eng-organizationId': null,
    '#eng-costCenterId': null
};

/** 保持中の現在値をセレクトへ反映する（選択肢に無ければ現在値optionを補う）。 */
function applyEngineerMasterSelectValue(selector) {
    const value = engineerMasterSelectValues[selector];
    const select = $(selector);
    select.find('option[data-current-value="true"]').remove();
    if (value == null || value === '') {
        select.val('');
        return;
    }
    const exists = select.find('option').filter(function() {
        return String(this.value) === String(value);
    }).length > 0;
    if (!exists) {
        select.append($('<option>')
            .attr('data-current-value', 'true')
            .val(value)
            .text(SES.i18n.t('engineer.currentValueOption', [value])));
    }
    select.val(value);
}

/** 編集表示時に現在値を保持してセレクトへ反映する。 */
function setEngineerMasterSelectValue(selector, value) {
    engineerMasterSelectValues[selector] = (value == null || value === '') ? null : value;
    applyEngineerMasterSelectValue(selector);
}

/** 新規登録では前回編集した要員の現在値option・保持値を残さない。 */
function clearEngineerMasterSelectValues() {
    Object.keys(engineerMasterSelectValues).forEach(function(selector) {
        setEngineerMasterSelectValue(selector, null);
    });
}

/**
 * 所属組織・原価部門の選択肢を読み込む。要員の所属組織は部門損益の帰属基準になるため、
 * ID直打ちではなくマスタから選ばせる。組織スコープはAPI側で適用済み。
 * 読込完了時は保持中の現在値を再適用し、編集中の値を選択肢の差し替えで消さない。
 */
function loadEngineerMasterOptions(selector, url) {
    $.get(url).done(function(res) {
        if (res.code !== 200) return;
        $(selector).html('<option value="">—</option>' + (res.data || []).map(function(item) {
            return '<option value="' + item.id + '">' + $('<div>').text(item.code + ' ' + item.name).html() + '</option>';
        }).join(''));
        applyEngineerMasterSelectValue(selector);
    });
}

function loadOrganizationOptions() {
    loadEngineerMasterOptions('#eng-organizationId', '/api/autocomplete/organizations');
    loadEngineerMasterOptions('#eng-costCenterId', '/api/autocomplete/cost-centers');
}

/**
 * 所属BP欄（#984）。雇用形態がBPのときだけ出し、必須にする。
 * すでに所属のある要員では現在の所属を表示するだけにし、変更（開始日の指定）は要員詳細で行う。
 */
let engineerBpAffiliation = null;
// 編集を続けて開いたとき、前の要員向けの応答で上書きしないための世代番号
let engineerBpRequestSeq = 0;

function resetEngineerBpCompany() {
    engineerBpRequestSeq++;
    engineerBpAffiliation = null;
    $('#eng-bpCompanyId').val('').prop('disabled', false);
    $('#eng-bpCompany-hint').addClass('d-none');
    $('#eng-bpCompany-current').text('').addClass('d-none');
}

function toggleEngineerBpCompany() {
    const isBp = $('#eng-employmentType').val() === 'BP';
    $('#eng-bpCompany-group').toggleClass('d-none', !isBp);
    if (isBp && $('#eng-bpCompanyId option').length <= 1) loadEngineerBpCompanyOptions();
}

function loadEngineerBpCompanyOptions() {
    $.get('/api/engineers/bp-company-options').done(function(res) {
        if (res.code !== 200) return;
        const select = $('#eng-bpCompanyId');
        select.find('option:not(:first)').remove();
        (res.data || []).forEach(c => select.append($('<option>').val(c.id).text(c.name)));
        applyEngineerBpAffiliation();
    });
}

/** 現在の所属を選択状態で固定表示する（取引停止などで候補に無い会社も補う）。 */
function applyEngineerBpAffiliation() {
    const current = engineerBpAffiliation;
    if (!current) return;
    const select = $('#eng-bpCompanyId');
    if (select.find('option').filter((_, o) => o.value === String(current.bpCompanyId)).length === 0) {
        select.append($('<option>').val(current.bpCompanyId).text(current.bpCompanyName || '#' + current.bpCompanyId));
    }
    select.val(String(current.bpCompanyId)).prop('disabled', true);
    // 候補の読み込みが遅い・失敗した時も、保存済みの会社名が分かるようにする（#1805）
    $('#eng-bpCompany-current').text(SES.i18n.t('engineer.bpAffiliation.currentLabel',
        [current.bpCompanyName || '#' + current.bpCompanyId])).removeClass('d-none');
    $('#eng-bpCompany-hint').removeClass('d-none');
}

function loadEngineerBpAffiliation(engineerId) {
    resetEngineerBpCompany();
    const seq = engineerBpRequestSeq;
    $.get('/api/engineers/' + engineerId + '/bp-affiliations').done(function(res) {
        if (seq !== engineerBpRequestSeq || res.code !== 200) return;
        engineerBpAffiliation = (res.data || []).find(row => row.current) || null;
        applyEngineerBpAffiliation();
    });
}

$(document).ready(function() {
    $('#eng-employmentType').on('change', toggleEngineerBpCompany);
    loadOrganizationOptions();
    applyEngineerListQueryFilters();
    // Load engineers on page load（URLのページを復元する。#1238）
    loadEngineers(SES.listState.page());

    if (window.SES && window.SES.savedView) {
        SES.savedView.init('engineer_list', function(viewData) {
            try {
                const filters = viewData.filter || {};
                $('#searchName').val(filters.fullName || '');
                $('#searchStatus').val(filters.status || '');
                $('#searchEmpType').val(filters.employmentType || '');
                $('#searchSkill').val(filters.skillId || '');
                $('#searchSalesUser').val(filters.salesUserId || '');
                $('#searchRiskLevel').val(filters.riskLevel || '');
                $('#searchAccountLink').val(filters.accountLinked || '');
                $('#searchIncludeResigned').val(filters.includeResigned || '');
                loadEngineers(1);
                SES.listState.sync(1);
            } catch(e) { console.error(e); }
        }, function() {
            return {
                filter: {
                    fullName: $('#searchName').val(),
                    status: $('#searchStatus').val(),
                    employmentType: $('#searchEmpType').val(),
                    skillId: $('#searchSkill').val(),
                    salesUserId: $('#searchSalesUser').val(),
                    riskLevel: $('#searchRiskLevel').val(),
                    accountLinked: $('#searchAccountLink').val(),
                    includeResigned: $('#searchIncludeResigned').val()
                },
                pageSize: 10
            };
        });
    }

    // Load station names lazily when the modal is opened
    $('#engineerModal').on('show.bs.modal', function () {
        // 新規/編集で見出しと保存ボタンを切り替える（#269。候補者 #220 と同じ形）
        const isEdit = !!$('#eng-id').val();
        $('#engineerModalTitle').text(SES.i18n.t(isEdit ? 'engineer.edit' : 'engineer.new'));
        $('#engineerSaveLabel').text(SES.i18n.t(isEdit ? 'common.update' : 'common.create'));
        // 新規では前回編集の現在値optionを残さない（#268）
        if (!isEdit) {
            clearEngineerMasterSelectValues();
            resetEngineerBpCompany();
        }
        toggleEngineerBpCompany();
        if (!window.stationsLoaded) {
            loadAllStations();
        }
    });

    // Load skills for search filter
    loadSearchSkills();

    // Load sales users for search filter
    loadSalesUsers();

    // 最寄り駅を入力/選択したら、その駅の路線候補を絞り込む
    $('#eng-nearestStation').on('input change', function() {
        // 候補の選択や欄を離れた時にも change が来る。駅名が変わっていなければ選んだ路線を残す（#1826）
        if (this._sesLinesOf === $(this).val() && $('#eng-railwayLine').val()) {
            applyRailwaySelection();
            return;
        }
        populateRailwayLines($(this).val(), null);
    });
    // 路線（鉄道会社）を選択したら、都道府県と鉄道会社を自動設定する
    $('#eng-railwayLine').on('change', applyRailwaySelection);

    // 所属組織・原価部門を手で変えたら保持値も追随させる（明示的に空へ戻す操作や、
    // 選択肢読込完了後の再適用で手動選択を巻き戻さないため。#268）
    Object.keys(engineerMasterSelectValues).forEach(function(selector) {
        $(selector).on('change', function() {
            engineerMasterSelectValues[selector] = $(selector).val() || null;
        });
    });

    // 候補者「入社」→エンジニア変換連携: 候補者IDだけがクエリで渡され、
    // 氏名・経歴サマリはAPIから取得して補完する（#223。自動保存はしない。要件3.2）。
    applyCandidateConversionPrefill();

    // #320: ヘッダー「要員を登録」から来たら登録モーダルを開く
    // （候補者変換のprefillがあるときはそちらが開くため二重に開かない）
    if (SES.util.consumeNewActionParam()
            && !new URLSearchParams(window.location.search).get('prefillCandidateId')) {
        bootstrap.Modal.getOrCreateInstance(document.getElementById('engineerModal')).show();
    }
});

function applyCandidateConversionPrefill() {
    const params = new URLSearchParams(window.location.search);
    const candidateId = params.get('prefillCandidateId');
    if (!candidateId) return;

    prefillCandidateId = candidateId;
    $.ajax({
        url: '/api/candidates/' + encodeURIComponent(candidateId) + '/convert-to-engineer',
        method: 'POST',
        success: function(res) {
            if (res.code === 200 && res.data) {
                $('#eng-fullName').val(res.data.fullName || '');
                $('#eng-resumeSummary').val(res.data.resumeSummary || '');
                $('#eng-expectedUnitPrice').val(res.data.expectedUnitPrice == null ? '' : Number(res.data.expectedUnitPrice));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('engineerModal')).show();
            } else {
                prefillCandidateId = null;
                Toast.error(res.message || SES.i18n.t('error.getDataFailed'));
            }
        },
        error: function(xhr) {
            prefillCandidateId = null;
            Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.getDataFailed'));
        }
    });
}

function loadSearchSkills() {
    $.ajax({
        url: '/api/skill-tags',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const select = $('#searchSkill');
                select.empty();
                select.append('<option value="">' + SES.i18n.t('common.all') + '</option>');
                // group by category
                const groups = {};
                res.data.forEach(skill => {
                    if (!groups[skill.category]) groups[skill.category] = [];
                    groups[skill.category].push(skill);
                });
                for (const cat in groups) {
                    const optgroup = $('<optgroup>').attr('label', cat);
                    groups[cat].forEach(skill => {
                        optgroup.append($('<option>').val(skill.id).text(skill.skillName));
                    });
                    select.append(optgroup);
                }
            }
        }
    });
}

function loadSalesUsers() {
    $.ajax({
        url: '/api/engineers/sales-user-options',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const select = $('#searchSalesUser');
                select.empty();
                select.append('<option value="">' + SES.i18n.t('common.all') + '</option>');
                res.data.forEach(user => {
                    select.append($('<option>').val(user.id).text(user.realName));
                });
            }
        }
    });
}

function loadAllStations() {
    window.stationsLoaded = true;
    $.ajax({
        url: '/data/station_names.json',
        method: 'GET',
        dataType: 'json',
        success: function(res) {
            if (!res || res.length === 0) return;

            window.stationIndex = {};
            const items = [];
            const indexByName = {};
            res.forEach(item => {
                // 駅名 -> pref のインデックスを構築（重複 pref は除外）
                if (!window.stationIndex[item.name]) window.stationIndex[item.name] = [];
                if (window.stationIndex[item.name].indexOf(item.pref) === -1) {
                    window.stationIndex[item.name].push(item.pref);
                }
                // 候補は駅名の重複を避けて 1 件だけ持つ。同名駅の都道府県は補足表示にまとめる
                const prefecture = splitPref(item.pref).prefecture;
                if (indexByName[item.name] === undefined) {
                    indexByName[item.name] = items.length;
                    items.push({ value: item.name, prefectures: prefecture ? [prefecture] : [] });
                } else {
                    const known = items[indexByName[item.name]].prefectures;
                    if (prefecture && known.indexOf(prefecture) === -1) known.push(prefecture);
                }
            });
            items.forEach(item => {
                // 補足表示は都道府県のみ。路線名を出すと「東」で JR東海道… が並ぶ誤解を招くうえ、
                // 路線は駅を選んだ後の路線セレクトで選ばせる。
                item.label = item.prefectures.slice(0, 2).join('・')
                    + (item.prefectures.length > 2 ? '…' : '');
                delete item.prefectures;
            });

            // 前方一致サジェストを取り付ける（照合対象は駅名のみ。ラベルは表示専用）
            SES.autocomplete.attach(document.getElementById('eng-nearestStation'), { items: items });
        },
        error: function(err) {
            console.error("Failed to load station names", err);
        }
    });
}

// pref（「都道府県 路線」形式）を都道府県と路線に分割する
function splitPref(pref) {
    if (!pref) return { prefecture: '', line: '' };
    const m = String(pref).match(/^(\S+)\s+([\s\S]+)$/);
    if (m) return { prefecture: m[1], line: m[2] };
    return { prefecture: pref, line: '' };
}

// 指定した駅名に紐づく路線を路線セレクトに展開する。
// selectedPref があればそれを初期選択にする（編集時の復元用、「都道府県 路線」形式）。
function populateRailwayLines(stationName, selectedPref) {
    const select = $('#eng-railwayLine');
    // 駅名を変えた時（null）も、新しい駅に同じ路線があれば選択を残す（#1826）
    const previous = selectedPref === null ? select.val() : null;
    const entries = (window.stationIndex && window.stationIndex[stationName]) || [];
    const stationInput = document.getElementById('eng-nearestStation');
    if (stationInput) stationInput._sesLinesOf = stationName;
    select.empty();

    if (entries.length === 0) {
        // JSON に無い駅名。編集時に保存済みの値があれば表示できるようにする。
        if (selectedPref) {
            select.append(`<option value="${SES.escapeHtml(selectedPref)}" selected>${SES.escapeHtml(splitPref(selectedPref).line || selectedPref)}</option>`);
            select.prop('disabled', false);
        } else {
            select.append('<option value="">' + SES.i18n.t('engineer.message.noRailwayInfo') + '</option>');
            select.prop('disabled', true);
        }
        applyRailwaySelection();
        return;
    }

    select.append('<option value="">' + SES.i18n.t('engineer.placeholder.selectRailway') + '</option>');
    entries.forEach(pref => {
        const line = splitPref(pref).line;
        select.append(`<option value="${SES.escapeHtml(pref)}">${SES.escapeHtml(line)}</option>`);
    });

    if (selectedPref) {
        select.val(selectedPref);
        // 候補一覧に無い保存値だった場合は選択肢として補って選択状態にする
        if (!select.val()) {
            select.append(`<option value="${SES.escapeHtml(selectedPref)}" selected>${SES.escapeHtml(splitPref(selectedPref).line || selectedPref)}</option>`);
            select.val(selectedPref);
        }
    } else if (previous && entries.includes(previous)) {
        select.val(previous);
    } else if (entries.length === 1) {
        // 候補が 1 つだけなら自動選択
        select.val(entries[0]);
    }
    select.prop('disabled', false);
    applyRailwaySelection();
}

// 路線セレクトの選択値から、都道府県と鉄道会社（保存用hidden）と表示を更新する
function applyRailwaySelection() {
    const val = $('#eng-railwayLine').val();
    if (!val) {
        $('#eng-prefecture').val('');
        $('#eng-railwayCompany').val('');
        $('#eng-prefecture-text').text('-');
        return;
    }
    const parts = splitPref(val);
    $('#eng-prefecture').val(parts.prefecture);
    $('#eng-railwayCompany').val(parts.line);
    $('#eng-prefecture-text').text(parts.prefecture || '-');
}

function loadEngineers(page = 1) {
    let skillIdsStr = '';
    let selectedSkills = $('#searchSkill').val();
    if (selectedSkills) {
        if (!Array.isArray(selectedSkills)) {
            selectedSkills = [selectedSkills];
        }
        if (selectedSkills.length > 0) {
            skillIdsStr = selectedSkills.join(','); // We can send them as comma separated or multiple parameters depending on Spring Boot setup. Usually Spring MVC binds multiple params nicely if we send them as an array.
        }
    }

    const data = {
        current: page,
        size: 10,
        fullName: $('#searchName').val(),
        status: $('#searchStatus').val(),
        employmentType: $('#searchEmpType').val(),
        salesUserId: $('#searchSalesUser').val(),
        riskLevel: $('#searchRiskLevel').val(),
        accountLinked: $('#searchAccountLink').val(),
        includeResigned: $('#searchIncludeResigned').val(),
        skillIds: selectedSkills // jQuery ajax will format this as skillIds[]=1&skillIds[]=2 or we can set traditional: true
    };

    $.ajax({
        url: '/api/engineers',
        method: 'GET',
        traditional: true, // so it sends skillIds=1&skillIds=2 instead of skillIds[]=1
        data: data,
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderEngineers(res.data.records || res.data); // Handle pagination object if present
                if (res.data.total !== undefined) {
                    renderPagination(res.data, 'loadEngineers');
                }
            } else {
                Toast.error(SES.i18n.t('error.getDataFailed'));
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('error.networkError'));
            }
        }
    });
}

function renderPagination(pageData, loadFuncName) {
    const paginationContainer = $('.card-footer');
    if (pageData.total === 0) {
        paginationContainer.html('<div class="text-muted small ps-2">' + SES.i18n.t('common.page.totalZero') + '</div>');
        return;
    }
    
    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);
    
    let html = `
        <div class="text-muted small ps-2">
            ${SES.i18n.t('common.page.info', [pageData.total, start, end])}
        </div>
        <nav aria-label="Page navigation">
            <ul class="pagination pagination-sm mb-0 pe-2">
    `;
    
    // Prev
    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="javascript:void(0)" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-left"></i></a></li>`;
    }
    
    // Pages (Simplified)
    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link bg-primary border-primary" href="javascript:void(0)">${i}</a></li>`;
        } else if (i <= 3 || i >= pageData.pages - 2 || Math.abs(i - pageData.current) <= 1) {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${i})">${i}</a></li>`;
        } else if (i === 4 && pageData.current > 5) {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light disabled border-0"><span class="bg-transparent border-0 text-muted">...</span></a></li>`;
        } else if (i === pageData.pages - 3 && pageData.current < pageData.pages - 4) {
             html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light disabled border-0"><span class="bg-transparent border-0 text-muted">...</span></a></li>`;
        }
    }
    
    // Next
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)"><i class="bi bi-chevron-right"></i></a></li>`;
    }
    
    html += `</ul></nav>`;
    paginationContainer.html(html);
}

function renderEngineers(records) {
    const tbody = $('#engineer-table-body');
    tbody.empty();
    
    if (!records || records.length === 0) {
        tbody.append('<tr><td colspan="8" class="text-center text-muted py-4">' + SES.i18n.t('common.noData') + '</td></tr>');
        return;
    }
    
    records.forEach(eng => {
        // Build avatar
        const initialRaw = (eng.initialName && eng.initialName.trim()) ? eng.initialName.trim()
            : (eng.fullName ? eng.fullName.charAt(0) : '?');
        const initial = SES.escapeHtml(initialRaw);
        // #1237: 36pxの丸に「I.年.未」のような3つ以上のイニシャルが入ると2行に割れる。
        // 詳細アバター（#914）と同じく折り返さず、文字数で縮小して1行に収める。
        const initialLen = Array.from(initialRaw).length;
        const initialFontSize = initialLen <= 3 ? '' : initialLen === 4 ? '0.8rem'
            : initialLen === 5 ? '0.65rem' : initialLen === 6 ? '0.55rem' : '0.5rem';
        const initialStyle = 'width: 36px; height: 36px; white-space: nowrap;'
            + (initialFontSize ? ' font-size: ' + initialFontSize + ';' : '');
        const kana = SES.escapeHtml(eng.fullNameKana || '');
        
        // Status Badge
        let statusClass = 'status-secondary';
        if (eng.status === '稼動中') statusClass = 'status-success';
        else if (eng.status === '提案中') statusClass = 'status-warning';
        else if (eng.status === '退場予定') statusClass = 'status-danger';
        const statusLabel = eng.status ? SES.i18n.e('engineerStatus', eng.status) : '-';
        const resignedBadge = eng.resignedAt
            ? ' <span class="badge bg-secondary">' + SES.escapeHtml(SES.i18n.t('engineer.resigned.badge', [eng.resignedAt])) + '</span>' : '';
        const onLeaveBadge = eng.onLeave
            ? ' <span class="badge bg-warning text-dark">' + SES.escapeHtml(SES.i18n.t('engineer.onLeave.badge', '休職中')) + '</span>' : '';
        const statusBadge = `<span class="status-badge ${statusClass}">${SES.escapeHtml(statusLabel)}</span>${onLeaveBadge}${resignedBadge}`;

        const priceStr = eng.expectedUnitPrice ? eng.expectedUnitPrice.toLocaleString() + SES.i18n.t('engineer.expectedPrice.currency') : '-';
        const expStr = eng.experienceYears != null ? eng.experienceYears + SES.i18n.t('engineer.experience.unit') : '-';

        const tr = `
            <tr>
                <td class="ps-4 engineer-name-cell">
                    <div class="d-flex align-items-center py-1">
                        <div class="avatar bg-primary text-white rounded-circle me-3 d-flex align-items-center justify-content-center flex-shrink-0" style="${initialStyle}" title="${initial}">${initial}</div>
                        <div>
                            <div class="fw-bold">${SES.escapeHtml(eng.fullName || '-')}</div>
                            <div class="text-muted small">${kana}</div>
                        </div>
                    </div>
                </td>
                <td>${statusBadge}</td>
                <td class="text-nowrap">${SES.escapeHtml(eng.employmentType ? SES.i18n.e('employmentType', eng.employmentType) : '-')}</td>
                <td class="text-end tabular-nums text-nowrap">${expStr}</td>
                <td class="text-end tabular-nums text-nowrap">${priceStr}</td>
                <td class="text-light">${SES.escapeHtml(eng.primarySalesUserName || '-')}</td>
                <td class="text-end tabular-nums">${eng.retentionHighRisk ? '<span class="badge bg-danger text-nowrap">' + SES.i18n.t('engineerFollowup.riskLevel.high') + ' (' + eng.retentionRiskScore + ')</span>' : '<span class="text-muted small">' + (eng.retentionRiskScore != null ? eng.retentionRiskScore : '-') + '</span>'}${retentionRiskReasonsHtml(eng.retentionRiskReasons)}</td>
                <td class="text-end pe-4">
<div class="d-flex flex-wrap justify-content-end align-items-center gap-1"><div class="btn-group btn-group-sm" role="group">
                        <a href="/engineer/detail?id=${eng.id}" class="btn btn-outline-secondary text-light border-secondary"><i class="bi bi-eye"></i></a>
                        <button type="button" class="btn btn-outline-info text-info border-info" onclick="editEngineer(${eng.id})"><i class="bi bi-pencil"></i></button>
                        ${(SES.action?.can('engineer.delete') ?? true) ? `<button type="button" class="btn btn-outline-danger text-danger border-danger" onclick="deleteEngineer(${eng.id}, ${eng.version != null ? eng.version : 1})"><i class="bi bi-trash"></i></button>` : ''}
                    </div>
                </div>
</td>
            </tr>
        `;
        tbody.append(tr);
    });
}

// 定着リスクの加点理由（#1156）。code→文言は i18n、value/points を差し込む。
function retentionRiskReasonText(reason) {
    if (!reason) return '';
    const keys = {
        BENCH: 'engineerFollowup.riskReason.bench',
        SATISFACTION: 'engineerFollowup.riskReason.satisfaction',
        FOLLOWUP_GAP: 'engineerFollowup.riskReason.followupGap'
    };
    const fallbacks = {
        BENCH: '待機{0}日（+{1}）',
        SATISFACTION: '満足度が低い（{0}）（+{1}）',
        FOLLOWUP_GAP: '最後のフォローから{0}日（+{1}）'
    };
    if (!keys[reason.code]) return '';
    return SES.i18n.t(keys[reason.code], [reason.value, reason.points], fallbacks[reason.code]);
}
function retentionRiskReasonsHtml(reasons) {
    const texts = (reasons || []).map(retentionRiskReasonText).filter(Boolean);
    if (!texts.length) return '';
    return '<div class="text-muted small mt-1">' + texts.map(t => SES.escapeHtml(t)).join('<br>') + '</div>';
}

function editEngineer(id) {
    $.ajax({
        url: '/api/engineers/' + id,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const eng = res.data;
                $('#eng-id').val(eng.id);
                $('#eng-version').val(eng.version != null ? eng.version : '');
                $('#eng-fullName').val(eng.fullName);
                $('#eng-fullNameKana').val(eng.fullNameKana);
                // 生年月日・性別・国籍（#1067。派遣の法定帳票の必須項目）
                $('#eng-birthDate').val(eng.birthDate || '');
                $('#eng-gender').val(eng.gender || '');
                $('#eng-nationality').val(eng.nationality || '');
                $('#eng-employmentType').val(eng.employmentType);
                loadEngineerBpAffiliation(eng.id);
                $('#eng-status').val(eng.status);
                $('#eng-experienceYears').val(eng.experienceYears ?? '');
                $('#eng-expectedUnitPrice').val(eng.expectedUnitPrice);
                // 選択肢に無い現在値（無効化・期間終了・スコープ外・未読込）でも
                // 保存でNULLに消えないよう、現在値optionを補って保持する（#268）
                setEngineerMasterSelectValue('#eng-organizationId', eng.organizationId);
                setEngineerMasterSelectValue('#eng-costCenterId', eng.costCenterId);
                $('#eng-resumeSummary').val(eng.resumeSummary || '');
                $('#eng-careerSummary').val(eng.careerSummary || '');
                $('#eng-selfPr').val(eng.selfPr || '');
                $('#eng-remarks').val(eng.remarks || '');
                
                // 最寄り駅・都道府県・鉄道会社を復元
                $('#eng-nearestStation').val(eng.nearestStation || '');
                $('#eng-prefecture').val(eng.prefecture || '');
                $('#eng-railwayCompany').val(eng.railwayCompany || '');
                // 保存済みの「都道府県 路線」を再構築して路線セレクトを初期選択にする
                const selectedPref = eng.prefecture
                    ? (eng.prefecture + (eng.railwayCompany ? ' ' + eng.railwayCompany : ''))
                    : (eng.railwayCompany || '');
                populateRailwayLines(eng.nearestStation || '', selectedPref);
                $('#eng-prefecture-text').text(eng.prefecture || '-');

                // モーダル表示（既存インスタンスを再利用し、二重生成・バックドロップ残りを防ぐ）
                bootstrap.Modal.getOrCreateInstance(document.getElementById('engineerModal')).show();
            } else {
                Toast.error(SES.i18n.t('error.getDataFailed'));
            }
        }
    });
}

const KANA_TO_ROMAJI = {
    'ア':'A', 'イ':'I', 'ウ':'U', 'エ':'E', 'オ':'O',
    'カ':'K', 'キ':'K', 'ク':'K', 'ケ':'K', 'コ':'K',
    'ガ':'G', 'ギ':'G', 'グ':'G', 'ゲ':'G', 'ゴ':'G',
    'サ':'S', 'シ':'S', 'ス':'S', 'セ':'S', 'ソ':'S',
    'ザ':'Z', 'ジ':'Z', 'ズ':'Z', 'ゼ':'Z', 'ゾ':'Z',
    'タ':'T', 'チ':'T', 'ツ':'T', 'テ':'T', 'ト':'T',
    'ダ':'D', 'ヂ':'D', 'ヅ':'D', 'デ':'D', 'ド':'D',
    'ナ':'N', 'ニ':'N', 'ヌ':'N', 'ネ':'N', 'ノ':'N',
    'ハ':'H', 'ヒ':'H', 'フ':'H', 'ヘ':'H', 'ホ':'H',
    'バ':'B', 'ビ':'B', 'ブ':'B', 'ベ':'B', 'ボ':'B',
    'パ':'P', 'ピ':'P', 'プ':'P', 'ペ':'P', 'ポ':'P',
    'マ':'M', 'ミ':'M', 'ム':'M', 'メ':'M', 'モ':'M',
    'ヤ':'Y', 'ユ':'Y', 'ヨ':'Y',
    'ラ':'R', 'リ':'R', 'ル':'R', 'レ':'R', 'ロ':'R',
    'ワ':'W', 'ヲ':'W', 'ン':'N'
};

function extractInitials(fullName, kanaName) {
    let nameToProcess = kanaName || fullName;
    if (!nameToProcess) return '?';
    
    // Convert half-width kana to full-width or deal with it (simplification: assume full-width or Kanji)
    // Split by spaces (half or full width)
    const parts = nameToProcess.trim().split(/[\s　]+/);
    let initials = [];
    
    for (let p of parts) {
        if (p.length > 0) {
            const firstChar = p.charAt(0);
            const romaji = KANA_TO_ROMAJI[firstChar];
            if (romaji) {
                initials.push(romaji);
            } else {
                initials.push(firstChar.toUpperCase()); // Fallback to Kanji or English letter
            }
        }
    }
    
    // initial_name は VARCHAR(10)。語数が多いフリガナでも上限内に収める（#267）
    while (initials.length > 1 && initials.join('.').length > 10) {
        initials.pop();
    }
    return initials.length > 0 ? initials.join('.') : '?';
}

// 整数欄の値を読む。小数（3.5等）は parseInt で黙って切り捨てず、エラーにして保存を止める（#1558）。
// 戻り値: 空欄は null、整数はその値、不正は undefined（呼び出し側で保存を止める）。
function readIntegerField(selector, labelKey) {
    const raw = $(selector).val();
    if (raw === '' || raw == null) return null;
    const value = Number(raw);
    if (!Number.isInteger(value)) {
        Toast.error(SES.i18n.t('validation.integer', [SES.i18n.t(labelKey)]));
        $(selector).focus();
        return undefined;
    }
    return value;
}

function saveEngineer() {
    const fullName = $('#eng-fullName').val();
    if (!fullName) {
        Toast.error(SES.i18n.t('validation.required', [SES.i18n.t('engineer.name')]));
        return;
    }
    
    const id = $('#eng-id').val();
    const isBp = $('#eng-employmentType').val() === 'BP';
    const bpCompanyId = $('#eng-bpCompanyId').val();
    if (isBp && !engineerBpAffiliation && !bpCompanyId) {
        Toast.error(SES.i18n.t('error.engineer.validation.bpCompanyRequired'));
        return;
    }
    const experienceYears = readIntegerField('#eng-experienceYears', 'engineer.experience');
    if (experienceYears === undefined) return;
    const expectedUnitPrice = readIntegerField('#eng-expectedUnitPrice', 'engineer.expectedPrice');
    if (expectedUnitPrice === undefined) return;
    const nearestStation = $('#eng-nearestStation').val() || '';
    const fullNameKana = $('#eng-fullNameKana').val();
    const computedInitial = extractInitials(fullName, fullNameKana);

    const data = {
        fullName: fullName,
        fullNameKana: fullNameKana,
        nationality: $('#eng-nationality').val() || null,
        initialName: computedInitial,
        employmentType: $('#eng-employmentType').val(),
        status: $('#eng-status').val(),
        experienceYears: experienceYears,
        expectedUnitPrice: expectedUnitPrice,
        organizationId: $('#eng-organizationId').val() ? parseInt($('#eng-organizationId').val()) : null,
        costCenterId: $('#eng-costCenterId').val() ? parseInt($('#eng-costCenterId').val()) : null,
        nearestStation: nearestStation,
        prefecture: $('#eng-prefecture').val() || null,
        railwayCompany: $('#eng-railwayCompany').val() || null,
        resumeSummary: $('#eng-resumeSummary').val() || null,
        careerSummary: $('#eng-careerSummary').val() || null,
        selfPr: $('#eng-selfPr').val() || null,
        remarks: $('#eng-remarks').val() || null
    };

    // 生年月日・性別は管理者・HRだけに欄が出る（#1119）。欄が無いロールは送らない
    // （空のnullを送ると既存値が消えるため。サーバ側でも既存値を保持する）。
    if ($('#eng-birthDate').length) {
        data.birthDate = $('#eng-birthDate').val() || null;
        data.gender = $('#eng-gender').val() || null;
    }

    // 所属がすでにある要員では送らない（変更は要員詳細で行う）
    if (isBp && !engineerBpAffiliation) {
        data.bpCompanyId = parseInt(bpCompanyId, 10);
    }

    if (id) {
        data.id = parseInt(id);
        const versionVal = $('#eng-version').val();
        data.version = versionVal !== '' && versionVal != null ? parseInt(versionVal, 10) : null;
    }

    $.ajax({
        url: id ? '/api/engineers/' + id : '/api/engineers',
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(id ? SES.i18n.t('success.update') : SES.i18n.t('success.create'));
                // getInstance は未生成時に null を返し .hide() で例外→モーダルが閉じない不具合になるため getOrCreateInstance を使う
                bootstrap.Modal.getOrCreateInstance(document.getElementById('engineerModal')).hide();

                // 候補者からの変換導線: 新規登録が完了したら、候補者側にconvertedEngineerIdを紐付ける
                if (!id && prefillCandidateId && res.data && res.data.id) {
                    // 非同期コールバックより先にnull化される競合を避けるため、
                    // 候補者IDをローカル変数へ退避してからクリアする（#798）。
                    const targetCandidateId = prefillCandidateId;
                    prefillCandidateId = null;
                    const createdEngineerId = res.data.id;
                    // 候補者の最新versionを再取得してからtenant-aware CASで紐付ける。
                    $.ajax({
                        url: '/api/candidates/' + encodeURIComponent(targetCandidateId),
                        method: 'GET',
                        success: function(candidateResponse) {
                            if (candidateResponse.code !== 200 || !candidateResponse.data) {
                                Toast.error(candidateResponse.message || SES.i18n.t('error.saveFailed'));
                                return;
                            }
                            $.ajax({
                                url: '/api/candidates/' + encodeURIComponent(targetCandidateId) + '/converted-engineer',
                                method: 'PUT',
                                contentType: 'application/json',
                                data: JSON.stringify({ engineerId: createdEngineerId, expectedVersion: candidateResponse.data.version }),
                                success: function(linkResponse) {
                                    if (linkResponse.code !== 200) {
                                        Toast.error(linkResponse.message || SES.i18n.t('error.saveFailed'));
                                    }
                                },
                                error: function(xhr) {
                                    Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.saveFailed'));
                                }
                            });
                        },
                        error: function(xhr) {
                            Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.saveFailed'));
                        }
                    });
                }

                $('#engineer-form')[0].reset();
                $('#eng-id').val('');
                $('#eng-version').val('');
                loadEngineers(1);
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        },
        error: function(err) {
            console.error(err);
            // 入力エラー（400）の項目別文言をそのまま出す（#266）
            Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('error.networkError'));
        }
    });
}



// 現在の検索条件を反映してExcel/CSV出力する。
// 「退社済み」の条件だけは送らない（管理者・人事の出力には常に含まれ、他のロールには含まれない。#1018）。
async function exportEngineers() {
    const selectedSkills = $('#searchSkill').val();
    const params = {
        fullName: $('#searchName').val(),
        status: $('#searchStatus').val(),
        employmentType: $('#searchEmpType').val(),
        salesUserId: $('#searchSalesUser').val(),
        riskLevel: $('#searchRiskLevel').val(),
        accountLinked: $('#searchAccountLink').val(),
        skillIds: selectedSkills
    };
    await SES.download('/api/engineers/export?' + $.param(params, true), '要員一覧.xlsx');
}

async function exportEngineersCsv() {
    const params = {
        fullName: $('#searchName').val(),
        status: $('#searchStatus').val(),
        employmentType: $('#searchEmpType').val(),
        salesUserId: $('#searchSalesUser').val(),
        riskLevel: $('#searchRiskLevel').val(),
        accountLinked: $('#searchAccountLink').val(),
        skillIds: $('#searchSkill').val()
    };
    await SES.download('/api/engineers/export-csv?' + $.param(params, true), '要員一覧.csv');
}

function importEngineersCsv(input) {
    if (!input.files || input.files.length === 0) return;
    // 上限（10MB）超過は送る前に理由と分け方を示す（#1664）
    if (input.files[0].size > 10 * 1024 * 1024) {
        Toast.error(SES.i18n.t('error.import.csvTooLarge'));
        input.value = '';
        return;
    }
    const formData = new FormData();
    formData.append('file', input.files[0]);

    $.ajax({
        url: '/api/engineers/import-csv',
        method: 'POST',
        data: formData,
        processData: false,
        contentType: false,
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderCsvResult(res.data);
            } else {
                Toast.error(res.message || SES.i18n.t('error.importFailed'));
            }
        },
        error: function(xhr) {
            const msg = (xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.importFailed');
            Toast.error(msg || SES.i18n.t('error.importFailed'));
        },
        complete: function() { input.value = ''; }
    });
}

function renderCsvResult(result) {
    $('#csvSuccessCount').text(result.successCount || 0);
    const errors = result.errors || [];
    if (errors.length === 0) {
        $('#csvErrorArea').html('<div class="text-muted small">' + SES.i18n.t('engineer.csv.noError') + '</div>');
    } else {
        let $container = $('<div></div>');
        $container.append($('<div class="text-danger small mb-1"></div>').text(SES.i18n.t('engineer.csv.errorLines')));
        let $ul = $('<ul class="list-group list-group-flush"></ul>');
        errors.forEach(function(e) {
            let $li = $('<li class="list-group-item bg-transparent text-light small border-dark py-1"></li>');
            $li.text(`${e.line} ${SES.i18n.t('engineer.csv.line')}: ${e.message}`);
            $ul.append($li);
        });
        $container.append($ul);
        $('#csvErrorArea').empty().append($container);
    }
    const modal = new bootstrap.Modal(document.getElementById('csvResultModal'));
    modal.show();
}

function deleteEngineer(id, version) {
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle'),
        text: SES.i18n.t('confirm.deleteEngineer'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.delete'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/engineers/' + id,
                method: 'DELETE',
                // 削除APIは楽観ロックの version が必須（#263。顧客削除 #204 と同じ形）
                data: { version: version != null ? version : 1 },
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('success.delete'));
                        loadEngineers();
                    } else {
                        Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                    }
                },
                error: function(err) {
                    console.error(err);
                    Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('error.networkError'));
                }
            });
        }
    });
}

// ---------------------------------------------------------------
// スキルマスタ管理（#1066。要員一覧のモーダルから登録・変更・削除する）
// ---------------------------------------------------------------
let skillTagsCache = [];
let skillTagEditVersion = null;

function skillCategoryLabel(category) {
    const keys = {
        '言語': 'skill.category.language', 'FW': 'skill.category.framework', 'DB': 'skill.category.database',
        'クラウド': 'skill.category.cloud', 'OS': 'skill.category.os', 'ツール': 'skill.category.tool',
        'その他': 'skill.category.other'
    };
    return keys[category] ? SES.i18n.t(keys[category], category) : (category || '');
}

function openSkillTagModal() {
    resetSkillTagForm();
    loadSkillTags();
    bootstrap.Modal.getOrCreateInstance(document.getElementById('skillTagModal')).show();
}

function loadSkillTags() {
    $.ajax({
        url: '/api/skill-tags',
        method: 'GET',
        success: function (res) {
            skillTagsCache = (res.code === 200 && res.data) ? res.data : [];
            const tbody = $('#skill-tag-body').empty();
            if (!skillTagsCache.length) {
                tbody.append('<tr><td colspan="3" class="text-center text-muted py-3">'
                    + SES.escapeHtml(SES.i18n.t('skill.empty', 'スキルが登録されていません')) + '</td></tr>');
                return;
            }
            skillTagsCache.forEach(function (skill) {
                tbody.append('<tr><td>' + SES.escapeHtml(skill.skillName || '') + '</td><td>'
                    + SES.escapeHtml(skillCategoryLabel(skill.category)) + '</td>'
                    + '<td class="text-end text-nowrap">'
                    + '<button type="button" class="btn btn-sm btn-outline-info me-1" onclick="editSkillTag(' + skill.id + ')">'
                    + SES.escapeHtml(SES.i18n.t('common.edit', '編集')) + '</button>'
                    + '<button type="button" class="btn btn-sm btn-outline-danger" onclick="deleteSkillTag(' + skill.id + ')">'
                    + SES.escapeHtml(SES.i18n.t('common.delete', '削除')) + '</button></td></tr>');
            });
        }
    });
}

function resetSkillTagForm() {
    skillTagEditVersion = null;
    $('#skill-tag-id').val('');
    $('#skill-tag-name').val('');
    $('#skill-tag-category').val('言語');
    $('#skillTagSaveLabel').text(SES.i18n.t('common.register', '登録'));
}

function editSkillTag(id) {
    const skill = skillTagsCache.find(function (s) { return s.id === id; });
    if (!skill) return;
    skillTagEditVersion = (skill.version != null ? skill.version : null);
    $('#skill-tag-id').val(skill.id);
    $('#skill-tag-name').val(skill.skillName || '');
    // 選択肢に無い分類（取込で増えた等）でも保存で消えないよう現在値を補う
    const categorySelect = $('#skill-tag-category');
    if (skill.category && !categorySelect.find('option[value="' + skill.category + '"]').length) {
        categorySelect.append($('<option>').val(skill.category).text(skill.category));
    }
    categorySelect.val(skill.category || 'その他');
    $('#skillTagSaveLabel').text(SES.i18n.t('common.update', '更新'));
}

function saveSkillTag() {
    const name = $('#skill-tag-name').val().trim();
    if (!name) {
        Toast.error(SES.i18n.t('skill.nameRequired', 'スキル名を入力してください'));
        return;
    }
    const id = $('#skill-tag-id').val();
    $.ajax({
        url: id ? '/api/skill-tags/' + id : '/api/skill-tags',
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ skillName: name, category: $('#skill-tag-category').val(), version: id ? skillTagEditVersion : null }),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('common.saved', '保存しました'));
                resetSkillTagForm();
                loadSkillTags();
                loadSearchSkills();
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        },
        error: function (err) {
            Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('error.networkError'));
        }
    });
}

function deleteSkillTag(id) {
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle', '削除確認'),
        text: SES.i18n.t('skill.deleteConfirm', 'このスキルを削除しますか？要員・案件に付いているスキルは削除できません。'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.delete', '削除'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(function (result) {
        if (!result.isConfirmed) return;
        $.ajax({
            url: '/api/skill-tags/' + id,
            method: 'DELETE',
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('common.deleted', '削除しました'));
                    resetSkillTagForm();
                    loadSkillTags();
                    loadSearchSkills();
                } else {
                    Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                }
            },
            error: function (err) {
                Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('error.networkError'));
            }
        });
    });
}
