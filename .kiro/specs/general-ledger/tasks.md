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
- [x] `#1568` (`AC-04`) 帳簿: 仕訳帳・総勘定元帳・補助簿・試算表・検索・CSV/PDF・照合点検・双方向リンク
  - [x] `GlBookService`（動的集計・単一SQL集計）・CSV ストリーム出力・PDF 出力（OpenPDF + `PdfFontUtils`）
  - [x] 帳簿画面 `/general-ledger/books`（仕訳→元請求書リンク済）
  - [x] 請求書画面側からの逆リンク表示（段2 `#1570` で `GET /api/general-ledger/entries/by-invoice/{id}` と画面リンクを接続）
  - [x] 50,000 件試算表 3 秒未満の性能計測（2026-12-29、ローカルの MySQL 8.4 container で 603ms。`GeneralLedgerMySqlTest`）
- [x] `#1569` (`AC-05`) 会計の月締め・期確定・遅入力印・入金締めチェック・排他制御
  - [x] `V285__gl_period_closing.sql` + H2 スキーマ同期
  - [x] `GlPeriodClosingService` + `MonthlyClosingServiceImpl` / `InvoiceServiceImpl` 連携（スイッチ ON 時のみ）
  - [x] 月締め画面 `/general-ledger/closing`
- [x] テスト（関連単体・H2・実 MySQL・グローバルガード）・`deploy-runbook.md` / `LatestMigrationVersion` 更新
- [x] ブラウザ動作確認（別 DB `ses_accounting_db`・ポート `8091`・架空データ）
- [x] push & PR 作成（段1 PR `#1582` マージ済）

# 会計帳簿（段2）タスク一覧

- [x] `#1570` (`AC-06`) 売上・返還・入金・freee 日付合わせ・非破壊入金取消・一括作成・請求逆リンク
  - [x] `V286__gl_auto_journal_ar.sql` + H2 スキーマ同期
  - [x] `GlAutoPostingService` / `GlAutoPostingScheduler` / `GlRevenueDateResolver` / `GlAutoPostingApiController`
  - [x] `InvoiceServiceImpl` / `SalesInvoiceIntegrationServiceImpl` / `GlBookMapper` 連携
  - [x] 設定画面・仕訳画面・請求書画面 UI + 4言語メッセージ
  - [x] 単体・H2・実 MySQL・グローバルガード確認（画面上の請求データ0件のため請求行リンク/入金モーダルの実操作は H2 結合テストで確認）
- [ ] `#1571` (`AC-07`) BP 外注費・支払自動仕訳・登録開始/取消日・経過措置・1億円上限警告
  - [x] `V287__gl_bp_tax_and_registration.sql` + H2 スキーマ同期
  - [x] `GlBpTaxCalculator` / `BpCompany` 期間管理 / `WorkRecordServiceImpl` / `InvoiceServiceImpl` / `PurchaseExpensePaymentIntegrationServiceImpl` フック
  - [ ] Stage 0 `#1565` 回答後の freee BP 送信金額見直し（回答待ちのため今回は無変更）
  - [x] 単体・H2・ブラウザ確認（BP 税確認保存→自動仕訳 155,100円 作成・遅入力印付与を確認）
- [x] `#1572` (`AC-08`) 経費の税・特例・種別マスタ・`provider=ledger`・支払日入力
  - [x] `V288__gl_expense_tax_and_categories.sql` + H2 スキーマ同期
  - [x] `GlExpenseTaxResolver` / `LedgerExpenseAccountingSender` / `ExpenseRequestServiceImpl` / `PwaMutationApiController` / 画面 UI
  - [x] 単体・H2・ブラウザ確認（管理詳細モーダルの会計情報欄・4言語ドロップダウンを確認）
- [x] `#1573` (`AC-09`) Trunk Web通帳CSV取込・対応づけ・残高照合
  - [x] `V291__gl_bank_statement_csv.sql` + H2 スキーマ同期（`schema-general-ledger-h2.sql` / `engineer-schema-h2.sql`）
  - [x] `BankStatementParser` / `TrunkWebPassbookCsvParser` / `GlBankStatementService` / `CsvBankDepositSource`
  - [x] 取込前確認画面・明細対応づけ・残高照合・摘要規則・元file再取得・入金消込の口座選択 + 4言語メッセージ
  - [x] 単体・H2結合・グローバルガード確認（ブラウザ確認は統合側）

# 会計帳簿（段3）タスク一覧

- [ ] `#1574` (`AC-10`) freee との月次比較（比較部分）と切り替え
  - [x] `V290__gl_freee_comparison.sql` + H2 スキーマ同期（対応表・試算表取込・仕訳帳取込・比較状態・差理由）
  - [x] `GlFreeeComparisonService`（科目対応表、試算表 API/CSV 取込、`up_to_date=false` は差なしとしない、取込値と日時の保存、差行から両仕訳一覧へ、仕訳1件比較、差理由+メモ、理由なし差0で一致記録、数値変化で「もう一度確認」、対応なし科目で未完了）
  - [x] `AccountingProvider.fetchTrialBalance` / `FreeeAccountingProvider`（trial_bs / trial_pl、読み取り専用）
  - [x] 比較画面 `/general-ledger/comparison` + 4言語メッセージ
  - [x] `canonical-mapping.md` §1 と `.claude/rules/freee-accounting.md` の書き換え
  - [ ] ブラウザ動作確認（整合方で実施）
  - [x] 切り替え確認表・freee データ保存手順・期末残高の引継ぎ（段8）: V301 `t_gl_ledger_switch` / `t_gl_switch_check` / `t_gl_switch_event`（追記専用）、自動判定3項目（全月一致・繰越確定・経費provider実際値）+手動9項目、全部済むまで切り替えボタン無効（サーバー側も409）、画面 `/general-ledger/switch`、戻し（理由必須・履歴追記・再切り替え可）
  - [x] 送信停止（段8）: `FreeeAccountingJobTypes` 分類、`createJob` / 手動再試行の拒否、Worker の未実行ジョブ取消、月次締め照合条件の停止（全法人切り替え済み時）、経費 `provider=ledger` の設定enum追加、`canonical-mapping.md` §1 / `.claude/rules/freee-accounting.md` / admin-guide の追記


# 会計帳簿（段4）タスク一覧

- [x] `#1575` (`AC-11`) 固定資産の償却・前払費用・創立費などの繰延資産
  - [x] `V293__gl_fixed_assets_and_deferrals.sql` + H2 スキーマ同期（償却率表99行を e-Gov XML で照合）
  - [x] `GlDepreciationCalculator`（DB非依存・BigDecimal専用・1年未満率調整・備忘1円/0円・少額特例上限）
  - [x] `GlFixedAssetService` / `GlDraftLifecycleListener` / `GlFixedAssetApiController`
  - [x] 画面 `/general-ledger/fixed-assets` + 設定画面 `depreciationPostingFrequency` + 4言語メッセージ
  - [x] 単体・H2・実MySQL・グローバルガード・実ブラウザ確認
- [x] `#1576` (`AC-12`) 決算: 決算整理・貸借対照表/損益計算書/株主資本等変動計算書/個別注記表・消費税集計・繰越
  - [x] `V294__gl_year_end_closing.sql` + H2 スキーマ同期（`t_gl_statement` 追記専用 trigger 2件、計83件）
  - [x] `GlConsumptionTaxCalculator` / `GlYearEndService` / `GlCarryForwardReopenHook` / `GlYearEndApiController`
  - [x] `GlBookMapper` 繰越仕訳除外・`provisionalOpening`・`taxCode` ドリルダウン
  - [x] 画面 `/general-ledger/year-end` + 設定画面 `outsourcingDisplaySection` + 4言語メッセージ
  - [x] 単体・H2・実MySQL・グローバルガード・実ブラウザ確認（単体・H2・実MySQL・グローバルガード全通過。実ブラウザは決算整理〜決算書・4等式・消費税集計・版保存・仮繰越まで確認済。期確定の本実行はdevシードの月次締め前提により409ガード動作を確認、確定→繰越→再開v2はH2・実MySQLで検証済）

---

# 会計帳簿（段5）タスク一覧

- [x] `#1579` (`AC-15`) 電子帳簿保存
  - [x] V295（履歴の対象の追加・`t_gl_audit_export`・文書種別 `GL_PERIOD_ARCHIVE`）と H2 schema
  - [x] 4つの書類と要件の表（画面・PDF）
  - [x] 調査用ZIPと期の確定の後の自動保存
  - [x] マスタ履歴・固定資産台帳の訂正の履歴
  - [x] 削除の拒否と、削除する所の台帳test
  - [x] 10年の保存期間（時計を進めるtest）
  - [x] 年1回の復元の確認の手順（事務処理の手続7章）
  - [x] 書類に書いたことを画面で1つずつ確認（`docs/accounting/verification.md`）

---

# 会計帳簿（段6）タスク一覧

- [ ] `#1577` (`AC-13`) 財務諸表CSV
  - [x] V296・V297（出した記録・国税庁の勘定科目コード表）と H2 schema
  - [x] 科目の対応の初期値・画面・履歴
  - [x] HOT010 の作成・検査・読み直し
  - [ ] 国税庁のCSVファイルチェックコーナーでエラー0（人の作業。外へ送るため開発では行わない）
  - [ ] e-Taxソフトに取り込み、表示が決算書のPDFと同じことを確認（人の作業）
- [ ] `#1578` (`AC-14`) 勘定科目内訳明細書CSV
  - [x] V298・V299（様式の定義・人が入れる行・個人情報の台帳）と H2 schema
  - [x] 9様式の作成・検査・読み直し、前の期からの写し、確認表
  - [ ] チェックコーナーでエラー0（人の作業）
  - [ ] HOI130 が要るかの確認（税理士）

---

# 会計帳簿（段7）タスク一覧

- [ ] `#1580` (`AC-16`) 地方税・償却資産
  - [x] 法人住民税・事業税の入力用一覧API・PDF（C組。所得金額・税額は空欄、取れない項目は空欄＋注記）
  - [x] 償却資産申告の12月通知（C組。判定は一覧・CSVと同じ GlEltaxAssetService.decision に寄せた、dedupeで年1回）
  - [x] 固定資産台帳の拡張列と判定の寄せ（A組・整合者。保存APIの elt* 受け渡しを含む）
  - [x] 償却資産の種類別明細書CSV（51列・提出先ごと）と出した記録（追記専用。翌年の増減の元）
  - [x] 画面（B組。項目名・増減区分・提出先別表示をAPIのDTOに合わせた）
  - [ ] eLTAX外部ツールでの確認・税理士確認（法人番号の前提・資本金等の額・従業者数の定義・事業所の保有月数・資産が無い年の申告の要否・自宅や客先に置いた資産の提出先）
