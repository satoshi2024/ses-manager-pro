/**
 * SES Manager Pro - 日付・月・時刻ピッカー（#929）
 *
 * ブラウザ標準の <input type="date|month|time|datetime-local"> のカレンダーは
 * ブラウザ自身の表示言語で描かれ、ページの lang 属性や画面の言語切替
 * （?lang= / Cookie / SES_LANG）には従わない。そのため、画面の言語
 * （window.SES_LANG、ポータルでは <html lang>）に追随する自前のピッカーに
 * 差し替える。入力欄の値は従来どおり ISO 形式
 * （yyyy-MM-dd / yyyy-MM / HH:mm[:ss] / yyyy-MM-ddTHH:mm[:ss]）のまま保持し、
 * 送信値・JS からの読み書きは変えない。ただし日時の画面表示だけは一覧と同じ
 * yyyy-MM-dd HH:mm とし、value の読み書きは T 区切りのままにする（#1461）。
 * 手入力も ISO 形式（区切りは - / 可）で受け付ける。
 * スマホの数字キーパッド（inputmode="numeric"）には : や T が無いため、
 * 区切りなしの連続数字も受ける（date=yyyyMMdd、month=yyyyMM、
 * time=HHmm / Hmm / HHmmss / Hmmss、datetime-local=yyyyMMddHHmm 等）。
 *
 * 手入力の検証は blur だけでなく、change・Enter・フォーム送信・ボタン押下
 * （JS 保存）・SweetAlert2 の確定（input: 'date' や html 内の datetime-local を
 * 含む）のいずれの経路でも、値を読む側より先にキャプチャ段階で正規化・検証する。
 * 特に change は既存ハンドラ（月切替で API を呼ぶ等）へ未正規化・不正のまま
 * 届くと二重・不正な API 呼び出しになるため、document キャプチャで先に
 * 正規化し、不正なら元の change を止め、値が変わるなら正規化後の
 * input/change だけを1回流す。不正値・min/max 範囲外・step 不一致は
 * custom validity と aria-invalid で示し、Enter・送信・Swal 確定は止める。
 */
(function () {
    'use strict';

    var TYPES = ['date', 'month', 'time', 'datetime-local'];
    var SELECTOR = TYPES.map(function (t) { return 'input[type="' + t + '"]'; }).join(',');
    var POPUP_ID = 'ses-date-picker-popup';

    var FALLBACK = {
        ja: { today: '今日', clear: 'クリア', prevMonth: '前の月', nextMonth: '次の月',
              prevYear: '前の年', nextYear: '次の年', open: 'カレンダーを開く',
              hour: '時', minute: '分', second: '秒',
              invalid: '日付・時刻の形式が正しくありません（例: 2026-12-22）',
              outOfRange: '入力できる範囲外の日付・時刻です',
              stepMismatch: '入力できる間隔に合わない日付・時刻です',
              dialogDate: '日付を選択', dialogMonth: '月を選択',
              dialogTime: '時刻を選択', dialogDatetime: '日時を選択' },
        en: { today: 'Today', clear: 'Clear', prevMonth: 'Previous month', nextMonth: 'Next month',
              prevYear: 'Previous year', nextYear: 'Next year', open: 'Open calendar',
              hour: 'Hour', minute: 'Minute', second: 'Second',
              invalid: 'Invalid date/time format (e.g. 2026-12-22)',
              outOfRange: 'Date/time is outside the allowed range',
              stepMismatch: 'Date/time does not match the allowed interval',
              dialogDate: 'Select a date', dialogMonth: 'Select a month',
              dialogTime: 'Select a time', dialogDatetime: 'Select a date and time' },
        ko: { today: '오늘', clear: '지우기', prevMonth: '이전 달', nextMonth: '다음 달',
              prevYear: '이전 해', nextYear: '다음 해', open: '달력 열기',
              hour: '시', minute: '분', second: '초',
              invalid: '날짜/시간 형식이 올바르지 않습니다 (예: 2026-12-22)',
              outOfRange: '입력 가능한 범위를 벗어난 날짜/시간입니다',
              stepMismatch: '입력 가능한 간격과 맞지 않는 날짜/시간입니다',
              dialogDate: '날짜 선택', dialogMonth: '월 선택',
              dialogTime: '시간 선택', dialogDatetime: '날짜/시간 선택' },
        zh: { today: '今天', clear: '清除', prevMonth: '上个月', nextMonth: '下个月',
              prevYear: '上一年', nextYear: '下一年', open: '打开日历',
              hour: '时', minute: '分', second: '秒',
              invalid: '日期/时间格式不正确（例如 2026-12-22）',
              outOfRange: '日期/时间超出可输入范围',
              stepMismatch: '日期/时间不符合可输入间隔',
              dialogDate: '选择日期', dialogMonth: '选择月份',
              dialogTime: '选择时间', dialogDatetime: '选择日期和时间' }
    };

    function lang() {
        return window.SES_LANG || document.documentElement.lang || 'ja';
    }
    /** 形式の誤りの案内。例は欄の種類に合わせる（月の欄に年月日の例を出さない。#1269）。 */
    function invalidMessage(type) {
        var example = { month: '2026-12', time: '09:30' }[type];
        var text = msg('invalid');
        return example ? text.replace('2026-12-22', example) : text;
    }

    function msg(key) {
        var messages = window.SES_MESSAGES || window.PORTAL_MESSAGES || {};
        if (messages['datePicker.' + key]) return messages['datePicker.' + key];
        var prefix = lang().split('-')[0];
        return (FALLBACK[prefix] || FALLBACK.ja)[key] || key;
    }

    function pad(n) { return (n < 10 ? '0' : '') + n; }
    function padYear(y) {
        // 0000・0999 年も 4 桁にそろえる（年をそのまま連結すると桁が崩れる）。
        var abs = String(Math.abs(y));
        while (abs.length < 4) abs = '0' + abs;
        return (y < 0 ? '-' : '') + abs;
    }
    function fmtDate(y, m, d) { return padYear(y) + '-' + pad(m) + '-' + pad(d); }
    function fmtMonth(y, m) { return padYear(y) + '-' + pad(m); }
    function fmtTime(h, min, sec) {
        return pad(h) + ':' + pad(min) + (sec != null ? ':' + pad(sec) : '');
    }

    /** 年 0〜99 を 1900 年代へ写像しない Date 生成（コンストラクタの 0-99 写像回避）。 */
    function makeDate(y, m, d) {
        var dt = new Date(2000, 0, 1, 12, 0, 0, 0);
        dt.setFullYear(y, m - 1, d);
        return dt;
    }

    function validDate(y, m, d) {
        if (m < 1 || m > 12 || d < 1 || d > 31) return false;
        var dt = makeDate(y, m, d);
        return dt.getFullYear() === y && dt.getMonth() === m - 1 && dt.getDate() === d;
    }

    /** 手入力を ISO 形式へ正規化する。正規化できなければ null。空文字は ''。秒は保持する。 */
    function normalize(type, raw) {
        var v = (raw || '').trim();
        if (!v) return '';
        var m;
        if (type === 'date' || type === 'datetime-local') {
            var datePart = v, timePart = null;
            if (type === 'datetime-local') {
                // 区切りなし連続数字（yyyyMMdd + Hmm/HHmm/Hmmss/HHmmss）。
                // 数字キーパッドに T・: が無いスマホ手入力用。
                var compact = v.match(/^(\d{4})(\d{2})(\d{2})(\d{3,6})$/);
                if (compact) {
                    if (!validDate(+compact[1], +compact[2], +compact[3])) return null;
                    var compactTime = normalize('time', compact[4]);
                    return compactTime
                        ? fmtDate(+compact[1], +compact[2], +compact[3]) + 'T' + compactTime
                        : null;
                }
                var split = v.match(/^(\S+)[T ](\S+)$/);
                if (!split) return null;
                datePart = split[1]; timePart = split[2];
            }
            m = datePart.match(/^(\d{4})[-/](\d{1,2})[-/](\d{1,2})$/) || datePart.match(/^(\d{4})(\d{2})(\d{2})$/);
            if (!m || !validDate(+m[1], +m[2], +m[3])) return null;
            var date = fmtDate(+m[1], +m[2], +m[3]);
            if (type === 'date') return date;
            var t = normalize('time', timePart);
            return t ? date + 'T' + t : null;
        }
        if (type === 'month') {
            m = v.match(/^(\d{4})[-/](\d{1,2})$/) || v.match(/^(\d{4})(\d{2})$/);
            if (!m || +m[2] < 1 || +m[2] > 12) return null;
            return fmtMonth(+m[1], +m[2]);
        }
        if (type === 'time') {
            // 区切りあり（HH:mm[:ss]）と、数字キーパッド用の区切りなし
            // （HHmm / Hmm / HHmmss / Hmmss。末尾2桁が分、秒付きは末尾4桁が分秒）。
            // 1〜2桁だけ（時だけ）は未完成として受け付けない。
            m = v.match(/^(\d{1,2}):(\d{2})(?::(\d{2}))?$/)
                || v.match(/^(\d{1,2})(\d{2})(?:(\d{2}))?$/);
            if (!m || +m[1] > 23 || +m[2] > 59 || (m[3] && +m[3] > 59)) return null;
            // 秒が書かれていれば :00 でも落とさない（値が変わってしまうため）。
            return fmtTime(+m[1], +m[2], m[3] ? +m[3] : null);
        }
        return null;
    }

    function parseValue(type, value) {
        var v = normalize(type, value || '');
        if (!v) return null;
        var m;
        if (type === 'month') {
            m = v.match(/^(-?\d{4,})-(\d{2})$/);
            return { year: +m[1], month: +m[2] };
        }
        if (type === 'time') {
            m = v.match(/^(\d{2}):(\d{2})(?::(\d{2}))?$/);
            return { hour: +m[1], minute: +m[2], second: m[3] ? +m[3] : null };
        }
        m = v.match(/^(-?\d{4,})-(\d{2})-(\d{2})(?:T(\d{2}):(\d{2})(?::(\d{2}))?)?$/);
        return { year: +m[1], month: +m[2], day: +m[3],
                 hour: m[4] ? +m[4] : 0, minute: m[5] ? +m[5] : 0,
                 second: m[6] ? +m[6] : null };
    }

    /** 範囲比較用キー。時刻は秒までそろえ、10:00 と 10:00:00 を同値として比べる。 */
    function compareKey(type, value) {
        if (type === 'time') return value.length === 5 ? value + ':00' : value;
        if (type === 'datetime-local') {
            return value.length === 16 ? value + ':00' : value;
        }
        return value;
    }

    /** 1970-01-01 からの日数（Howard Hinnant の days_from_civil）。年 0〜99 でも正しい。 */
    function daysFromCivil(y, m, d) {
        var yy = m <= 2 ? y - 1 : y;
        var era = Math.floor(yy / 400);
        var yoe = yy - era * 400;
        var mp = (m + 9) % 12;
        var doy = Math.floor((153 * mp + 2) / 5) + d - 1;
        var doe = yoe * 365 + Math.floor(yoe / 4) - Math.floor(yoe / 100) + doy;
        return era * 146097 + doe - 719468;
    }

    /** step 計算用の数値化。date=日、month=月、time/datetime-local=秒。 */
    function numericValue(type, value) {
        var p = parseValue(type, value);
        if (!p) return null;
        if (type === 'month') return p.year * 12 + (p.month - 1);
        if (type === 'time') return p.hour * 3600 + p.minute * 60 + (p.second || 0);
        var days = daysFromCivil(p.year, p.month, p.day);
        if (type === 'date') return days;
        return days * 86400 + p.hour * 3600 + p.minute * 60 + (p.second || 0);
    }

    function stepOf(input) {
        var raw = input.getAttribute('step');
        if (raw == null || raw === '' || raw === 'any') return null;
        var step = parseFloat(raw);
        return isFinite(step) && step > 0 ? step : null;
    }

    /**
     * 正規化済み値の min/max・step 検証。問題なければ ''、あればエラー文言。
     * step は属性が明示された場合だけ見る（既定 step 60 秒で既存の秒付き値を
     * 不正にしないため）。分単位・秒単位の step もここでそのまま尊重する。
     */
    function validateValue(input, type, value) {
        if (!value) return '';
        var min = normalize(type, input.getAttribute('min') || '');
        var max = normalize(type, input.getAttribute('max') || '');
        var key = compareKey(type, value);
        if (min && key < compareKey(type, min)) return msg('outOfRange');
        if (max && key > compareKey(type, max)) return msg('outOfRange');
        var step = stepOf(input);
        if (step != null) {
            var base = min ? numericValue(type, min)
                : numericValue(type, { date: '1970-01-01', month: '1970-01',
                                       time: '00:00', 'datetime-local': '1970-01-01T00:00' }[type]);
            var diff = numericValue(type, value) - base;
            var quotient = diff / step;
            if (Math.abs(quotient - Math.round(quotient)) > 1e-9) return msg('stepMismatch');
        }
        return '';
    }

    var popup = null;
    var current = null; // { input, type, viewYear, viewMonth, selected }
    var lastInput = null;
    var suppressOpen = false;
    var applying = 0; // 自分で発火した input イベントで validity を消さないための印（入れ子対応）
    // 自分で発火した change イベントの控え。document キャプチャの change
    // 正規化が自前イベントを再処理して無限ループ・二重配信にならないよう、
    // イベント単位で素通しする（ハンドラ内で別途発火された change は対象外）。
    var firedChangeEvents = typeof WeakSet !== 'undefined' ? new WeakSet() : null;

    var ISO_DATETIME = /^(\d{4,}-\d{2}-\d{2})T(\d{2}:\d{2}(?::\d{2})?)$/;
    var SHOWN_DATETIME = /^(\d{4,}-\d{2}-\d{2}) (\d{2}:\d{2}(?::\d{2})?)$/;

    /**
     * 日時の欄は「2027-01-04 10:00」と見せ、JS からの value は従来の
     * 「2027-01-04T10:00」のまま読み書きできるようにする（#1461）。
     * 保存する側（各画面の JS・unsavedGuard・Swal）を変えずに済むよう、
     * 欄ごとに value の出入口だけを差し替える。打ちかけの値はそのまま返す。
     */
    function showDatetimeWithSpace(input) {
        var proto = window.HTMLInputElement && window.HTMLInputElement.prototype;
        var native = proto && Object.getOwnPropertyDescriptor(proto, 'value');
        if (!native || !native.get || !native.set) return;
        var initial = native.get.call(input);
        Object.defineProperty(input, 'value', {
            configurable: true,
            enumerable: true,
            get: function () {
                return native.get.call(input).replace(SHOWN_DATETIME, '$1T$2');
            },
            set: function (value) {
                native.set.call(input, value == null ? ''
                    : String(value).replace(ISO_DATETIME, '$1 $2'));
            }
        });
        // form.reset() で戻る値も同じ見せ方にする。
        if (input.defaultValue) input.defaultValue = input.defaultValue.replace(ISO_DATETIME, '$1 $2');
        if (initial) input.value = initial;
    }

    /** T で手入力された日時も、確定時に画面の形へそろえる。 */
    function refreshShownValue(input) {
        if (input.dataset.sesPickerType === 'datetime-local' && input.value) input.value = input.value;
    }

    function setValidity(input, error) {
        input.setCustomValidity(error || '');
        if (error) input.setAttribute('aria-invalid', 'true');
        else input.removeAttribute('aria-invalid');
    }

    function fireInputChange(input) {
        applying++;
        try {
            input.dispatchEvent(new Event('input', { bubbles: true }));
            var changeEvent = new Event('change', { bubbles: true });
            if (firedChangeEvents) firedChangeEvents.add(changeEvent);
            input.dispatchEvent(changeEvent);
        } finally {
            applying--;
        }
    }

    /**
     * 入力欄の現在値を正規化し、形式・範囲・step を検証して validity へ反映する。
     * 値が変わり、かつ検証を通った場合だけ input/change を両方発火する
     * （不変なら発火しない。範囲外・step 不一致の値を change で既存
     * ハンドラへ届けると不正な API 呼び出しになるため、その場合は
     * 表示だけ正規化して発火しない）。戻り値は送信・確定してよいか。
     */
    function applyNormalization(input) {
        var type = input.dataset.sesPickerType;
        if (!type) return true;
        var normalized = normalize(type, input.value);
        if (normalized === null) {
            setValidity(input, invalidMessage(type));
            return false;
        }
        var error = validateValue(input, type, normalized);
        var changed = input.value !== normalized;
        if (changed) input.value = normalized;
        else refreshShownValue(input);
        setValidity(input, error);
        if (changed && !error) fireInputChange(input);
        return !error;
    }

    function close() {
        if (popup) popup.remove();
        popup = null;
        // #1233: 入力欄は textbox のままなので aria-expanded は付けられない
        // (aria-allowed-attr)。開閉は aria-haspopup / aria-controls で示す。
        if (current) {
            current.input.removeAttribute('aria-controls');
        }
        if (lastInput) {
            lastInput.removeAttribute('aria-controls');
        }
        current = null;
        document.removeEventListener('mousedown', onOutside, true);
        document.removeEventListener('focusin', onFocusIn, true);
    }

    function onOutside(e) {
        if (popup && !popup.contains(e.target) && current && e.target !== current.input) close();
    }

    /** フォーカスが入力欄とピッカーの外へ移ったら閉じる（#945）。 */
    function onFocusIn(e) {
        if (!popup || !current) return;
        if (e.target === current.input || popup.contains(e.target)) return;
        close();
    }

    function focusPopup() {
        var target = popup && (popup.querySelector('.ses-dp-day[tabindex="0"]')
            || popup.querySelector('.ses-dp-month[tabindex="0"]')
            || popup.querySelector('select'));
        if (target) target.focus();
    }

    function currentInputFocus() {
        // close() 後は current が消えるため、保持した要素へ戻す。
        // focus イベントで再オープンしないよう一度だけ抑止する。
        if (!lastInput) return;
        suppressOpen = true;
        lastInput.focus();
        suppressOpen = false;
    }

    /** ピッカーからの確定。範囲・step 検証をここに集約し、不正なら確定しない。 */
    function commit(value) {
        var input = current.input;
        var error = value ? validateValue(input, current.type, value) : '';
        if (error) {
            setValidity(input, error);
            return false;
        }
        input.value = value;
        setValidity(input, '');
        // 合成イベントは未保存判定（isTrusted）に見えないため、利用者の確定として明示する。
        // モーダルの外では何もしない（common.jsが無い画面でも壊れない）。
        if (window.SES && SES.unsavedGuard && SES.unsavedGuard.markTouched) {
            SES.unsavedGuard.markTouched(input);
        }
        fireInputChange(input);
        return true;
    }

    function candidateValid(type, value) {
        return !validateValue(current.input, type, value);
    }

    function el(tag, className, text) {
        var node = document.createElement(tag);
        if (className) node.className = className;
        if (text != null) node.textContent = text;
        return node;
    }

    function navButton(key, label, text, onClick) {
        var btn = el('button', 'ses-dp-nav', text);
        btn.type = 'button';
        btn.dataset.dpKey = key;
        btn.setAttribute('aria-label', label);
        btn.addEventListener('click', onClick);
        return btn;
    }

    function todayValue() {
        var now = new Date();
        var type = current.type;
        if (type === 'month') return fmtMonth(now.getFullYear(), now.getMonth() + 1);
        var date = fmtDate(now.getFullYear(), now.getMonth() + 1, now.getDate());
        if (type === 'datetime-local') {
            var sel = current.selected || {};
            return date + 'T' + fmtTime(sel.hour || 0, sel.minute || 0,
                                         sel.second != null ? sel.second : null);
        }
        return date;
    }

    function footer(withToday) {
        var foot = el('div', 'ses-dp-footer');
        if (withToday) {
            var today = el('button', 'ses-dp-foot-btn', msg('today'));
            today.type = 'button';
            today.dataset.dpKey = 'today';
            // 今日が min/max・step の範囲外なら押せないようにする。
            today.disabled = !candidateValid(current.type, todayValue());
            today.addEventListener('click', function () {
                if (commit(todayValue())) {
                    close();
                    currentInputFocus();
                }
            });
            foot.appendChild(today);
        }
        var clear = el('button', 'ses-dp-foot-btn', msg('clear'));
        clear.type = 'button';
        clear.dataset.dpKey = 'clear';
        clear.addEventListener('click', function () {
            commit('');
            close();
            currentInputFocus();
        });
        foot.appendChild(clear);
        return foot;
    }

    function weekStart() {
        try {
            var info = new Intl.Locale(lang()).getWeekInfo
                ? new Intl.Locale(lang()).getWeekInfo()
                : new Intl.Locale(lang()).weekInfo;
            if (info && info.firstDay) return info.firstDay % 7; // 1=月 … 7=日 → 0=日
        } catch (e) { /* 古いブラウザは日曜始まり */ }
        return 0;
    }

    function selectedTime() {
        var sel = current.selected || {};
        return { hour: sel.hour || 0, minute: sel.minute || 0,
                 second: sel.second != null ? sel.second : null };
    }

    /** 日セルの候補値。datetime-local は選択中の時刻込みで範囲・step を判定する。 */
    function dayCandidate(dateValue) {
        if (current.type !== 'datetime-local') return dateValue;
        var t = selectedTime();
        return dateValue + 'T' + fmtTime(t.hour, t.minute, t.second);
    }

    function renderCalendar(container) {
        var type = current.type;
        var year = current.viewYear, month = current.viewMonth;
        var head = el('div', 'ses-dp-head');
        head.appendChild(navButton('prev-year', msg('prevYear'), '«', function () { current.viewYear--; render(); }));
        head.appendChild(navButton('prev-month', msg('prevMonth'), '‹', function () {
            current.viewMonth--;
            if (current.viewMonth < 1) { current.viewMonth = 12; current.viewYear--; }
            render();
        }));
        var title = new Intl.DateTimeFormat(lang(), { year: 'numeric', month: 'long' })
            .format(makeDate(year, month, 1));
        head.appendChild(el('span', 'ses-dp-title', title));
        head.appendChild(navButton('next-month', msg('nextMonth'), '›', function () {
            current.viewMonth++;
            if (current.viewMonth > 12) { current.viewMonth = 1; current.viewYear++; }
            render();
        }));
        head.appendChild(navButton('next-year', msg('nextYear'), '»', function () { current.viewYear++; render(); }));
        container.appendChild(head);

        var grid = el('div', 'ses-dp-grid');
        grid.setAttribute('role', 'grid');
        var start = weekStart();
        var weekdayFmt = new Intl.DateTimeFormat(lang(), { weekday: 'short' });
        // 2026-12-20 は日曜日
        for (var i = 0; i < 7; i++) {
            var wd = el('span', 'ses-dp-weekday',
                weekdayFmt.format(new Date(2026, 11, 20 + ((start + i) % 7))));
            grid.appendChild(wd);
        }
        var first = makeDate(year, month, 1);
        var offset = (first.getDay() - start + 7) % 7;
        var now = new Date();
        var sel = current.selected;

        var cells = [];
        for (var cell = 0; cell < 42; cell++) {
            var date = makeDate(year, month, 1 - offset + cell);
            var value = fmtDate(date.getFullYear(), date.getMonth() + 1, date.getDate());
            cells.push({
                date: date,
                value: value,
                other: date.getMonth() !== month - 1,
                today: date.getFullYear() === now.getFullYear() && date.getMonth() === now.getMonth()
                    && date.getDate() === now.getDate(),
                selected: !!(sel && sel.year === date.getFullYear() && sel.month === date.getMonth() + 1
                    && sel.day === date.getDate()),
                disabled: !candidateValid(type, dayCandidate(value))
            });
        }
        // roving tabindex は有効なセル1つだけ（選択日 > 今日 > 表示月の最初の有効日）。
        var roving = null;
        ['selected', 'today'].forEach(function (flag) {
            if (!roving) {
                cells.forEach(function (c) { if (!roving && c[flag] && !c.disabled) roving = c.value; });
            }
        });
        if (!roving) {
            cells.forEach(function (c) { if (!roving && !c.other && !c.disabled) roving = c.value; });
        }
        if (!roving) {
            cells.forEach(function (c) { if (!roving && !c.disabled) roving = c.value; });
        }

        cells.forEach(function (c) {
            var btn = el('button', 'ses-dp-day', String(c.date.getDate()));
            btn.type = 'button';
            btn.dataset.value = c.value;
            btn.dataset.dpKey = 'day-' + c.value;
            if (c.other) btn.classList.add('ses-dp-other');
            if (c.today) btn.classList.add('ses-dp-today');
            if (c.selected) {
                btn.classList.add('ses-dp-selected');
                btn.setAttribute('aria-current', 'date');
            }
            btn.setAttribute('aria-label',
                new Intl.DateTimeFormat(lang(), { dateStyle: 'full' }).format(c.date));
            btn.disabled = c.disabled;
            btn.tabIndex = c.value === roving ? 0 : -1;
            btn.addEventListener('click', function () {
                if (type === 'datetime-local') {
                    var t = selectedTime();
                    current.selected = { year: c.date.getFullYear(), month: c.date.getMonth() + 1,
                        day: c.date.getDate(), hour: t.hour, minute: t.minute, second: t.second };
                    current.viewYear = c.date.getFullYear();
                    current.viewMonth = c.date.getMonth() + 1;
                    render();
                } else if (commit(c.value)) {
                    close();
                    currentInputFocus();
                }
            });
            grid.appendChild(btn);
        });
        grid.addEventListener('keydown', function (e) {
            var delta = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 }[e.key];
            if (!delta) return;
            var active = document.activeElement;
            if (!active || !active.dataset || !active.dataset.value) return;
            e.preventDefault();
            moveDayFocus(active.dataset.value, delta);
        });
        container.appendChild(grid);
    }

    /** 矢印キーで日を移動する。無効日は飛ばし、表示範囲外なら月を跨いで再描画する。 */
    function moveDayFocus(fromValue, delta) {
        var p = parseValue('date', fromValue);
        var stepSign = delta > 0 ? 1 : -1;
        var magnitude = Math.abs(delta);
        for (var i = 0; i < 366; i++) {
            var date = makeDate(p.year, p.month, p.day + delta + stepSign * i * magnitude);
            var value = fmtDate(date.getFullYear(), date.getMonth() + 1, date.getDate());
            if (!candidateValid(current.type, dayCandidate(value))) continue;
            var btn = popup.querySelector('[data-dp-key="day-' + value + '"]');
            if (btn && !btn.disabled) {
                setRoving(popup.querySelectorAll('.ses-dp-day'), btn);
                btn.focus();
                return;
            }
            // グリッドの外（月跨ぎ）: 表示月を移して再描画し、対象日へフォーカスする。
            current.viewYear = date.getFullYear();
            current.viewMonth = date.getMonth() + 1;
            render();
            var next = popup.querySelector('[data-dp-key="day-' + value + '"]');
            if (next) {
                setRoving(popup.querySelectorAll('.ses-dp-day'), next);
                next.focus();
            }
            return;
        }
    }

    /** 指定した日・月へ直接移る。範囲外なら、移る向きの反対側へ1日（1か月）ずつ戻して選べる所を探す。 */
    function jumpFocus(date, back) {
        var isMonth = current.type === 'month';
        for (var i = 0; i < 366; i++) {
            var y = date.getFullYear();
            var m = date.getMonth() + 1;
            var value = isMonth ? fmtMonth(y, m) : fmtDate(y, m, date.getDate());
            if (candidateValid(current.type, isMonth ? value : dayCandidate(value))) {
                current.viewYear = y;
                current.viewMonth = m;
                render();
                var btn = popup.querySelector('[data-dp-key="' + (isMonth ? 'month-' : 'day-') + value + '"]');
                if (btn) {
                    setRoving(popup.querySelectorAll(isMonth ? '.ses-dp-month' : '.ses-dp-day'), btn);
                    btn.focus();
                }
                return;
            }
            date = isMonth ? makeDate(y, m + back, 1) : makeDate(y, m, date.getDate() + back);
        }
    }

    /**
     * カレンダーの中のキー操作（#1588。W3C ARIA APG の Date Picker Dialog に合わせる）。
     * Tab / Shift+Tab は中を回る。Home / End は週の初め / 終わり、PageUp / PageDown は前月 / 翌月、
     * Shift を足すと前年 / 翌年。年月の選択では Home / End は1月 / 12月、PageUp / PageDown は前年 / 翌年。
     */
    function onPopupKeydown(e) {
        if (!popup || !current) return;
        if (e.key === 'Tab') {
            var stops = Array.prototype.filter.call(popup.querySelectorAll('button, select'), function (item) {
                return !item.disabled && item.tabIndex >= 0 && item.getClientRects().length > 0;
            });
            if (!stops.length) return;
            var at = stops.indexOf(document.activeElement);
            e.preventDefault();
            e.stopPropagation();
            stops[(at + (e.shiftKey ? -1 : 1) + stops.length) % stops.length].focus();
            return;
        }
        var active = document.activeElement;
        if (!active || !active.dataset || !active.dataset.value) return;
        if (['Home', 'End', 'PageUp', 'PageDown'].indexOf(e.key) < 0) return;
        e.preventDefault();
        var forward = e.key === 'End' || e.key === 'PageDown';
        var sign = forward ? 1 : -1;
        var target;
        if (current.type === 'month') {
            var pm = parseValue('month', active.dataset.value);
            target = e.key.indexOf('Page') === 0 ? makeDate(pm.year + sign, pm.month, 1)
                : makeDate(pm.year, forward ? 12 : 1, 1);
        } else {
            var p = parseValue('date', active.dataset.value);
            if (e.key.indexOf('Page') === 0) {
                // 31日から翌月へ移る時など、無い日は月末にそろえる。
                var months = sign * (e.shiftKey ? 12 : 1);
                var last = makeDate(p.year, p.month + months + 1, 0).getDate();
                target = makeDate(p.year, p.month + months, Math.min(p.day, last));
            } else {
                var weekday = (makeDate(p.year, p.month, p.day).getDay() - weekStart() + 7) % 7;
                target = makeDate(p.year, p.month, p.day + (forward ? 6 - weekday : -weekday));
            }
        }
        jumpFocus(target, -sign);
    }

    function setRoving(buttons, active) {
        Array.prototype.forEach.call(buttons, function (btn) {
            btn.tabIndex = btn === active ? 0 : -1;
        });
    }

    function renderMonthPicker(container) {
        var head = el('div', 'ses-dp-head');
        head.appendChild(navButton('prev-year', msg('prevYear'), '‹', function () { current.viewYear--; render(); }));
        head.appendChild(el('span', 'ses-dp-title',
            new Intl.DateTimeFormat(lang(), { year: 'numeric' }).format(makeDate(current.viewYear, 1, 1))));
        head.appendChild(navButton('next-year', msg('nextYear'), '›', function () { current.viewYear++; render(); }));
        container.appendChild(head);
        var grid = el('div', 'ses-dp-months');
        var fmt = new Intl.DateTimeFormat(lang(), { month: 'short' });
        var sel = current.selected;
        var now = new Date();
        var cells = [];
        for (var m = 1; m <= 12; m++) {
            var value = fmtMonth(current.viewYear, m);
            cells.push({
                month: m,
                value: value,
                selected: !!(sel && sel.year === current.viewYear && sel.month === m),
                today: current.viewYear === now.getFullYear() && m === now.getMonth() + 1,
                disabled: !candidateValid('month', value)
            });
        }
        var roving = null;
        ['selected', 'today'].forEach(function (flag) {
            if (!roving) {
                cells.forEach(function (c) { if (!roving && c[flag] && !c.disabled) roving = c.value; });
            }
        });
        if (!roving) {
            cells.forEach(function (c) { if (!roving && !c.disabled) roving = c.value; });
        }
        cells.forEach(function (c) {
            var btn = el('button', 'ses-dp-month', fmt.format(makeDate(current.viewYear, c.month, 1)));
            btn.type = 'button';
            btn.dataset.value = c.value;
            btn.dataset.dpKey = 'month-' + c.value;
            if (c.selected) btn.classList.add('ses-dp-selected');
            btn.disabled = c.disabled;
            btn.tabIndex = c.value === roving ? 0 : -1;
            btn.addEventListener('click', function () {
                if (commit(c.value)) {
                    close();
                    currentInputFocus();
                }
            });
            grid.appendChild(btn);
        });
        grid.addEventListener('keydown', function (e) {
            var delta = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -3, ArrowDown: 3 }[e.key];
            if (!delta) return;
            var active = document.activeElement;
            if (!active || !active.dataset || !active.dataset.value) return;
            e.preventDefault();
            var p = parseValue('month', active.dataset.value);
            for (var i = 0; i < 120; i++) {
                var total = p.year * 12 + (p.month - 1) + delta + (delta > 0 ? 1 : -1) * i * Math.abs(delta);
                var y = Math.floor(total / 12);
                var value = fmtMonth(y, total - y * 12 + 1);
                if (!candidateValid('month', value)) continue;
                if (y !== current.viewYear) {
                    current.viewYear = y;
                    render();
                }
                var btn = popup.querySelector('[data-dp-key="month-' + value + '"]');
                if (btn) {
                    setRoving(popup.querySelectorAll('.ses-dp-month'), btn);
                    btn.focus();
                }
                return;
            }
        });
        container.appendChild(grid);
    }

    function optionValues(stepSize, max, selected) {
        var values = [];
        for (var v = 0; v <= max; v += stepSize) values.push(v);
        if (values.indexOf(selected) < 0) {
            values.push(selected);
            values.sort(function (a, b) { return a - b; });
        }
        return values;
    }

    function timeSelects(container) {
        var sel = current.selected || { hour: 0, minute: 0, second: null };
        var wrap = el('div', 'ses-dp-time');
        var step = stepOf(current.input); // 秒単位
        var hourStep = step && step % 3600 === 0 ? step / 3600 : 1;
        var minuteStep = 1;
        if (step && step % 60 === 0 && step / 60 < 60) minuteStep = step / 60;
        else if (step && step >= 3600) minuteStep = 60;
        // 秒セレクトは、既存値に秒がある場合と step が秒単位の場合に出す。
        var showSecond = sel.second != null || (step != null && step % 60 !== 0);
        var secondStep = step && step < 60 ? step : (step && step % 60 !== 0 ? step % 60 : 1);

        function buildSelect(className, key, label, values, selected) {
            var select = el('select', 'form-select form-select-sm ' + className);
            select.dataset.dpKey = key;
            select.setAttribute('aria-label', label);
            values.forEach(function (v) {
                var opt = el('option', null, pad(v));
                opt.value = v;
                if (v === selected) opt.selected = true;
                select.appendChild(opt);
            });
            select.value = String(selected);
            return select;
        }

        var hourSel = buildSelect('ses-dp-hour', 'hour', msg('hour'),
            optionValues(hourStep, 23, sel.hour || 0), sel.hour || 0);
        var minSel = buildSelect('ses-dp-minute', 'minute', msg('minute'),
            optionValues(minuteStep, 59, sel.minute || 0), sel.minute || 0);
        var secSel = null;
        if (showSecond) {
            secSel = buildSelect('ses-dp-second', 'second', msg('second'),
                optionValues(secondStep, 59, sel.second || 0), sel.second || 0);
        }
        wrap.appendChild(hourSel);
        wrap.appendChild(el('span', 'ses-dp-time-sep', ':'));
        wrap.appendChild(minSel);
        if (secSel) {
            wrap.appendChild(el('span', 'ses-dp-time-sep', ':'));
            wrap.appendChild(secSel);
        }
        container.appendChild(wrap);
        return { hourSel: hourSel, minSel: minSel, secSel: secSel };
    }

    function render() {
        if (!popup || !current) return;
        // 再描画でフォーカスを失わないよう、操作中の要素を控えて復元する。
        var active = document.activeElement;
        var activeKey = active && popup.contains(active) && active.dataset
            ? active.dataset.dpKey : null;
        popup.innerHTML = '';
        var type = current.type;
        if (type === 'date' || type === 'datetime-local') renderCalendar(popup);
        if (type === 'month') renderMonthPicker(popup);
        if (type === 'time' || type === 'datetime-local') {
            var selects = timeSelects(popup);
            var foot = footer(false);
            var ok = el('button', 'ses-dp-foot-btn ses-dp-ok',
                (window.SES_MESSAGES || window.PORTAL_MESSAGES || {})['common.ok'] || 'OK');
            ok.type = 'button';
            ok.dataset.dpKey = 'ok';
            var candidate = function () {
                var time = fmtTime(+selects.hourSel.value, +selects.minSel.value,
                                   selects.secSel ? +selects.secSel.value : null);
                if (type === 'time') return time;
                var sel = current.selected;
                var now = new Date();
                var date = sel && sel.year != null ? fmtDate(sel.year, sel.month, sel.day)
                    : fmtDate(now.getFullYear(), now.getMonth() + 1, now.getDate());
                return date + 'T' + time;
            };
            // 時刻変更で日セルの有効・無効（時刻込み判定）と OK 可否を追随させる。
            var refresh = function () {
                var t = { hour: +selects.hourSel.value, minute: +selects.minSel.value,
                          second: selects.secSel ? +selects.secSel.value : null };
                if (!current.selected) current.selected = {};
                current.selected.hour = t.hour;
                current.selected.minute = t.minute;
                current.selected.second = t.second;
                ok.disabled = !candidateValid(type, candidate());
                Array.prototype.forEach.call(popup.querySelectorAll('.ses-dp-day'), function (btn) {
                    btn.disabled = !candidateValid(type, dayCandidate(btn.dataset.value));
                });
                var days = popup.querySelectorAll('.ses-dp-day');
                var rovingBtn = null;
                Array.prototype.forEach.call(days, function (btn) {
                    if (btn.tabIndex === 0 && !btn.disabled) rovingBtn = btn;
                });
                if (!rovingBtn) {
                    Array.prototype.forEach.call(days, function (btn) {
                        if (!rovingBtn && !btn.disabled) rovingBtn = btn;
                    });
                    if (rovingBtn) setRoving(days, rovingBtn);
                }
            };
            [selects.hourSel, selects.minSel, selects.secSel].forEach(function (select) {
                if (select) select.addEventListener('change', refresh);
            });
            ok.disabled = !candidateValid(type, candidate());
            ok.addEventListener('click', function () {
                if (commit(candidate())) {
                    close();
                    currentInputFocus();
                }
            });
            foot.appendChild(ok);
            popup.appendChild(foot);
        } else {
            popup.appendChild(footer(true));
        }
        position();
        if (activeKey) {
            var target = popup.querySelector('[data-dp-key="' + activeKey + '"]');
            if (!target || target.disabled) {
                target = popup.querySelector('.ses-dp-day[tabindex="0"]')
                    || popup.querySelector('.ses-dp-month[tabindex="0"]')
                    || popup.querySelector('[data-dp-key="ok"]')
                    || popup.querySelector('[data-dp-key="today"]:not(:disabled)')
                    || popup.querySelector('[data-dp-key="clear"]');
            }
            if (target) target.focus();
        }
    }

    function position() {
        if (!popup || !current) return;
        var rect = current.input.getBoundingClientRect();
        // ソフトキーボードが出ている間は、見えている範囲（visualViewport）の中に置く（#958）。
        var view = window.visualViewport;
        var viewTop = view ? view.offsetTop : 0;
        var viewLeft = view ? view.offsetLeft : 0;
        var viewBottom = viewTop + (view ? view.height : window.innerHeight);
        var viewRight = viewLeft + (view ? view.width : window.innerWidth);
        popup.style.minWidth = Math.max(rect.width, 240) + 'px';
        // 画面より背が高いときはピッカー内でスクロールする（#944）。
        popup.style.maxHeight = Math.max(120, viewBottom - viewTop - 16) + 'px';
        var width = popup.offsetWidth;
        var height = popup.offsetHeight;
        var left = Math.min(rect.left, viewRight - width - 8);
        var top = rect.bottom + 4;
        if (top + height > viewBottom - 8 && rect.top - height - 4 >= viewTop + 8) {
            top = rect.top - height - 4;
        }
        // 上下どちらにも入りきらないときは画面内へ寄せる（#944）。
        top = Math.min(top, viewBottom - height - 8);
        popup.style.left = Math.max(viewLeft + 8, left) + 'px';
        popup.style.top = Math.max(viewTop + 8, top) + 'px';
    }

    function dialogLabel(input, type) {
        var label = input.getAttribute('aria-label');
        if (!label && input.labels && input.labels.length) {
            label = input.labels[0].textContent.replace(/\s+/g, ' ').trim();
        }
        if (label) return label;
        return msg({ date: 'dialogDate', month: 'dialogMonth',
                     time: 'dialogTime', 'datetime-local': 'dialogDatetime' }[type]);
    }

    function open(input) {
        if (input.disabled || input.readOnly) return;
        if (popup && current && current.input === input) return;
        close();
        lastInput = input;
        var type = input.dataset.sesPickerType;
        var selected = parseValue(type, input.value);
        var now = new Date();
        current = {
            input: input,
            type: type,
            selected: selected,
            viewYear: selected && selected.year != null ? selected.year : now.getFullYear(),
            viewMonth: selected && selected.month != null ? selected.month : now.getMonth() + 1
        };
        popup = el('div', 'ses-date-picker');
        popup.id = POPUP_ID;
        popup.setAttribute('role', 'dialog');
        popup.setAttribute('aria-label', dialogLabel(input, type));
        popup.addEventListener('keydown', onPopupKeydown);
        // モーダル・Swal の中ではその中へ入れる。フォーカストラップの内側で
        // Tab 到達でき、モーダルより背面に隠れない。位置は fixed のまま。
        var host = input.closest('.swal2-container') || input.closest('.modal') || document.body;
        host.appendChild(popup);
        input.setAttribute('aria-controls', POPUP_ID);
        render();
        document.addEventListener('mousedown', onOutside, true);
        document.addEventListener('focusin', onFocusIn, true);
    }

    function enhance(input) {
        if (input.dataset.sesPickerType) return;
        var type = input.getAttribute('type');
        if (TYPES.indexOf(type) < 0) return;
        input.dataset.sesPickerType = type;
        input.setAttribute('type', 'text');
        if (type === 'datetime-local') showDatetimeWithSpace(input);
        input.classList.add('ses-date-input');
        input.setAttribute('autocomplete', 'off');
        // 数字キーパッドには : や T が無いが、区切りなし連続数字
        // （0930 / 202612220930 等）を受け付けるため numeric のままでよい。
        input.setAttribute('inputmode', 'numeric');
        input.setAttribute('aria-haspopup', 'dialog');
        if (!input.getAttribute('placeholder')) {
            input.setAttribute('placeholder',
                { date: 'yyyy-MM-dd', month: 'yyyy-MM', time: 'HH:mm',
                  'datetime-local': 'yyyy-MM-dd HH:mm' }[type]);
        }
        // #1127: SweetAlert2は開いた直後に入力欄へ自動フォーカスするため、focusで
        // 開くと初期値入りの日付窓（input:'date' + inputValue）でカレンダーが
        // OK/キャンセルを隠す。Swal内の初回focusだけ開かず、欄のクリック・
        // 下矢印・タブで離れて戻る再focusでは開く（全Swal日付窓に共通）。
        // enhance時点で既にフォーカス済みなら自動フォーカスは済んでいるので抑止しない。
        var suppressInitialSwalFocus = !!input.closest('.swal2-container')
            && document.activeElement !== input;
        input.addEventListener('focus', function () {
            if (suppressInitialSwalFocus) { suppressInitialSwalFocus = false; return; }
            if (!suppressOpen) open(input);
        });
        input.addEventListener('click', function () {
            if (!popup || !current || current.input !== input) open(input);
        });
        input.addEventListener('keydown', function (e) {
            // 下矢印でカレンダーの中へ移る（#945）。
            if (e.key === 'ArrowDown') {
                e.preventDefault();
                open(input);
                focusPopup();
                return;
            }
            // Escape の二重閉じ防止は document キャプチャ側で一括して行う。
            if (e.key.length === 1 || e.key === 'Backspace' || e.key === 'Delete') {
                if (popup && current && current.input === input) close();
            }
        });
        input.addEventListener('input', function () {
            // 打ち直し始めたら古い不正表示を消す（確定時の検証で改めて判定する）。
            if (!applying) setValidity(input, '');
        });
        input.addEventListener('blur', function (e) {
            // ポップアップ操作中は blur しても閉じない（mousedown 側で判定する）
            applyNormalization(input);
            // Tab 等でフォーカスの移り先が決まっていて、ピッカーの外なら閉じる（#945）。
            // 移り先が無い blur（ピッカーの余白を押した等）では閉じない。
            var next = e.relatedTarget;
            if (next && popup && current && current.input === input && !popup.contains(next)) close();
        });
    }

    function enhanceAll(root) {
        if (root.nodeType !== 1) return;
        if (root.matches && root.matches(SELECTOR)) enhance(root);
        if (root.querySelectorAll) {
            Array.prototype.forEach.call(root.querySelectorAll(SELECTOR), enhance);
        }
    }

    function enhancedInputs(root) {
        return Array.prototype.slice.call(
            (root || document).querySelectorAll('input[data-ses-picker-type]'));
    }

    /**
     * change のキャプチャ処理。手入力の change は blur より先に既存
     * ハンドラ（月切替で API を呼ぶ等）へ届くため、未正規化値
     * （202612 / 2026/1）や不正値（abc）のまま配信され、その後 blur
     * 正規化でもう一度 change が飛んで二重・不正な API 呼び出しになる。
     * document キャプチャで対象入力を先に正規化・検証し、
     * - 正規化済みで検証も通る値: 元の change をそのまま1回だけ通す
     * - 値が変わる正しい入力: 元の change を止め、正規化後の
     *   input/change だけを1回流す
     * - 形式不正・min/max 範囲外・step 不一致: 元の change を止め、
     *   validity を表示して既存ハンドラへ届けない
     * 自前で発火した change（fireInputChange）はイベント単位で素通しし、
     * 再入・無限ループを防ぐ。blur・Enter・submit・Swal 経路の
     * applyNormalization と同じ判定に集約する。
     */
    function onChangeCapture(e) {
        if (firedChangeEvents && firedChangeEvents.has(e)) {
            firedChangeEvents.delete(e);
            return;
        }
        if (!firedChangeEvents && applying) return;
        var input = e.target;
        if (!input || !input.dataset || !input.dataset.sesPickerType) return;
        var type = input.dataset.sesPickerType;
        var normalized = normalize(type, input.value);
        if (normalized !== null && normalized === input.value
                && !validateValue(input, type, normalized)) {
            setValidity(input, '');
            refreshShownValue(input);
            return; // 正規化済みの正しい値: 元の change をそのまま通す
        }
        e.preventDefault();
        e.stopImmediatePropagation();
        if (!applyNormalization(input)) input.reportValidity();
    }

    /**
     * Enter・Escape のキャプチャ処理。モーダル・Swal・フォーム送信の
     * ハンドラより先に走らせ、不正値のまま確定・送信させない。
     */
    function onKeydownCapture(e) {
        if (e.key === 'Escape' && popup) {
            // ピッカーだけ閉じ、背後のモーダル・Swal まで閉じない。
            // 同じ document の後続（入力途中の確認）にも渡さない（#1588 C）。
            e.preventDefault();
            e.stopImmediatePropagation();
            close();
            currentInputFocus();
            return;
        }
        if (e.key !== 'Enter' || e.isComposing) return;
        var input = e.target;
        if (!input || !input.dataset || !input.dataset.sesPickerType) return;
        var valid = applyNormalization(input);
        if (popup && current && current.input === input) close();
        if (!valid) {
            e.preventDefault();
            e.stopPropagation();
            input.reportValidity();
        }
        // 有効なら正規化済みの値で通常の送信・Swal 確定へ進む。
    }

    /**
     * クリックのキャプチャ処理。JS 保存ボタンや Swal 確定が値を読む前に
     * 全ピッカー入力を正規化する。Swal 確定だけは不正時に止める
     * （validator が読む前に正規化済みになる）。同じモーダル・フォーム内の
     * ボタン（JS 保存等）も不正時に止めるが、キャンセル・画面遷移は塞がない。
     */
    function onClickCapture(e) {
        var target = e.target;
        if (!target || !target.closest) return;
        if (popup && popup.contains(target)) return;
        var confirm = target.closest('.swal2-confirm');
        if (confirm) {
            var container = confirm.closest('.swal2-container');
            var inputs = enhancedInputs(container || document);
            var firstInvalid = null;
            inputs.forEach(function (input) {
                if (!applyNormalization(input) && !firstInvalid) firstInvalid = input;
            });
            if (firstInvalid) {
                e.preventDefault();
                e.stopPropagation();
                if (window.Swal && Swal.showValidationMessage) {
                    Swal.showValidationMessage(firstInvalid.validationMessage);
                }
                firstInvalid.reportValidity();
            }
            return;
        }
        if (target.dataset && target.dataset.sesPickerType) return;
        var invalid = [];
        enhancedInputs(document).forEach(function (input) {
            if (!applyNormalization(input)) invalid.push(input);
        });
        if (!invalid.length) return;
        // JS 保存ボタンが不正値をそのまま API へ送らないよう、同じ
        // モーダル・フォーム内のボタン押下は止める。キャンセル・閉じる・
        // タブ切替などの離脱・切替操作は塞がない。
        var button = target.closest('button, input[type="submit"], input[type="button"], [role="button"]');
        if (!button || button.type === 'reset'
                || button.hasAttribute('data-bs-dismiss')
                || button.hasAttribute('data-bs-toggle')
                || button.getAttribute('role') === 'tab'
                || button.classList.contains('btn-close')
                || button.classList.contains('swal2-cancel')
                || button.classList.contains('swal2-deny')) return;
        var label = (button.getAttribute('aria-label') || button.textContent || '')
            .replace(/\s+/g, '');
        if (/^(キャンセル|閉じる|戻る|Cancel|Close|Back|취소|닫기|取消|关闭|返回)/i.test(label)) return;
        var scope = button.closest('.modal, form, .swal2-container');
        var blocking = invalid.filter(function (input) {
            return scope ? scope.contains(input) : button.type === 'submit';
        });
        if (blocking.length) {
            e.preventDefault();
            e.stopPropagation();
            blocking[0].reportValidity();
        }
    }

    /** フォーム送信（Enter 送信・submit ボタン）のキャプチャ処理。 */
    function onSubmitCapture(e) {
        var form = e.target;
        if (!form || !form.querySelectorAll) return;
        var firstInvalid = null;
        enhancedInputs(form).forEach(function (input) {
            if (!applyNormalization(input) && !firstInvalid) firstInvalid = input;
        });
        if (firstInvalid) {
            e.preventDefault();
            e.stopPropagation();
            firstInvalid.reportValidity();
        }
    }

    function init() {
        enhanceAll(document.body);
        new MutationObserver(function (mutations) {
            mutations.forEach(function (mutation) {
                Array.prototype.forEach.call(mutation.addedNodes, enhanceAll);
            });
        }).observe(document.body, { childList: true, subtree: true });
        document.addEventListener('change', onChangeCapture, true);
        document.addEventListener('keydown', onKeydownCapture, true);
        document.addEventListener('click', onClickCapture, true);
        document.addEventListener('submit', onSubmitCapture, true);
        // ソフトキーボードの表示でも resize が起きるため、閉じずに置き直す（#958）。
        window.addEventListener('resize', function () { position(); });
        if (window.visualViewport) {
            window.visualViewport.addEventListener('resize', function () { position(); });
            window.visualViewport.addEventListener('scroll', function () { position(); });
        }
        window.addEventListener('scroll', function () { position(); }, true);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }

    // テスト・他モジュール向けの最小公開。Swal の inputValidator / preConfirm から
    // normalize で正規化してから判定できる（キャプチャ正規化の二重の守り）。
    window.SesDatePicker = {
        normalize: normalize,
        enhance: enhance,
        close: close,
        normalizeInput: applyNormalization,
        validate: function (input) {
            var type = input.dataset.sesPickerType;
            var normalized = normalize(type, input.value);
            if (normalized === null) return invalidMessage(type);
            return validateValue(input, type, normalized);
        }
    };
})();

