# 会計帳簿（段1）タスク一覧

総括 Issue: `#1564`。

- [x] `#1566` (`AC-02`) 土台: 設定・会計期間・勘定科目・日付付き税区分・履歴・権限・スイッチ
  - [x] `V283__gl_foundation.sql` + H2 スキーマ同期
  - [x] エンティティ・Mapper（`m_gl_master_history` は `AppendOnlyMapper`）・税区分解決・法人スコープ
  - [x] `ActionPermissionResolver` / `AuthorizationServiceImpl` / `GeneralLedgerSwitchFilter` / `GlobalControllerAdvice`
  - [x] 設定画面 `/general-ledger/settings` + 4言語メッセージ
- [x] `#1567` (`AC-03`) 仕訳: 下書き/確定分離・不変trigger・三重貸借チェック・採番・取消/訂正・ひな形・開始残高・証憑
  - [x] `V284__gl_journal.sql` + H2 スキーマ同期
  - [x] `GlEntryService` / `GlTaxCalculator` / `GlJournalIntegrityService` / `GlJournalIntegrityScheduler`
  - [x] `GlEvidenceFileReferenceProvider` + `FileScopeValidationService`
  - [x] 仕訳画面 `/general-ledger/entries` + 4言語メッセージ
- [ ] `#1568` (`AC-04`) 帳簿: 仕訳帳・総勘定元帳・補助簿・試算表・検索・CSV/PDF・照合点検・双方向リンク
  - [x] `GlBookService`（動的集計・単一SQL集計）・CSV ストリーム出力・PDF 出力（OpenPDF + `PdfFontUtils`）
  - [x] 帳簿画面 `/general-ledger/books`（仕訳→元請求書リンク済）
  - [ ] 請求書画面側からの逆リンク表示（段2の自動仕訳連携時に `GET /api/general-ledger/entries/by-source` を接続予定）
  - [ ] 50,000 件試算表 3 秒未満の性能計測
- [x] `#1569` (`AC-05`) 会計の月締め・期確定・遅入力印・入金締めチェック・排他制御
  - [x] `V285__gl_period_closing.sql` + H2 スキーマ同期
  - [x] `GlPeriodClosingService` + `MonthlyClosingServiceImpl` / `InvoiceServiceImpl` 連携（スイッチ ON 時のみ）
  - [x] 月締め画面 `/general-ledger/closing`
- [x] テスト（関連単体・H2・実 MySQL・グローバルガード）・`deploy-runbook.md` / `LatestMigrationVersion` 更新
- [x] ブラウザ動作確認（別 DB `ses_accounting_db`・ポート `8091`・架空データ）
- [ ] push & PR 作成
