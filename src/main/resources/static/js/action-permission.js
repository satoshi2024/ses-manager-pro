// 権限の無い操作のボタンを出さないための判定（#1770・#1776）。
// 使えない action は画面の body の data-denied-actions にサーバーが書き出す。サーバー側の403は別に効く。
(function (window) {
    'use strict';

    const SES = window.SES = window.SES || {};
    SES.action = {
        /** その action を使えるか（画面が判定していない action は使える扱い）。 */
        can(action) {
            const denied = document.body ? document.body.getAttribute('data-denied-actions') : '';
            return !(denied || '').split(',').includes(action);
        }
    };
})(window);
