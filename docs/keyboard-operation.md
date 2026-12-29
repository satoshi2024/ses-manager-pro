# キーボード操作の決まり

画面ごとに考えず、公開されている標準に合わせる。土台は W3C の [ARIA Authoring Practices Guide（APG）](https://www.w3.org/WAI/ARIA/apg/practices/keyboard-interface)。
新しい画面やモーダルを作る時、キー操作を変える時は、この表で確かめる（#1588）。

| 部品 | 決まり | このシステムでの作り |
|---|---|---|
| 画面全体 | Tab の順は見た目の順。`tabindex` に 1 以上を使わない。窓を閉じたり行を消したりした後に、入力の位置を失わない | 特別な処理は不要 |
| モーダル | 開いたら中へ。Tab・Shift+Tab は中で一周。Esc で閉じる。閉じたら、開いた時のボタンへ戻る | Bootstrap の既定と `common.js` |
| モーダルの上の確認の窓 | モーダルと同じ。Esc は手前の窓だけを閉じる | `common.js` の `Swal.fire` の包みが、一番手前の `.modal.show` を `target` の既定にする。画面側で指定しなくてよい。右上の通知（toast）は対象外 |
| カレンダー | Tab・Shift+Tab は中で一周。矢印で日・週。Home／End で週の初め・終わり。PageUp／PageDown で前月・翌月、Shift を付けると前年・翌年。選ぶか Esc で日付の欄へ戻る | `date-picker.js`。年月の選択では Home／End が 1 月・12 月、PageUp／PageDown が前年・翌年 |
| 候補の一覧（`SES.autocomplete`） | ↓↑ で候補、Enter で決定、Esc で候補だけを閉じる、Tab で次の欄 | `common.js` |
| 確認コードなど、Enter で送る欄 | `<form>` と `type="submit"` のボタンで作る。日本語の変換を確定する Enter では送らない。全角の数字は半角に直す | 社内の画面は `SesSecurity.prepareCodeInput` と `normalizeCode`、ポータルは `portal.js`、サーバーは `TotpUtil.normalizeCode` |
| 送信のボタンが無い `<form>` | Enter で画面を読み直さない | `<form>` に `data-enter-action` を付ける（下記） |

## `data-enter-action`

1 行の入力欄が 1 つだけの `<form>` は、送信のボタンが無くても Enter で送信され、画面が読み直されて入力が消える。

- `data-enter-action="#保存ボタンの id"`: Enter を保存のボタンと同じ動きにする。登録だけのフォームに使う。
- `data-enter-action="none"`: Enter では何もしない。請求書の作成、認証アプリの登録の解除など、取り消しにくい操作に使う。

## 参考

- [モーダル（APG）](https://www.w3.org/WAI/ARIA/apg/patterns/dialogmodal/)
- [日付の選択（APG）](https://www.w3.org/WAI/ARIA/apg/patterns/dialog-modal/examples/datepicker-dialog/)
- [候補の一覧（APG）](https://www.w3.org/WAI/ARIA/apg/patterns/combobox/)
- [WCAG 2.4.3 フォーカス順序](https://www.w3.org/WAI/WCAG22/Understanding/focus-order)

## 手で確かめること

日本語入力がオンの時の Enter と、ブラウザのパスワード保存による自動入力は、自動のテストでは再現しにくい。Windows の Chrome と Edge で確かめる。
