package com.ses.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ENT-UI-B・ENT-UI-C: 企業の管理者の画面の JS を、実物の module を Node.js で読み込んで確かめる（DOM・jQuery・bootstrap・SweetAlert2 は最小の替身。
 * 通信は {@code requests} に溜め、試験が順番を選んで応答する）。
 */
class EnterpriseAdminScreensJsTest {

    private static final Path MODULES = Path.of("src/main/resources/static/js/modules");

    @TempDir
    Path temp;

    /** P2-5: 無効の組織・原価部門を編集しても、状態を有効に戻さない。 */
    @Test
    void 組織と原価部門の更新は元の状態を送る() throws Exception {
        run("organization.js", """
                // 基線既存の陳腐化（PR #663 本次起因ではない）: editOrganization は基準日の一覧の値で現在状態を
                // 巻き戻さないよう、現在値（GET /api/organizations/{id}）と現在の一覧を取り直してから開く。
                // 一覧（基準日）では有効でも現在は無効な組織で、現在値の状態・版を送ることを確かめる。
                const current = [
                    {id: 1, code: 'A', name: 'A', type: '部', status: '無効', legalEntityId: 1, validFrom: '2026-01-01', version: 3},
                    {id: 2, code: 'B', name: 'B', type: '部', status: '有効', legalEntityId: 1, validFrom: '2026-01-01', version: 0}];
                respond(find('GET', '/api/organizations'),
                    current.map(item => Object.assign({}, item, {status: '有効'})));
                respond(find('GET', '/api/organizations/cost-centers'), [
                    {id: 9, code: 'C', name: 'C', organizationId: 2, status: '無効', legalEntityId: 1, validFrom: '2026-01-01',
                     validTo: '2026-12-31', version: 1}]);
                window.editOrganization(1);
                respond(find('GET', '/api/organizations/1'), current[0]);
                respond(find('GET', '/api/organizations'), current);
                window.saveOrganization();
                const updated = payload(find('PUT', '/api/organizations/1'));
                assert.strictEqual(updated.status, '無効', 'organization status');
                assert.strictEqual(updated.version, 3, 'current version');
                window.editOrganization(2);
                respond(find('GET', '/api/organizations/2'), current[1]);
                respond(find('GET', '/api/organizations'), current);
                window.saveOrganization();
                assert.strictEqual(payload(find('PUT', '/api/organizations/2')).status, '有効');
                window.editCostCenter(9);
                window.saveCostCenter();
                const center = payload(find('PUT', '/api/organizations/cost-centers/9'));
                assert.strictEqual(center.status, '無効', 'cost center status');
                window.openOrganizationModal();
                fillRequired();
                window.saveOrganization();
                assert.strictEqual(payload(find('POST', '/api/organizations')).status, '有効', 'new organization');
                """);
    }

    /** #1810: 必須の入力漏れは、確認コードを求める要求を送る前に知らせる。 */
    @Test
    void 組織の必須の入力漏れは送る前に知らせる() throws Exception {
        run("organization.js", """
                respond(find('GET', '/api/organizations'), [
                    {id: 1, code: 'A', name: 'A', type: '部', status: '有効', legalEntityId: 1, validFrom: '2026-01-01', version: 0}]);
                window.openOrganizationModal();
                window.saveOrganization();
                assert.strictEqual(requests.some(r => r.options.method === 'POST'), false, 'nothing is sent');
                assert.strictEqual(toasts.length, 1, 'the reason is shown');
                """);
    }

    /** #304: 無効な組織も一覧に残して「有効化」を出し、候補（親など）からは外す。 */
    @Test
    void 無効な組織は一覧に残り有効化でき候補からは外れる() throws Exception {
        run("organization.js", """
                const orgList = find('GET', '/api/organizations');
                assert.strictEqual(orgList.options.data.includeInactive, true, 'includeInactive');
                respond(orgList, [
                    {id: 1, code: 'A', name: '有効な組織', type: '部', status: '有効', legalEntityId: 1,
                     validFrom: '2026-01-01', version: 0},
                    {id: 2, code: 'B', name: '無効な組織', type: 'チーム', parentId: 1, status: '無効',
                     legalEntityId: 1, validFrom: '2026-01-01', version: 2}]);
                respond(find('GET', '/api/organizations/cost-centers'), []);
                const table = node('#organizationTableBody').html;
                assert.ok(table.includes('無効な組織'), 'inactive row stays: ' + table);
                assert.ok(table.includes('organization.enable'), 'enable button: ' + table);
                assert.ok(table.includes("toggleOrganizationStatus(2, '有効')"), 'enable action: ' + table);
                const parentOptions = node('#organizationParent').html;
                assert.ok(parentOptions.includes('有効な組織'), 'active parent option');
                assert.ok(!parentOptions.includes('無効な組織'), 'inactive is not a parent option');
                window.toggleOrganizationStatus(2, '有効');
                assert.ok(find('PUT', '/api/organizations/2/status?status=' + encodeURIComponent('有効')
                    + '&version=2'), 'enable request');
                """);
    }

    /** #308: 削除・解除の確認ダイアログのボタンは英語ではなく操作の文言キーになる。 */
    @Test
    void 組織管理の確認ダイアログのボタンは操作の文言になる() throws Exception {
        run("organization.js", """
                respond(find('GET', '/api/organizations'), [
                    {id: 1, code: 'A', name: 'A', type: '部', status: '有効', legalEntityId: 1,
                     validFrom: '2026-01-01', version: 0}]);
                respond(find('GET', '/api/organizations/cost-centers'), [
                    {id: 9, code: 'C', name: 'C', organizationId: 1, status: '有効', legalEntityId: 1,
                     validFrom: '2026-01-01', version: 0}]);
                answer = false;
                window.deleteOrganization(1);
                let dialog = dialogs[dialogs.length - 1];
                assert.strictEqual(dialog.confirmButtonText, 'common.delete', 'delete button');
                assert.strictEqual(dialog.cancelButtonText, 'common.cancel', 'cancel button');
                assert.strictEqual(pending('DELETE', '/api/organizations/1').length, 0, 'cancelled: no delete');

                window.deleteCostCenter(9);
                dialog = dialogs[dialogs.length - 1];
                assert.strictEqual(dialog.confirmButtonText, 'common.delete', 'cost center delete button');
                assert.strictEqual(dialog.cancelButtonText, 'common.cancel', 'cancel button');

                node('#assignmentUser').value = '7';
                window.releaseAssignment(3, 1);
                dialog = dialogs[dialogs.length - 1];
                assert.strictEqual(dialog.confirmButtonText, 'organization.assignment.release', 'release button');
                assert.strictEqual(dialog.cancelButtonText, 'common.cancel', 'cancel button');
                """);
    }

    /** P2-4: server が確認を求めたら、影響の説明を出して、確認した時だけ confirmed を付けて送り直す。 */
    @Test
    void 法人の番号が混ざる保存は影響を示して確認した時だけ送り直す() throws Exception {
        run("organization.js", """
                respond(find('GET', '/api/organizations'), []);
                window.openOrganizationModal();
                fillRequired();
                window.saveOrganization();
                const first = find('POST', '/api/organizations');
                assert.ok(!payload(first).confirmed, 'first without confirmation');
                answer = false;
                reject(first, 409, {code: 409, message: 'x', data: {confirmationRequired: true, legalEntityId: 2,
                    currentLegalEntityIds: [1]}});
                assert.strictEqual(dialogs.length, 1, 'dialog');
                const administrator = JSON.stringify(dialogs[0]);
                for (const key of ['organization.legalEntity.mixed.numbers[1|2]', 'organization.legalEntity.mixed.impact',
                    'organization.legalEntity.mixed.fix']) {
                    assert.ok(administrator.includes(key), 'impact text ' + key + ': ' + administrator);
                }
                assert.ok(!administrator.includes('organization.legalEntity.mixed.askAdministrator'), 'administrator fixes it');
                assert.strictEqual(pending('POST', '/api/organizations').length, 0, 'not resent when cancelled');

                answer = true;
                window.saveOrganization();
                reject(find('POST', '/api/organizations'), 409, {code: 409, message: 'x', data: {confirmationRequired: true,
                    legalEntityId: null, currentLegalEntityIds: [1]}});
                const resent = find('POST', '/api/organizations');
                assert.strictEqual(payload(resent).confirmed, true, 'resent with confirmation');
                // 確認と関係のない 409 は従来どおり文を出すだけ
                reject(resent, 409, {code: 409, message: '版の競合', data: null});
                assert.ok(toasts.includes('error:版の競合'), 'plain conflict');
                assert.strictEqual(dialogs.length, 2, 'no more dialogs');
                """);
    }

    /** ENT-UI-C P3-6: 管理者以外には管理者への依頼を出し、番号の無い登録には「登録が止まる」を出さない。 */
    @Test
    void 法人の番号の確認は役割と保存する番号で文を分ける() throws Exception {
        run("organization.js", """
                node('#organizationPageConfig').attrs['data-legal-entity-editable'] = 'false';
                respond(find('GET', '/api/organizations'), []);
                window.openOrganizationModal();
                fillRequired();
                window.saveOrganization();
                answer = false;
                reject(find('POST', '/api/organizations'), 409, {code: 409, message: 'x', data: {confirmationRequired: true,
                    legalEntityId: null, currentLegalEntityIds: [1]}});
                const text = JSON.stringify(dialogs[0]);
                assert.ok(text.includes('organization.legalEntity.mixed.askAdministrator'), 'ask: ' + text);
                assert.ok(text.includes('organization.legalEntity.mixed.unsetImpact'), 'unset impact');
                for (const key of ['organization.legalEntity.mixed.fix', 'organization.legalEntity.mixed.impact',
                    'organization.legalEntity.assign.impact.feature']) {
                    assert.ok(!text.includes(key), 'not for this user or number: ' + key + ' ' + text);
                }
                """);
    }

    /** P3-8: 月を切り替えても、前の月で変えた日を失わない。 */
    @Test
    void 休日の画面は月を切り替えても変えた日を失わない() throws Exception {
        run("work-calendar.js", """
                openCalendar({id: 5, name: 'x', validFrom: '2027-04-01', validTo: '2028-03-31', version: 0, scopeType: 'COMPANY'},
                    [{date: '2027-04-05', dayType: '通常', scheduledMinutes: 480},
                     {date: '2027-05-06', dayType: '通常', scheduledMinutes: 480}], '2027-04');
                rowsOf('2027-04-05', '所定休日', '', '創立記念日');
                node('#daysMonth').value = '2027-05';
                fire('#daysMonth', 'change');
                rowsOf('2027-05-06', '通常', '480', '');
                fire('#saveWorkCalendarDays', 'click');
                const saved = payload(find('PUT', '/api/work-calendars/5/days'));
                assert.deepStrictEqual(saved.days, [{date: '2027-04-05', dayType: '所定休日', scheduledMinutes: null,
                    dayName: '創立記念日'}]);
                """);
    }

    /** P3-8: 変えた日を保存せずに閉じる時は確認する。 */
    @Test
    void 休日の画面は変えた日を保存せずに閉じる時に確認する() throws Exception {
        run("work-calendar.js", """
                openCalendar({id: 5, name: 'x', validFrom: '2027-04-01', validTo: '2028-03-31', version: 0, scopeType: 'COMPANY'},
                    [{date: '2027-04-05', dayType: '通常', scheduledMinutes: 480}], '2027-04');
                rowsOf('2027-04-05', '通常', '480', '');
                let prevented = 0;
                fire('#workCalendarDaysModal', 'hide.bs.modal', null, {preventDefault: () => { prevented++; }});
                assert.strictEqual(prevented, 0, 'no change: closes');
                rowsOf('2027-04-05', '所定休日', '', '');
                answer = false;
                fire('#workCalendarDaysModal', 'hide.bs.modal', null, {preventDefault: () => { prevented++; }});
                assert.strictEqual(prevented, 1, 'changed: asks');
                assert.ok(JSON.stringify(dialogs[dialogs.length - 1]).includes('workCalendar.days.unsaved'), 'text');
                assert.strictEqual(hidden.length, 0, 'cancelled: stays open');
                // 捨てると答えたら実際に閉じる（閉じる event でもう一度聞かない）
                answer = true;
                fire('#workCalendarDaysModal', 'hide.bs.modal', null, {preventDefault: () => { prevented++; }});
                assert.strictEqual(prevented, 2);
                assert.deepStrictEqual(hidden, ['workCalendarDaysModal'], 'modal is closed');
                const asked = dialogs.length;
                fire('#workCalendarDaysModal', 'hide.bs.modal', null, {preventDefault: () => { prevented++; }});
                assert.strictEqual(prevented, 2, 'the second hide is not prevented');
                assert.strictEqual(dialogs.length, asked, 'asks once');
                """);
    }

    /** ENT-UI-C P3-10: 1回に保存できる日数（400 日）を超える前に止め、保存してから進んでもらう（超えると全て捨てるしかない）。 */
    @Test
    void 休日の画面は一度に保存できる日数を超える前に止める() throws Exception {
        run("work-calendar.js", """
                openCalendar({id: 5, name: 'x', validFrom: '2026-01-01', validTo: '2028-12-31', version: 0, scopeType: 'COMPANY'},
                    [], '2026-01');
                let month = 0;
                let blocked = null;
                for (; month < 24 && blocked === null; month++) {
                    const year = 2026 + Math.floor(month / 12);
                    const number = month % 12 + 1;
                    const prefix = year + '-' + String(number).padStart(2, '0');
                    const days = new Date(year, number, 0).getDate();
                    lists['#workCalendarDaysBody tr[data-date]'] = Array.from({length: days}, (_, index) =>
                        dayRowOf(prefix + '-' + String(index + 1).padStart(2, '0'), '所定休日', '', ''));
                    const next = month + 1;
                    node('#daysMonth').value = (2026 + Math.floor(next / 12)) + '-' + String(next % 12 + 1).padStart(2, '0');
                    fire('#daysMonth', 'change');
                    if (toasts.some(toast => toast.includes('workCalendar.days.tooManyDrafts'))) { blocked = prefix; }
                }
                assert.strictEqual(blocked, '2027-01', 'blocked before the limit can be exceeded: ' + blocked);
                assert.strictEqual(node('#daysMonth').value, blocked, 'stays on the month');
                fire('#saveWorkCalendarDays', 'click');
                const saved = payload(find('PUT', '/api/work-calendars/5/days'));
                assert.ok(saved.days.length <= 400, 'can be saved: ' + saved.days.length);
                assert.strictEqual(saved.days.length, 365 + 31);
                """);
    }

    /** ENT-UI-C P3-10: 日の足りない表を有効に戻した時も、足りない日を知らせる。 */
    @Test
    void 休日の画面は有効に戻した表の足りない日を示す() throws Exception {
        run("work-calendar.js", """
                respond(find('GET', '/api/work-calendars'), {records: [{id: 5, name: 'x', scopeType: 'COMPANY',
                    validFrom: '2027-04-01', validTo: '2028-03-31', status: '無効', version: 0}], total: 1, current: 1});
                fire('#workCalendarTableBody', 'click', {attrs: {'data-id': '5', 'data-action': 'toggle'}});
                respond(find('PUT', '/api/work-calendars/5/status'), {saved: true, missingDays: 3});
                assert.ok(toasts.some(toast => toast.includes('workCalendar.missingDays[3]')), 'missing days: ' + toasts);
                """);
    }

    /** P3-8: 範囲を素早く切り替えても、遅れて届いた前の範囲の候補で上書きしない（法人の番号を要員の ID として送らない）。 */
    @Test
    void 休日の画面は遅れて届いた前の範囲の候補で上書きしない() throws Exception {
        run("work-calendar.js", """
                node('#createScope').value = 'LEGAL_ENTITY';
                fire('#createScope', 'change');
                const legal = find('GET', '/api/autocomplete/legal-entities');
                node('#createScope').value = 'ENGINEER';
                fire('#createScope', 'change');
                const engineers = find('GET', '/api/engineers/options');
                respond(engineers, [{id: 70, name: '要員'}]);
                respond(legal, [{id: 1, name: '法人'}]);
                assert.ok(node('#createScopeTarget').html.includes('value="70"'), 'engineer options stay');
                """);
    }

    /** P3-8: 終わりの日の無い表は、読み込んだ範囲の外の月を開いた時にその月の日を読む（「未登録」と出さない）。 */
    @Test
    void 終わりの日の無い表は読んでいない月を開いた時に読み直す() throws Exception {
        run("work-calendar.js", """
                openCalendar({id: 6, name: 'x', validFrom: '2020-04-01', validTo: null, version: 0, scopeType: 'LEGAL_ENTITY'},
                    [{date: '2020-04-01', dayType: '通常', scheduledMinutes: 480}], '2020-04');
                node('#daysMonth').value = '2035-05';
                fire('#daysMonth', 'change');
                const month = find('GET', '/api/work-calendars/6');
                assert.deepStrictEqual(month.options.data, {from: '2035-05-01', to: '2035-05-31'});
                respond(month, {calendar: {id: 6, name: 'x', validFrom: '2020-04-01', validTo: null, version: 0},
                    days: [{date: '2035-05-01', dayType: '通常', scheduledMinutes: 480}], attendanceDays: 0});
                assert.ok(node('#workCalendarDaysBody').html.includes('data-date="2035-05-01"'), 'rendered');
                assert.ok(!node('#workCalendarDaysBody').html.split('data-date="2035-05-02"')[0].includes('workCalendar.days.missing'),
                    'loaded day is not missing');
                """);
    }

    /** P3-9・P2-1: 期間を延ばした後の足りない日、確認の休暇の件数を出す。 */
    @Test
    void 休日の画面は休暇への影響と足りない日を示す() throws Exception {
        run("work-calendar.js", """
                respond(find('GET', '/api/work-calendars'), {records: [{id: 5, name: 'x', scopeType: 'LEGAL_ENTITY', legalEntityId: 1,
                    validFrom: '2027-04-01', validTo: '2028-03-31', status: '有効', version: 0}], total: 1, current: 1});
                fire('#workCalendarTableBody', 'click', {attrs: {'data-id': '5', 'data-action': 'edit'}});
                fire('#editWorkCalendarSave', 'click');
                answer = false;
                respond(find('PUT', '/api/work-calendars/5'), {saved: false, attendanceDays: 0, pendingLeaves: 2,
                    approvedLeaves: 3, scopeUncovered: true});
                const text = JSON.stringify(dialogs[dialogs.length - 1]);
                assert.ok(text.includes('workCalendar.confirm.leave[2|3]'), 'leave counts: ' + text);
                assert.ok(text.includes('workCalendar.confirm.scopeUncovered'), 'uncovered');
                fire('#editWorkCalendarSave', 'click');
                respond(find('PUT', '/api/work-calendars/5'), {saved: true, missingDays: 10});
                assert.ok(toasts.some(toast => toast.includes('workCalendar.missingDays[10]')), 'missing days: ' + toasts);
                """);
    }

    /** P2-2: 全社の表を編集する時に、同じ期間の法人の表があることを出す（無い時は出さない）。 */
    @Test
    void 休日の画面は全社の表の編集に同じ期間の法人の表があることを示す() throws Exception {
        run("work-calendar.js", """
                const company = {id: 5, name: 'x', scopeType: 'COMPANY', validFrom: '2027-04-01', validTo: '2028-03-31',
                    status: '有効', version: 0, legalEntityCalendars: 2};
                respond(find('GET', '/api/work-calendars'), {records: [company], total: 1, current: 1});
                fire('#workCalendarTableBody', 'click', {attrs: {'data-id': '5', 'data-action': 'edit'}});
                assert.strictEqual(node('#workCalendarEditOverridden').text, 'workCalendar.guide.overridden[2]');
                fire('#workCalendarTableBody', 'click', {attrs: {'data-id': '5', 'data-action': 'days'}});
                respond(find('GET', '/api/work-calendars/5'), {calendar: company, days: [], attendanceDays: 0,
                    legalEntityCalendars: 2});
                assert.strictEqual(node('#workCalendarDaysOverridden').text, 'workCalendar.guide.overridden[2]');
                fire('#workCalendarTableBody', 'click', {attrs: {'data-id': '5', 'data-action': 'days'}});
                respond(find('GET', '/api/work-calendars/5'), {calendar: company, days: [], attendanceDays: 0,
                    legalEntityCalendars: 0});
                assert.strictEqual(node('#workCalendarDaysOverridden').text, '');
                """);
    }

    /** #303: 範囲が法人の表は番号ではなく法人の名前を出す。名前が無ければ番号へ戻す。 */
    @Test
    void 休日の画面は法人の表に法人の名前を出す() throws Exception {
        run("work-calendar.js", """
                respond(find('GET', '/api/work-calendars'), {records: [
                    {id: 5, name: '標準', scopeType: 'LEGAL_ENTITY', legalEntityId: 1, legalEntityName: '本社',
                     validFrom: '2027-04-01', validTo: '2028-03-31', status: '有効', version: 0},
                    {id: 6, name: '名前なし', scopeType: 'LEGAL_ENTITY', legalEntityId: 2,
                     validFrom: '2027-04-01', validTo: '2028-03-31', status: '有効', version: 0}],
                    total: 2, current: 1});
                const html = node('#workCalendarTableBody').html;
                assert.ok(html.includes('本社'), 'legal entity name: ' + html);
                assert.ok(!html.includes('workCalendar.scope.legalEntity 1'), 'not the number: ' + html);
                assert.ok(html.includes('workCalendar.scope.legalEntity 2'), 'falls back to the number: ' + html);
                """);
    }

    /** P3-15: 検査の engine が使えないと分かったら全件の再検査を止め、時間の上限で残った分だけを続けて送る。 */
    @Test
    void 隔離の画面は検査が使えない時に止め残った分を続けて送る() throws Exception {
        run("file-quarantine.js", """
                fire('#rescanAll', 'click');
                respond(find('GET', '/api/file-quarantine/targets'), {ids: [1, 2, 3, 4], remaining: 0});
                const first = find('POST', '/api/file-quarantine/rescan');
                assert.deepStrictEqual(payload(first).ids, [1, 2, 3, 4].slice(0, payload(first).ids.length));
                const sent = payload(first).ids;
                assert.ok(sent.length >= 2, 'chunk');
                respond(first, sent.map((id, index) => ({id: id, outcome: index === 0 ? 'CLEAN' : 'NOT_RUN'})));
                const second = find('POST', '/api/file-quarantine/rescan');
                assert.strictEqual(payload(second).ids[0], 2, 'resumes from the first not run');
                respond(second, payload(second).ids.map((id, index) => ({id: id,
                    outcome: index === 0 ? 'ENGINE_UNAVAILABLE' : 'NOT_RUN'})));
                assert.strictEqual(pending('POST', '/api/file-quarantine/rescan').length, 0, 'stops');
                const result = JSON.stringify(dialogs[dialogs.length - 1]);
                assert.ok(result.includes('fileQuarantine.result.engineUnavailable'), result);
                assert.ok(result.includes('fileQuarantine.progress.text[2|4]'), 'two of four were processed: ' + result);
                """);
    }

    /**
     * ENT-UI-D（ENT-UI-C review の P3-2）: engine が error を答え続ける時は、要求をまたいで5件続いたところで止める。安全・感染の判定が出れば
     * 数え直し、file の側の失敗は数えない。
     */
    @Test
    void 隔離の画面は検査がエラーを答え続ける時に止める() throws Exception {
        run("file-quarantine.js", """
                const url = '/api/file-quarantine/rescan';
                const reply = outcomes => {
                    const request = find('POST', url);
                    assert.deepStrictEqual(payload(request).ids.length, outcomes.length, 'chunk');
                    respond(request, payload(request).ids.map((id, index) => ({id: id, outcome: outcomes[index]})));
                };
                fire('#rescanAll', 'click');
                respond(find('GET', '/api/file-quarantine/targets'), {ids: Array.from({length: 30}, (_, i) => i + 1), remaining: 0});
                reply(['SCAN_ERROR', 'SCAN_ERROR', 'SCAN_ERROR', 'SCAN_ERROR', 'CLEAN']);
                reply(['SCAN_ERROR', 'SCAN_ERROR', 'SCAN_ERROR', 'UNAVAILABLE', 'SCAN_ERROR']);
                assert.strictEqual(pending('POST', url).length, 1, 'four in a row: continues');
                reply(['SCAN_ERROR', 'NOT_RUN', 'NOT_RUN', 'NOT_RUN', 'NOT_RUN']);
                assert.strictEqual(pending('POST', url).length, 0, 'five in a row: stops');
                const result = JSON.stringify(dialogs[dialogs.length - 1]);
                assert.ok(result.includes('fileQuarantine.result.engineUnavailable'), result);
                assert.ok(result.includes('fileQuarantine.outcome.scanError: 9'), result);
                assert.ok(result.includes('fileQuarantine.progress.text[11|30]'), result);
                """);
    }

    /** 画面と server が止める件数は同じ（server は1回の要求の中、画面は要求をまたいで数える）。 */
    @Test
    void 検査のエラーで止める件数は画面とserverで同じ() throws Exception {
        String script = Files.readString(MODULES.resolve("file-quarantine.js"), StandardCharsets.UTF_8);
        String service = Files.readString(Path.of("src/main/java/com/ses/service/FileQuarantineService.java"), StandardCharsets.UTF_8);
        assertTrue(script.contains("MAX_CONSECUTIVE_SCAN_ERRORS = 5;"), "画面");
        assertTrue(service.contains("int MAX_CONSECUTIVE_SCAN_ERRORS = 5;"), "server");
    }

    /**
     * ENT-UI-D（ENT-UI-C review の P3-3）: 確認を求める 409 では、共通の処理（common.js の ajaxSetup）の赤い toast を出さない（確認の dialog
     * だけを出す）。確認と関係のない 409 は従来どおり出す。
     */
    @Test
    void 確認を求める応答では赤いtoastを出さない() throws Exception {
        run("organization.js", """
                respond(find('GET', '/api/organizations'), []);
                window.openOrganizationModal();
                fillRequired();
                window.saveOrganization();
                answer = false;
                reject(find('POST', '/api/organizations'), 409, {code: 409, message: '確認してください', data: {
                    confirmationRequired: true, legalEntityId: 2, currentLegalEntityIds: [1]}});
                assert.strictEqual(dialogs.length, 1, 'dialog');
                assert.deepStrictEqual(toasts, [], 'no red toast before the confirmation');
                window.saveOrganization();
                reject(find('POST', '/api/organizations'), 409, {code: 409, message: '版の競合', data: null});
                // 確認と関係のない失敗は、画面側が通知済みなら共通の処理は重ねない（#177で1つだけ）
                assert.deepStrictEqual(toasts, ['error:版の競合'], 'plain conflict');
                toasts.length = 0;
                window.saveOrganization();
                reject(find('POST', '/api/organizations'), 400, {code: 400, message: '入力の誤り',
                    data: {confirmationRequired: true}});
                assert.deepStrictEqual(toasts, ['error:入力の誤り'], 'only a conflict asks for confirmation');
                """);
    }

    /** P3-1: 数えられない理由が分かっている時は「0 名」ではなく理由を出す。 */
    @Test
    void 割当ての画面は人数を数えられない理由を示す() throws Exception {
        run("user-permission-groups.js", """
                fire('#permission-groups-tab', 'shown.bs.tab');
                respond(find('GET', '/api/permission-groups/privacy-administrators'),
                    {available: true, verifiable: true, count: 0, required: 2, satisfied: false, reason: 'IDP_UNREGISTERED'});
                assert.strictEqual(node('#privacyAdministratorCount').text, 'permissionGroup.privacy.idpUnregistered');
                """);
    }

    private void run(String module, String scenario) throws IOException, InterruptedException {
        boolean nodeAvailable = false;
        try {
            Process check = new ProcessBuilder("node", "-v").start();
            nodeAvailable = check.waitFor(5, TimeUnit.SECONDS) && check.exitValue() == 0;
        } catch (IOException ignored) {
            // Node.js が無い環境
        }
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(nodeAvailable, "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable, "Node.js が利用できないため skip します");
        }
        Path script = temp.resolve("scenario.js");
        Files.writeString(script, HARNESS + "\n" + scenario, StandardCharsets.UTF_8);
        Path output = temp.resolve("output.txt");
        Process process = new ProcessBuilder("node", script.toString(),
                MODULES.resolve(module).toAbsolutePath().toString(),
                MODULES.resolveSibling("common.js").toAbsolutePath().toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Node.js が終わりません");
        assertEquals(0, process.exitValue(), () -> read(output));
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return e.toString();
        }
    }

    private static final String HARNESS = """
            const assert = require('assert');
            const nodes = {};
            const lists = {'#workCalendarDaysBody tr[data-date]': []};
            const requests = [];
            const dialogs = [];
            const toasts = [];
            let answer = true;
            function makeNode() {
                return {__node: true, value: '', text: '', html: '', attrs: {}, props: {}, handlers: [], children: {}};
            }
            function node(selector) { return nodes[selector] || (nodes[selector] = makeNode()); }
            function list(items) {
                const api = {
                    length: items.length,
                    map: fn => ({get: () => items.map((item, index) => fn.call(item, index, item)).filter(v => v != null)}),
                    each: fn => { items.forEach((item, index) => fn.call(item, index, item)); return api; },
                    prop: (key, value) => { items.forEach(item => { item.props[key] = value; }); return api; },
                    filter: fn => list(items.filter((item, index) => fn.call(item, index, item))),
                    find: () => list([])
                };
                return api;
            }
            function wrap(n) {
                const api = {
                    0: n, length: 1,
                    val: function (v) { if (!arguments.length) return n.value; n.value = v == null ? '' : String(v); return api; },
                    text: function (v) { if (!arguments.length) return n.text; n.text = v == null ? '' : String(v); return api; },
                    html: function (v) { if (!arguments.length) return n.html || n.text; n.html = String(v); return api; },
                    attr: function (k, v) { if (arguments.length === 1) return n.attrs[k]; n.attrs[k] = v; return api; },
                    prop: function (k, v) { if (arguments.length === 1) return n.props[k]; n.props[k] = v; return api; },
                    is: () => !!n.props.checked,
                    on: function (event, selector, fn) {
                        n.handlers.push({event: event, fn: typeof selector === 'function' ? selector : fn});
                        return api;
                    },
                    find: s => lists[s] ? list(lists[s]) : (n.children[s] ? wrap(n.children[s]) : list([])),
                    closest: () => api,
                    empty: () => { n.html = ''; n.text = ''; return api; },
                    toggleClass: () => api, addClass: () => api, removeClass: () => api, css: () => api,
                    append: () => api,
                    map: fn => list([n]).map(fn),
                    each: fn => { fn.call(n, 0, n); return api; }
                };
                return api;
            }
            function $(arg) {
                if (typeof arg === 'function') { arg(); return; }
                if (arg && arg.__node) return wrap(arg);
                if (typeof arg === 'object') return wrap(node('document'));
                if (arg.startsWith('<')) return wrap(makeNode());
                return lists[arg] ? list(lists[arg]) : wrap(node(arg));
            }
            $.ajax = options => {
                const request = {options: options, done: [], fail: [], always: [], settled: false};
                requests.push(request);
                const chain = {
                    done: fn => { request.done.push(fn); return chain; },
                    fail: fn => { request.fail.push(fn); return chain; },
                    always: fn => { request.always.push(fn); return chain; }
                };
                return chain;
            };
            $.get = (url, data) => $.ajax({url: url, data: data, method: 'GET'});
            let ajaxDefaults = {};
            $.ajaxSetup = options => { ajaxDefaults = options; };
            /** 実物の common.js の ajaxSetup の complete（jQuery は fail の後に、要求の設定を this にして呼ぶ）。 */
            function complete(request, status, json) {
                const xhr = {status: status, responseJSON: json, responseText: JSON.stringify(json || {}),
                    getResponseHeader: name => name === 'Content-Type' ? 'application/json' : null};
                ajaxDefaults.complete.call(request.options, xhr, status < 400 ? 'success' : 'error');
            }
            $.extend = (...parts) => Object.assign(...parts);
            function pending(method, url) {
                return requests.filter(r => !r.settled && (r.options.method || 'GET') === method && r.options.url === url);
            }
            function find(method, url) {
                const found = pending(method, url);
                assert.ok(found.length > 0, 'request expected: ' + method + ' ' + url + ' / ' + requests.filter(r => !r.settled)
                    .map(r => (r.options.method || 'GET') + ' ' + r.options.url).join(', '));
                return found[found.length - 1];
            }
            function payload(request) { return JSON.parse(request.options.data); }
            function respond(request, data) {
                request.settled = true;
                request.done.forEach(fn => fn({code: 200, data: data}));
                request.always.forEach(fn => fn());
                complete(request, 200, {code: 200, data: data});
            }
            function reject(request, status, json) {
                request.settled = true;
                request.fail.forEach(fn => fn({status: status, responseJSON: json}));
                request.always.forEach(fn => fn());
                complete(request, status, json);
            }
            function fire(selector, event, target, argument) {
                const handlers = node(selector).handlers.filter(handler => handler.event === event);
                assert.ok(handlers.length > 0, 'handler expected: ' + selector + ' ' + event);
                const self = target ? Object.assign(makeNode(), target) : node(selector);
                handlers.forEach(handler => handler.fn.call(self, argument || {preventDefault: () => {}}));
            }
            global.window = global;
            global.document = {getElementById: id => ({id: id}), querySelector: () => null, addEventListener: () => {}};
            global.jQuery = $;
            global.$ = $;
            const hidden = [];
            const modal = element => ({show: () => {}, hide: () => { hidden.push(element && element.id); }});
            global.bootstrap = {Modal: {getOrCreateInstance: modal, getInstance: modal}};
            global.Swal = {fire: options => {
                dialogs.push(options);
                return {then: fn => { fn({isConfirmed: answer}); return {then: () => {}}; }};
            }};
            global.Toast = {};
            ['success', 'error', 'warning', 'info'].forEach(kind => {
                global.Toast[kind] = text => {
                    // 実物の common.js の SES.toast._show は時刻と文言の両方を記録し、ajaxSetup の complete は
                    // 「直前に画面側が出した文言と一致する」ときだけ重ねない（#177・#247）。文言を記録しない替身では
                    // 実UIでは1つの通常409の toast が2つに見えた（基線既存の harness 差。製品側は抑止済み）。
                    // 同一文言の再表示抑止そのものは替身に入れない（complete 側の抑止が壊れても隠れないように）。
                    if (kind === 'error') {
                        global.Toast._lastErrorAt = Date.now();
                        global.Toast._lastErrorMessage = text;
                    }
                    toasts.push(kind + ':' + text);
                };
            });
            global.SES = {
                i18n: {t: (key, args) => Array.isArray(args) ? key + '[' + args.join('|') + ']' : key, e: (group, value) => value},
                escapeHtml: value => String(value == null ? '' : value),
                pagination: {render: () => {}},
                autocomplete: {attach: () => {}},
                toast: global.Toast
            };
            node('#workCalendarConfig').attrs['data-editable'] = 'true';
            node('#organizationPageConfig').attrs['data-legal-entity-editable'] = 'true';
            function openCalendar(calendar, days, month) {
                respond(find('GET', '/api/work-calendars'), {records: [calendar], total: 1, current: 1});
                fire('#workCalendarTableBody', 'click', {attrs: {'data-id': String(calendar.id), 'data-action': 'days'}});
                respond(find('GET', '/api/work-calendars/' + calendar.id), {calendar: calendar, days: days, attendanceDays: 0});
                node('#daysMonth').value = month;
                if (node('#daysMonth').handlers.length) { fire('#daysMonth', 'change'); }
                requests.filter(r => !r.settled).forEach(r => { r.settled = true; });
            }
            function dayRowOf(date, type, minutes, name) {
                const row = makeNode();
                row.attrs['data-date'] = date;
                row.children['.day-type'] = Object.assign(makeNode(), {value: type});
                row.children['.day-minutes'] = Object.assign(makeNode(), {value: minutes});
                row.children['.day-name'] = Object.assign(makeNode(), {value: name});
                return row;
            }
            function rowsOf(date, type, minutes, name) {
                lists['#workCalendarDaysBody tr[data-date]'] = [dayRowOf(date, type, minutes, name)];
            }
            const common = require('fs').readFileSync(process.argv[3], 'utf8').replace(/\\r\\n/g, '\\n');
            const setup = common.match(/\\n    \\$\\.ajaxSetup\\(\\{\\n[\\s\\S]*?\\n    \\}\\);\\n/);
            assert.ok(setup, 'ajaxSetup of common.js');
            // 必須の入力（#1810）。空のままの保存は送信されない。
            global.fillRequired = () => { node('#organizationCode').value = 'X'; node('#organizationName').value = '架空';
                node('#organizationValidFrom').value = '2026-01-01'; };
            eval(setup[0]);
            assert.strictEqual(typeof ajaxDefaults.complete, 'function', 'complete of ajaxSetup');
            eval(require('fs').readFileSync(process.argv[2], 'utf8'));
            """;
}
