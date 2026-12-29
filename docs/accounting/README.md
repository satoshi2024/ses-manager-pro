# 会計帳簿の書類

電子帳簿保存法で備える4つの書類と、優良な電子帳簿の要件の表は、画面「会計帳簿 → 書類・調査用出力」から開けるよう、アプリケーションに同梱しています。本文はここには置かず、次の1か所だけを正本にします。

| 書類 | 正本 |
|---|---|
| システム概要書（イ） | [system-overview.md](../../src/main/resources/accounting-docs/system-overview.md) |
| システム仕様書（ロ） | [system-specification.md](../../src/main/resources/accounting-docs/system-specification.md) |
| 操作説明書（ハ） | [operation-manual.md](../../src/main/resources/accounting-docs/operation-manual.md) |
| 事務処理の手続（ニ。年1回の復元の確認は7章） | [office-procedure.md](../../src/main/resources/accounting-docs/office-procedure.md) |
| 優良な電子帳簿の要件の表 | [requirement-matrix.md](../../src/main/resources/accounting-docs/requirement-matrix.md) |

## 直すとき

1. 会計帳簿の画面や動きを変えたら、同じPRで本文も直す。
2. 直した書類の3行目の版と日付を上げる。
3. `GlAccountingDocumentService.BUNDLE_VERSION` も上げる（ZIPの出力の記録に残る版）。
4. 書いたことを実際の画面で確かめ、[verification.md](verification.md) に記録する。
