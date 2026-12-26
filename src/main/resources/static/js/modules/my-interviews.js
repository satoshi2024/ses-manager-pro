/**
 * 本人が参加者の面談予定（PR #1283 review 中1）。
 * /api/my/interviews の既存DTO（日時・種類・場所・会議URL・状態）だけを表示する。
 * 社内/結果メモや他の参加者はDTOに含まれないため表示しない。
 */
(function () {
    'use strict';

    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    function formatDateTime(value) {
        return value ? String(value).replace('T', ' ').substring(0, 16) : '-';
    }

    function formatTime(value) {
        return value ? String(value).substring(11, 16) : '';
    }

    function dateTimeLabel(item) {
        var start = formatDateTime(item.startAt);
        if (!item.endAt) {
            return start;
        }
        // 同じ日なら終了は時刻だけ、違う日なら日時まで出す。
        var sameDay = String(item.startAt).substring(0, 10) === String(item.endAt).substring(0, 10);
        return start + ' - ' + (sameDay ? formatTime(item.endAt) : formatDateTime(item.endAt));
    }

    function locationLabel(item) {
        var parts = [];
        if (item.locationType) {
            parts.push(t('interview.locationType.' + item.locationType, item.locationType));
        }
        if (item.locationText) {
            parts.push(item.locationText);
        }
        var html = SES.escapeHtml(parts.join(' / ') || '-');
        // 会議URLは登録時に https:// のみ許可されるが、表示側でも https 以外はリンクにしない。
        if (item.meetingUrl && String(item.meetingUrl).indexOf('https://') === 0) {
            html += '<div><a href="' + SES.escapeHtml(item.meetingUrl) + '" target="_blank" rel="noopener noreferrer">'
                + SES.escapeHtml(t('interview.meetingUrl', '会議URL')) + '</a></div>';
        }
        return html;
    }

    function render(items) {
        var body = document.getElementById('my-interview-body');
        if (!items || items.length === 0) {
            body.innerHTML = '<tr><td colspan="4" class="text-center py-4 text-muted">'
                + SES.escapeHtml(t('my.interviews.empty', '面談予定はまだありません'))
                + '</td></tr>';
            return;
        }
        body.innerHTML = items.map(function (item) {
            return '<tr>'
                + '<td class="px-3 py-2 small text-nowrap">' + SES.escapeHtml(dateTimeLabel(item)) + '</td>'
                + '<td class="py-2 small text-nowrap">' + SES.escapeHtml(item.kind ? t('interview.kind.' + item.kind, item.kind) : '-') + '</td>'
                + '<td class="py-2 small text-break" style="min-width: 16rem">' + locationLabel(item) + '</td>'
                + '<td class="px-3 py-2 small text-nowrap">' + SES.escapeHtml(item.status ? t('interview.status.' + item.status, item.status) : '-') + '</td>'
                + '</tr>';
        }).join('');
    }

    function load() {
        $.ajax({
            url: '/api/my/interviews',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    render(res.data || []);
                } else {
                    Toast.error(res.message || t('my.interviews.loadFailed', '面談予定の取得に失敗しました'));
                }
            },
            error: function (err) {
                Toast.error((err.responseJSON && err.responseJSON.message)
                    || t('my.interviews.loadFailed', '面談予定の取得に失敗しました'));
            }
        });
    }

    $(document).ready(load);
})();
