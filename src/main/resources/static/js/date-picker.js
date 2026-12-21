/**
 * SES Manager Pro - 日付・月・時刻ピッカー（#929）
 *
 * ブラウザ標準の <input type="date|month|time|datetime-local"> のカレンダーは
 * ブラウザ自身の表示言語で描かれ、ページの lang 属性や画面の言語切替
 * （?lang= / Cookie / SES_LANG）には従わない。そのため、画面の言語
 * （window.SES_LANG、ポータルでは <html lang>）に追随する自前のピッカーに
 * 差し替える。入力欄の値は従来どおり ISO 形式
 * （yyyy-MM-dd / yyyy-MM / HH:mm / yyyy-MM-ddTHH:mm）のまま保持し、
 * 送信値・JS からの読み書きは変えない。手入力も ISO 形式（区切りは - / 可）で受け付ける。
 */
(function () {
    'use strict';

    var TYPES = ['date', 'month', 'time', 'datetime-local'];
    var SELECTOR = TYPES.map(function (t) { return 'input[type="' + t + '"]'; }).join(',');

    var FALLBACK = {
        ja: { today: '今日', clear: 'クリア', prevMonth: '前の月', nextMonth: '次の月',
              prevYear: '前の年', nextYear: '次の年', open: 'カレンダーを開く',
              hour: '時', minute: '分', invalid: '日付・時刻の形式が正しくありません' },
        en: { today: 'Today', clear: 'Clear', prevMonth: 'Previous month', nextMonth: 'Next month',
              prevYear: 'Previous year', nextYear: 'Next year', open: 'Open calendar',
              hour: 'Hour', minute: 'Minute', invalid: 'Invalid date/time format' },
        ko: { today: '오늘', clear: '지우기', prevMonth: '이전 달', nextMonth: '다음 달',
              prevYear: '이전 해', nextYear: '다음 해', open: '달력 열기',
              hour: '시', minute: '분', invalid: '날짜/시간 형식이 올바르지 않습니다' },
        zh: { today: '今天', clear: '清除', prevMonth: '上个月', nextMonth: '下个月',
              prevYear: '上一年', nextYear: '下一年', open: '打开日历',
              hour: '时', minute: '分', invalid: '日期/时间格式不正确' }
    };

    function lang() {
        return window.SES_LANG || document.documentElement.lang || 'ja';
    }
    function msg(key) {
        var messages = window.SES_MESSAGES || window.PORTAL_MESSAGES || {};
        if (messages['datePicker.' + key]) return messages['datePicker.' + key];
        var prefix = lang().split('-')[0];
        return (FALLBACK[prefix] || FALLBACK.ja)[key] || key;
    }

    function pad(n) { return (n < 10 ? '0' : '') + n; }
    function fmtDate(y, m, d) { return y + '-' + pad(m) + '-' + pad(d); }
    function fmtMonth(y, m) { return y + '-' + pad(m); }
    function fmtTime(h, min) { return pad(h) + ':' + pad(min); }

    function validDate(y, m, d) {
        if (m < 1 || m > 12 || d < 1 || d > 31) return false;
        var dt = new Date(y, m - 1, d);
        return dt.getFullYear() === y && dt.getMonth() === m - 1 && dt.getDate() === d;
    }

    /** 手入力を ISO 形式へ正規化する。正規化できなければ null。空文字は ''。 */
    function normalize(type, raw) {
        var v = (raw || '').trim();
        if (!v) return '';
        var m;
        if (type === 'date' || type === 'datetime-local') {
            var datePart = v, timePart = null;
            if (type === 'datetime-local') {
                var split = v.split(/[T ]/);
                if (split.length !== 2) return null;
                datePart = split[0]; timePart = split[1];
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
            m = v.match(/^(\d{1,2}):(\d{2})(?::(\d{2}))?$/);
            if (!m || +m[1] > 23 || +m[2] > 59 || (m[3] && +m[3] > 59)) return null;
            return fmtTime(+m[1], +m[2]) + (m[3] && m[3] !== '00' ? ':' + m[3] : '');
        }
        return null;
    }

    function parseValue(type, value) {
        var v = normalize(type, value || '');
        if (!v) return null;
        var m;
        if (type === 'month') {
            m = v.match(/^(\d{4})-(\d{2})$/);
            return { year: +m[1], month: +m[2] };
        }
        if (type === 'time') {
            m = v.match(/^(\d{2}):(\d{2})/);
            return { hour: +m[1], minute: +m[2] };
        }
        m = v.match(/^(\d{4})-(\d{2})-(\d{2})(?:T(\d{2}):(\d{2}))?$/);
        return { year: +m[1], month: +m[2], day: +m[3],
                 hour: m[4] ? +m[4] : 0, minute: m[5] ? +m[5] : 0 };
    }

    var popup = null;
    var current = null; // { input, type, viewYear, viewMonth, selected }

    function close() {
        if (popup) popup.remove();
        popup = null;
        current = null;
        document.removeEventListener('mousedown', onOutside, true);
    }

    function onOutside(e) {
        if (popup && !popup.contains(e.target) && current && e.target !== current.input) close();
    }

    function commit(value) {
        var input = current.input;
        input.value = value;
        input.setCustomValidity('');
        input.dispatchEvent(new Event('input', { bubbles: true }));
        input.dispatchEvent(new Event('change', { bubbles: true }));
    }

    function inRange(type, value) {
        if (!value) return true;
        var min = current.input.getAttribute('min');
        var max = current.input.getAttribute('max');
        var cmp = value;
        if (type === 'datetime-local') cmp = value.slice(0, 16);
        if (min && cmp < min.slice(0, cmp.length)) return false;
        if (max && cmp > max.slice(0, cmp.length)) return false;
        return true;
    }

    function el(tag, className, text) {
        var node = document.createElement(tag);
        if (className) node.className = className;
        if (text != null) node.textContent = text;
        return node;
    }

    function navButton(label, text, onClick) {
        var btn = el('button', 'ses-dp-nav', text);
        btn.type = 'button';
        btn.setAttribute('aria-label', label);
        btn.addEventListener('click', onClick);
        return btn;
    }

    function footer(withToday) {
        var foot = el('div', 'ses-dp-footer');
        if (withToday) {
            var today = el('button', 'ses-dp-foot-btn', msg('today'));
            today.type = 'button';
            today.addEventListener('click', function () {
                var now = new Date();
                if (current.type === 'month') {
                    commit(fmtMonth(now.getFullYear(), now.getMonth() + 1));
                } else if (current.type === 'datetime-local') {
                    var sel = current.selected || {};
                    commit(fmtDate(now.getFullYear(), now.getMonth() + 1, now.getDate())
                        + 'T' + fmtTime(sel.hour || 0, sel.minute || 0));
                } else {
                    commit(fmtDate(now.getFullYear(), now.getMonth() + 1, now.getDate()));
                }
                close();
                currentInputFocus();
            });
            foot.appendChild(today);
        }
        var clear = el('button', 'ses-dp-foot-btn', msg('clear'));
        clear.type = 'button';
        clear.addEventListener('click', function () {
            commit('');
            close();
            currentInputFocus();
        });
        foot.appendChild(clear);
        return foot;
    }

    var lastInput = null;
    var suppressOpen = false;

    function currentInputFocus() {
        // close() 後は current が消えるため、保持した要素へ戻す。
        // focus イベントで再オープンしないよう一度だけ抑止する。
        if (!lastInput) return;
        suppressOpen = true;
        lastInput.focus();
        suppressOpen = false;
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

    function renderCalendar(container) {
        var type = current.type;
        var year = current.viewYear, month = current.viewMonth;
        var head = el('div', 'ses-dp-head');
        head.appendChild(navButton(msg('prevYear'), '«', function () { current.viewYear--; render(); }));
        head.appendChild(navButton(msg('prevMonth'), '‹', function () {
            current.viewMonth--;
            if (current.viewMonth < 1) { current.viewMonth = 12; current.viewYear--; }
            render();
        }));
        var title = new Intl.DateTimeFormat(lang(), { year: 'numeric', month: 'long' })
            .format(new Date(year, month - 1, 1));
        head.appendChild(el('span', 'ses-dp-title', title));
        head.appendChild(navButton(msg('nextMonth'), '›', function () {
            current.viewMonth++;
            if (current.viewMonth > 12) { current.viewMonth = 1; current.viewYear++; }
            render();
        }));
        head.appendChild(navButton(msg('nextYear'), '»', function () { current.viewYear++; render(); }));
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
        var first = new Date(year, month - 1, 1);
        var offset = (first.getDay() - start + 7) % 7;
        var now = new Date();
        var sel = current.selected;
        for (var cell = 0; cell < 42; cell++) {
            var date = new Date(year, month - 1, 1 - offset + cell);
            var value = fmtDate(date.getFullYear(), date.getMonth() + 1, date.getDate());
            var btn = el('button', 'ses-dp-day', String(date.getDate()));
            btn.type = 'button';
            btn.dataset.value = value;
            if (date.getMonth() !== month - 1) btn.classList.add('ses-dp-other');
            if (date.getFullYear() === now.getFullYear() && date.getMonth() === now.getMonth()
                    && date.getDate() === now.getDate()) btn.classList.add('ses-dp-today');
            if (sel && sel.year === date.getFullYear() && sel.month === date.getMonth() + 1
                    && sel.day === date.getDate()) {
                btn.classList.add('ses-dp-selected');
                btn.setAttribute('aria-current', 'date');
            }
            btn.setAttribute('aria-label',
                new Intl.DateTimeFormat(lang(), { dateStyle: 'full' }).format(date));
            var checkValue = type === 'datetime-local' ? value + 'T00:00' : value;
            if (!inRange(type, checkValue)) btn.disabled = true;
            btn.tabIndex = btn.classList.contains('ses-dp-selected')
                || btn.classList.contains('ses-dp-today') ? 0 : -1;
            (function (v, d) {
                btn.addEventListener('click', function () {
                    if (type === 'datetime-local') {
                        current.selected = { year: d.getFullYear(), month: d.getMonth() + 1,
                            day: d.getDate(), hour: sel ? sel.hour : 0, minute: sel ? sel.minute : 0 };
                        current.viewYear = d.getFullYear();
                        current.viewMonth = d.getMonth() + 1;
                        render();
                    } else {
                        commit(v);
                        close();
                        currentInputFocus();
                    }
                });
            })(value, date);
            grid.appendChild(btn);
        }
        grid.addEventListener('keydown', function (e) {
            var delta = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 }[e.key];
            if (!delta) return;
            e.preventDefault();
            var days = Array.prototype.slice.call(grid.querySelectorAll('.ses-dp-day:not(:disabled)'));
            var idx = days.indexOf(document.activeElement);
            var next = days[Math.min(days.length - 1, Math.max(0, idx + delta))];
            if (next) next.focus();
        });
        container.appendChild(grid);
    }

    function renderMonthPicker(container) {
        var head = el('div', 'ses-dp-head');
        head.appendChild(navButton(msg('prevYear'), '‹', function () { current.viewYear--; render(); }));
        head.appendChild(el('span', 'ses-dp-title',
            new Intl.DateTimeFormat(lang(), { year: 'numeric' }).format(new Date(current.viewYear, 0, 1))));
        head.appendChild(navButton(msg('nextYear'), '›', function () { current.viewYear++; render(); }));
        container.appendChild(head);
        var grid = el('div', 'ses-dp-months');
        var fmt = new Intl.DateTimeFormat(lang(), { month: 'short' });
        var sel = current.selected;
        for (var m = 1; m <= 12; m++) {
            var value = fmtMonth(current.viewYear, m);
            var btn = el('button', 'ses-dp-month', fmt.format(new Date(current.viewYear, m - 1, 1)));
            btn.type = 'button';
            if (sel && sel.year === current.viewYear && sel.month === m) btn.classList.add('ses-dp-selected');
            if (!inRange('month', value)) btn.disabled = true;
            (function (v) {
                btn.addEventListener('click', function () {
                    commit(v);
                    close();
                    currentInputFocus();
                });
            })(value);
            grid.appendChild(btn);
        }
        container.appendChild(grid);
    }

    function timeSelects(container) {
        var sel = current.selected || { hour: 0, minute: 0 };
        var wrap = el('div', 'ses-dp-time');
        var hourSel = el('select', 'form-select form-select-sm ses-dp-hour');
        hourSel.setAttribute('aria-label', msg('hour'));
        for (var h = 0; h < 24; h++) {
            var opt = el('option', null, pad(h));
            opt.value = h;
            if (h === sel.hour) opt.selected = true;
            hourSel.appendChild(opt);
        }
        var stepMin = 1;
        var step = parseInt(current.input.getAttribute('step') || '', 10);
        if (step && step % 60 === 0 && step / 60 <= 30) stepMin = step / 60;
        var minSel = el('select', 'form-select form-select-sm ses-dp-minute');
        minSel.setAttribute('aria-label', msg('minute'));
        for (var min = 0; min < 60; min += stepMin) {
            var mopt = el('option', null, pad(min));
            mopt.value = min;
            if (min === sel.minute) mopt.selected = true;
            minSel.appendChild(mopt);
        }
        if (sel.minute % stepMin !== 0) {
            var extra = el('option', null, pad(sel.minute));
            extra.value = sel.minute;
            extra.selected = true;
            minSel.appendChild(extra);
        }
        wrap.appendChild(hourSel);
        wrap.appendChild(el('span', 'ses-dp-time-sep', ':'));
        wrap.appendChild(minSel);
        container.appendChild(wrap);
        return { hourSel: hourSel, minSel: minSel };
    }

    function render() {
        if (!popup || !current) return;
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
            ok.addEventListener('click', function () {
                var time = fmtTime(+selects.hourSel.value, +selects.minSel.value);
                if (type === 'time') {
                    commit(time);
                } else {
                    var sel = current.selected;
                    var now = new Date();
                    var date = sel ? fmtDate(sel.year, sel.month, sel.day)
                        : fmtDate(now.getFullYear(), now.getMonth() + 1, now.getDate());
                    commit(date + 'T' + time);
                }
                close();
                currentInputFocus();
            });
            foot.appendChild(ok);
            popup.appendChild(foot);
        } else {
            popup.appendChild(footer(true));
        }
        position();
    }

    function position() {
        if (!popup || !current) return;
        var rect = current.input.getBoundingClientRect();
        popup.style.minWidth = Math.max(rect.width, 240) + 'px';
        var width = popup.offsetWidth;
        var height = popup.offsetHeight;
        var left = Math.min(rect.left, window.innerWidth - width - 8);
        var top = rect.bottom + 4;
        if (top + height > window.innerHeight - 8 && rect.top - height - 4 > 0) {
            top = rect.top - height - 4;
        }
        popup.style.left = Math.max(8, left) + 'px';
        popup.style.top = Math.max(8, top) + 'px';
    }

    function open(input) {
        if (input.disabled || input.readOnly) return;
        close();
        lastInput = input;
        var type = input.dataset.sesPickerType;
        var selected = parseValue(type, input.value);
        var now = new Date();
        current = {
            input: input,
            type: type,
            selected: selected,
            viewYear: selected && selected.year ? selected.year : now.getFullYear(),
            viewMonth: selected && selected.month ? selected.month : now.getMonth() + 1
        };
        popup = el('div', 'ses-date-picker');
        popup.setAttribute('role', 'dialog');
        popup.setAttribute('aria-label', msg('open'));
        popup.addEventListener('keydown', function (e) {
            if (e.key === 'Escape') { close(); currentInputFocus(); }
        });
        document.body.appendChild(popup);
        render();
        document.addEventListener('mousedown', onOutside, true);
    }

    function enhance(input) {
        if (input.dataset.sesPickerType) return;
        var type = input.getAttribute('type');
        if (TYPES.indexOf(type) < 0) return;
        input.dataset.sesPickerType = type;
        input.setAttribute('type', 'text');
        input.classList.add('ses-date-input');
        input.setAttribute('autocomplete', 'off');
        input.setAttribute('inputmode', 'numeric');
        if (!input.getAttribute('placeholder')) {
            input.setAttribute('placeholder',
                { date: 'yyyy-MM-dd', month: 'yyyy-MM', time: 'HH:mm',
                  'datetime-local': 'yyyy-MM-ddTHH:mm' }[type]);
        }
        input.addEventListener('focus', function () { if (!suppressOpen) open(input); });
        input.addEventListener('click', function () {
            if (!popup || !current || current.input !== input) open(input);
        });
        input.addEventListener('keydown', function (e) {
            if (e.key === 'Escape') close();
            else if (e.key.length === 1 || e.key === 'Backspace' || e.key === 'Delete') close();
        });
        input.addEventListener('blur', function () {
            // ポップアップ操作中は blur しても閉じない（mousedown 側で判定する）
            var normalized = normalize(type, input.value);
            if (normalized === null) {
                input.setCustomValidity(msg('invalid'));
            } else {
                input.setCustomValidity('');
                if (input.value !== normalized) {
                    input.value = normalized;
                    input.dispatchEvent(new Event('change', { bubbles: true }));
                }
            }
        });
    }

    function enhanceAll(root) {
        if (root.nodeType !== 1) return;
        if (root.matches && root.matches(SELECTOR)) enhance(root);
        if (root.querySelectorAll) {
            Array.prototype.forEach.call(root.querySelectorAll(SELECTOR), enhance);
        }
    }

    function init() {
        enhanceAll(document.body);
        new MutationObserver(function (mutations) {
            mutations.forEach(function (mutation) {
                Array.prototype.forEach.call(mutation.addedNodes, enhanceAll);
            });
        }).observe(document.body, { childList: true, subtree: true });
        window.addEventListener('resize', close);
        window.addEventListener('scroll', function () { position(); }, true);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }

    // テスト・他モジュール向けの最小公開
    window.SesDatePicker = { normalize: normalize, enhance: enhance, close: close };
})();
