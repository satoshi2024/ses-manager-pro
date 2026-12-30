# 会計帳簿（General Ledger）設計書

総括 Issue: `#1564`（段1: `#1566`〜`#1569`）。

## 1. パッケージ・URL・スイッチ
- Java: `com.ses.config.gl`、`com.ses.entity.gl`、`com.ses.mapper.gl`、`com.ses.dto.gl`、`com.ses.service.gl`、`com.ses.service.gl.impl`、`com.ses.controller.api.gl`、`com.ses.controller.page.gl`、`com.ses.scheduler.gl`
- 画面: `/general-ledger/{settings,entries,books,closing}`（`/general-ledger` は `/general-ledger/entries` へリダイレクト）
- API: `/api/general-ledger/**`
- 機能スイッチ: `app.general-ledger.enabled`（環境変数 `GENERAL_LEDGER_ENABLED`、既定 `false`）。`GeneralLedgerSwitchFilter` が OFF 時に `/general-ledger/**` と `/api/general-ledger/**` を 404 で遮断し、`GlobalControllerAdvice` が `generalLedgerEnabled` を渡してサイドバー表示を制御する。
- 認可:
  - `ActionPermissionResolver.RESOURCE_NAMES` に `general-ledger -> general-ledger` を登録。
  - `/api/general-ledger` 配下の export/download/pdf/csv も汎用 `export.execute` / `file.download` へ流さず `general-ledger.*` へ解決する。
  - `AuthorizationServiceImpl.legacyRoleAllows` は `general-ledger.*` を `マネージャー` のみ許可（`管理者` は短絡許可、`営業` / `HR` / `要員` は 403）。
  - `gl-viewer` グループは `general-ledger.view` を許可し、`.create` / `.update` / `.delete` を `deny_flag=1` で拒否する。

## 2. テーブル設計（V283〜V285）
- `V283__gl_foundation.sql` (`#1566`):
  - `m_gl_setting`: 法人×適用開始日の一意制約。CHECK で `EXEMPT` + `EXCLUSIVE` と `tax_calculation_method <> 'GENERAL'` とサイクル上限超過を拒否。
  - `t_gl_period`: 法人×期番号の一意制約。CHECK で `end_date >= start_date`。
  - `m_gl_account`: 法人×科目コードの一意制約。初期科目 52 科目はサービス経由（初回初期化 API / ボタン）で投入。
  - `m_gl_tax_code`: テナント×税区分コード×適用開始日の一意制約。CHECK で `tax_rate = national_rate + local_rate` と `0 <= deductible_ratio <= 1`。`default` テナントへ初期税区分を seed。
  - `m_gl_master_history`: **追記専用**（`AppendOnlyMapper` + `trg_gl_master_history_no_update` / `no_delete`）。
  - 権限 seed: `m_menu` (`general-ledger`), `t_role_menu` (`管理者`/`マネージャー`), `m_permission_group` (`gl-viewer`), `t_permission_group_action`。
- `V284__gl_journal.sql` (`#1567`):
  - `t_gl_draft` / `t_gl_draft_line`: 編集・論理削除可。
  - `t_gl_period_sequence`: 法人×期ごとの次番号カウンタ（`FOR UPDATE` ロック対象）。
  - `t_gl_entry`: **追記専用**（`AppendOnlyMapper` + `trg_gl_entry_no_update` / `no_delete`）。CHECK で `total_debit = total_credit AND total_debit > 0`。`uk_gl_entry_number`、`uk_gl_entry_reversal_once`（`reversed_target_id`）。開始残高 `OPENING` は `t_gl_period FOR UPDATE` 下で未取消1件のみ許容し、取消後の再登録を可能にする。`entered_at` は DB 既定時刻を使用する。
  - `t_gl_line`: **追記専用**（`AppendOnlyMapper` + `trg_gl_line_no_update` / `no_delete`）。CHECK で `side IN ('DEBIT','CREDIT')`、`amount > 0`。科目・補助・税区分のスナップショット列を保持。
  - `t_gl_entry_attachment`: 証憑メタデータ。`GlEvidenceFileReferenceProvider` と `FileScopeValidationService` に登録。
  - `m_gl_template` / `m_gl_template_line`: 初期ひな形 9 件を seed（`default` テナント、科目コード参照で全法人共通利用可能）。`t_gl_recurring_draft_log` で毎月自動生成（`GlRecurringDraftScheduler`、毎月 1 日 01:10 JST に1回実行）の重複を防ぐ。停止中や科目不足で自動生成されなかった場合は、科目を修正後に設定画面のボタンから手動実行する。科目不足は `t_gl_auto_journal_pending` へ重複なく記録され、下書き作成成功時に自動で `RESOLVED`、不要なひな形は理由入力で `IGNORED` にできる。
- `V285__gl_period_closing.sql` (`#1569`):
  - `t_gl_period_month`: 法人×月の締め状態（`OPEN` / `CLOSED` / `FINALIZED`）。排他ロックの起点。
  - `t_gl_period_event`: **追記専用**（`AppendOnlyMapper` + `trg_gl_period_event_no_update` / `no_delete`）。
  - `t_gl_auto_journal_pending`: 自動仕訳の「止まった一覧」（`#1570`〜`#1572` および定期下書きの科目不足で挿入。下書き作成時に `RESOLVED`、理由つき操作 `POST /api/general-ledger/closing/pending/{id}/ignore` で `IGNORED` へ遷移）。

## 3. 法人税法施行規則 別表二十四 との対応
| 別表二十四の区分 | 法定記載事項 | 本システムの対応帳簿・列 |
|---|---|---|
| （一）現金 | 年月日・事由・出納先・金額・日々残高 | 補助簿 `CASH`（取引日・摘要・補助名・借方/貸方・残高） |
| （二）当座/普通預金 | 口座別に年月日・事由・支払先・金額 | 補助簿 `BANK`（口座補助・取引日・摘要・相手先・金額・残高） |
| （三）手形 | 受取/支払別（本社の初期対象外） | 必要時に科目追加＋`PARTNER` 補助 |
| （四）売掛金 | 相手方別に年月日・給付内容・数量・単価・金額 | 補助簿 `AR`（`t_gl_line.subledger_name`, `description`, `quantity`, `unit_price`, `amount`） |
| （五）買掛金 | 相手方別に年月日・給付内容・数量・単価・金額 | 補助簿 `AP`（同上） |
| （六）その他債権債務 | 貸付・借入・預り・仮払・仮受・未払等 | 補助簿 `AP`/総勘定元帳（科目別・補助別） |
| （七）有価証券 | 年月日・事由・相手方・銘柄・数量・単価・金額 | 必要時に科目追加 |
| （八）減価償却資産 | 種類・耐用年数別に年月日・事由・相手方・数量・金額 | `#1575` 固定資産台帳で実装 |
| （九）繰延資産 | 種類別に年月日・事由・金額 | `#1575` 繰延資産管理で実装 |
| （十）その他資産 | 年月日・事由・相手方・数量・金額 | 総勘定元帳＋`quantity` |
| （十一）売上げ | 年月日・売上先・給付内容・数量・単価・金額・日々売上総額 | 補助簿 `SALES`（日々合計集計を併記） |
| （十二）その他収入 | 受取利息・雑収入等の名称別に年月日・事由・相手方・金額 | 補助簿 `SALES`/総勘定元帳 |
| （十三）仕入れ | 年月日・仕入先・給付内容・数量・単価・金額・日々仕入総額 | 補助簿 `PURCHASE_EXPENSE` |
| （十四）その他経費 | 科目別に年月日・支払先・事由・金額 | 補助簿 `PURCHASE_EXPENSE` |

## 4. 金額計算・端数処理規約
- すべての金額・税率・控除割合計算に `BigDecimal` を使用し、`double` / `float` を使用しない。
- 端数処理は `m_gl_setting.tax_rounding_mode` に従う（`DOWN`=`RoundingMode.DOWN`、`HALF_UP`=`RoundingMode.HALF_UP`、`UP`=`RoundingMode.UP`）。既定は `DOWN`。
- **税抜計算**: `tax = round(base * rate, 0, mode)`。
- **税込からの逆算**: `tax = round(gross * rate / (1 + rate), 0, mode)`、`base = gross - tax`。
- **経過措置（控除割合 d < 1）**: `fullTax = tax`、`deductibleTax = round(fullTax * d, 0, mode)`、`nonDeductibleTax = fullTax - deductibleTax`（仮払消費税等は `deductibleTax`、費用本体は `base + nonDeductibleTax`）。
- 仕訳明細の `amount` は円整数（`scale == 0`, `> 0`）のみ許容する。端数が残る業務データは仕訳にせず止める。

## 5. 排他ロック順序（デッドロック防止）
複数のロックを取得する処理は必ず以下の昇順でロックする:
1. `t_monthly_closing`（業務の月次締めに関わる場合）
2. 元データの行（請求書 → 入金、BP 支払、経費。同じ種類は ID の小さい順。GL-R02 / R03）。銀行の対応づけは、この後に仕訳の行 → `t_bank_statement_line` を取る（業務の取消と同じ順。GL-R15 / R23）
3. `t_gl_period`（期確定・再開・期検索に関わる場合）
4. `t_gl_period_month`（`INSERT IGNORE` で行を作成後、`SELECT ... FOR UPDATE`）
5. `t_gl_period_sequence`（`INSERT IGNORE` で行を作成後、`SELECT ... FOR UPDATE`）
6. 固定資産・前払費用の台帳の行（`t_fixed_asset` → `t_fixed_asset_depreciation`、`t_deferral_schedule` → `t_deferral_schedule_line`）

これにより、「月の締め」と「仕訳確定」の同時実行時に、締め完了後の月へ仕訳が紛れ込まないことを保証する。

### 5.1 lock を取った後の判定（review-2026-12-30、#1646）
- **自動仕訳の計上・取消は、最初の文を元データの行の `SELECT ... FOR UPDATE` にする**（`GlAutoPostingServiceImpl.lockSource`）。REPEATABLE READ では最初の普通の SELECT で見える範囲が決まるため、先に普通の SELECT を置くと、待っている間に commit された仕訳が見えず二重になる。
- 画面から呼ぶ処理は、最初に法人の権限の確認（普通の SELECT）が要る。このため「lock を待ってから判定する」処理は `READ_COMMITTED` で動かす: 月の締め、期の確定、決算の税の下書き、減価償却、除却・売却、前払費用の振替、固定資産・前払費用の変更と削除、銀行 CSV の取込、銀行の対応づけ。外側にトランザクションがあると隔離レベルの指定は効かないので、呼び出し元も同じにする。
- DB でも守る: `t_gl_active_source_entry`（V302）に、元データごとに今の自動仕訳を 1 行だけ持つ（一意キー）。計上で入れ、取消で消す。`t_gl_entry` は追記専用で取り消した印を外せないため、生成列＋一意キーではなく別の表にした。
- 取消の依頼が動いた時に、先に始まった計上がまだ元データの lock を取っていなければ（依頼が `PROCESSING`、仕訳は無い）、`SKIPPED` にせず `PENDING` に戻して 1 分後にやり直す。
- 月の行を複数取る時は、古い月から順に取る（税の確認。GL-R23）。
- 決算整理仕訳の訂正は `CLOSING_ADJ` のまま計上する（GL-R09）。償却・除売却・前払費用の振替は専用の `source_type` を付け、取消だけを許す（GL-R12）。
- 仕訳の即時確定は、画面が作る依頼番号を `t_gl_direct_post_request`（V303）へ先に入れ、同じ番号は 1 回だけ計上する（GL-R16）。
- 業務トランザクションの中で起きた行 lock の競合（MySQL 1205・1213）は、握りつぶさず投げ直す。1213 ではサーバー側でトランザクション全体が巻き戻っている。自動仕訳の側（別のトランザクション）で起きた時は、`next_attempt_at` を入れて `PENDING` に戻す（5 回まで。超えたら止まった一覧）。

## 6. 遅入力印の判定境界
- `cycleDays` が指定されている場合は `deadline = min(transactionDate.plusDays(cycleDays), transactionDate.plusMonths(2))`、未指定時は `deadline = transactionDate.plusMonths(cycleMonths)`（`cycleMonths` は 1 または 2、既定 2）。
- `enteredDate.isAfter(deadline)` のときのみ `late_entry_flag = 1`。ちょうど期限日当日は `0`。


## 7. 段 2 設計追記（V286〜V288）
- `V286__gl_auto_journal_ar.sql` (`#1570`):
  - `m_gl_posting_rule`: 法人×規則コード（`legal_entity_id=0` はテナント既定）。初期規則 seed。
  - `t_gl_posting_request`: 業務更新と同一 tx で INSERT。`(tenant_id, source_type, source_id, source_event, event_seq)` 一意制約。`GlAutoPostingScheduler`（60秒周期、`@SchedulerLock`、戻り値 `void`）が取り残された `PENDING` を再試行。
  - `t_gl_auto_journal_pending.posting_request_id` 追加。`m_gl_setting.auto_posting_start_date` 追加。
  - `t_invoice_payment` に `bank_account_id`, `cancelled_flag`, `cancelled_at`, `cancelled_by`, `cancel_reason` 追加。`InvoiceMapper` / `InvoicePaymentMapper` / `GlBookMapper.selectBusinessArByInvoice` / `CashFlowForecastServiceImpl` / `AccountingReconciliationServiceImpl` / `InvoiceServiceImpl` は `cancelled_flag = 0` のみ集計する。
- `V287__gl_bp_tax_and_registration.sql` (`#1571`):
  - `m_bp_company.{invoice_reg_date, invoice_cancel_date}` 追加。
  - `t_bp_payment` に税・登録・口座・手数料 13 列を追加。既存行は `tax_confirmed_flag=0` を維持、`company_bears_payment_flag` は `layer_order=1` を 1 で初期化。
- `V288__gl_expense_tax_and_categories.sql` (`#1572`):
  - `m_gl_expense_category`（初期 3 種別 seed）。`m_gl_setting.small_amount_exception_enabled` 追加。
  - `t_expense_request` の `chk_expense_category` を削除し、支払先・T 番号・税区分・税額・特例理由・確定科目・支払日・支払口座の 9 列を追加。
- `t_gl_entry.source_type` / `source_id` / `source_event` 規約（売掛残高照合と逆リンクのため）:
  - 通常請求: `INVOICE` / `invoice.id` / `INVOICE_SENT`
  - 返還請求: `INVOICE_RETURN` / `originalInvoiceId (null時はreturn.id)` / `RETURN:<return.id>`
  - 入金: `INVOICE_PAYMENT` / `invoice.id` / `PAYMENT:<payment.id>`
  - BP 支払: `BP_PAYMENT` / `bpPayment.id` / `BP_PAYMENT_ACCRUED` または `BP_PAYMENT_PAID`
  - 経費: `EXPENSE_REQUEST` / `expense.id` / `EXPENSE_APPROVED` または `EXPENSE_PAID`
- freee 送信との関係:
  - 売上 `issueDate`: スイッチ ON 時のみ `GlAutoPostingService.resolveFreeeSalesIssueDateIfEnabled` で役務提供基準日を返す。OFF 時は従来の `issuedDate`。
  - BP 金額: **`#1565` 回答待ちのため変更しない**。`PurchaseExpensePaymentIntegrationServiceImpl.processPaymentSyncJob` の CAS 更新成功後に `BP_PAYMENT_PAID` を依頼するフックのみ追加。
  - 経費 `expense.accounting.provider=ledger`: `LedgerExpenseAccountingSender` が `t_gl_entry` 作成結果を参照し `承認済 → 会計連携済` へ進める（`mock` / `freee` / `manual` は無変更）。

### AC-09 銀行明細CSV（`#1573`、V291）
- `V291__gl_bank_statement_csv.sql`: `t_bank_statement_import`（法人・口座・file名・SHA-256・期間・始まり/終わり残高・件数・取込者。元fileは `FileStorageService` の文書保管へ `GL_EVIDENCE` で保存し `stored_name` を持つ。参照provider・`UploadReferences.Kind`・`FileScopeValidationService` に登録済み）、`t_bank_statement_line`（日付・入出金・金額・取引後残高・摘要・相手・file内順番・状態 未処理/仕訳済/対象外）、`t_bank_statement_line_link`（明細と入金行/BP支払/経費/仕訳/相手明細の対応。`UNIQUE(tenant, link_type, target_id)` で同じ業務データを2明細へつけない）、`m_bank_rule`（摘要規則。口座0=法人全口座）。`t_issuer_bank_account` に店番号と `deposit_source`（FREEE/CSV、既定FREEE）、`freee_walletable_id` を追加、`t_bank_deposit` に tenant・法人・口座・明細行・取込元を追加（freee由来の既存行は無変更）。
- APIは既存 `/api/general-ledger/bank-statements/**`（新しい `/api` 根を作らないため権限seed・menuはV283の `general-ledger.*` を共用。スイッチOFF時は既存filterで404）。画面は `/general-ledger/bank-statements`（取込前確認・明細対応づけ・対応づけ解除・残高照合・規則・取込履歴と元file再取得）。
- 対応づけの仕訳経路: 入金=`InvoiceService.addPayment`（自動仕訳が作る）、未払BP=`changeBpPaymentStatus`（銀行出金実績を根拠に承認を省略する方針だが、`bpPaymentService.assertAllowed` を通し、審査中の `bp_payment.confirm` 承認申請がある場合は 409 で拒否し、監査ログを残す）、経費=`ExpenseRequestService.markPaid`（どちらも既存の支払済遷移と自動仕訳を経由）。支払済分および既存 `t_invoice_payment`・既存確定仕訳はリンクのみ（二重作成しない。既存確定仕訳の元データが `INVOICE_PAYMENT` / `BP_PAYMENT` / `EXPENSE_REQUEST` ならその正規種別としてリンク保存し、同一業務データの二重対応を防ぐ）。`t_bank_statement_line_link.created_by_statement` により「この明細から作成・支払済にした業務データ」と「既存データへつないだだけ」を区別し、前者の解除は 409 で業務画面（入金取消・BP未払戻し・経費は支払状態から戻せないため手動の調整仕訳）へ案内する。入金取消・BP未払戻しによる `releaseByTarget` で明細を未処理へ戻す際は、その明細に紐づく `BANK_STATEMENT_LINE` 仕訳（`FEE:<lineId>` 等）も反対仕訳で自動取消する。未払（会計連携済）の経費を対応づける前は、画面で経費番号・金額と「後から戻せない」旨の確認を表示する。科目選択・口座間振替・手数料残りは `GlEntryService.postAutoEntry`（`source_type=BANK_STATEMENT_LINE`、`source_event=ACCOUNT:<lineId>` / `TRANSFER:<出金lineId>:<入金lineId>` / `FEE:<lineId>`）。手数料・手数料戻りの科目・税区分は `m_gl_posting_rule` の `BANK_STATEMENT_FEE` / `BANK_FEE_REFUND` から読む。確定仕訳は直さない。
- 銀行残高は最初の取込の始まり残高＋明細入出金の積み上げ、会計残高は補助区分 `BANK_ACCOUNT`・補助ID=口座の確定仕訳明細集計。差の一覧は基準日時点で未対応・相手仕訳が基準日後または未作成の明細（銀行にだけある）、基準日時点で対応明細が無い有効預金仕訳（会計にだけある）、口座ID未指定の預金仕訳（口座未指定）を出す。

## 8. 段 3 設計追記（V290、#1574 比較部分）
- `V290__gl_freee_comparison.sql`: `m_gl_freee_account_mapping`（法人×freee勘定科目ID一意、科目名でも引ける）、`t_gl_freee_trial_snapshot`（`included_report_types` で対象区分 BS/PL/BS,PL を保持） / `t_gl_freee_trial_row`（取込値・取込日時・`up_to_date`・理由を追記で残す）、`t_gl_freee_journal_import` / `t_gl_freee_journal_line`（仕訳帳CSV取込）、`t_gl_freee_comparison`（法人×月の状態と一致記録時の指紋）、`t_gl_freee_diff_reason`（対象種別 ACCOUNT / JOURNAL_FREEE / JOURNAL_LOCAL × 対象キー、理由コード6択、差の指紋つき）。
- API・画面は既存の `/api/general-ledger/comparison`・`/general-ledger/comparison`（新しい `/api` 根は作らないため、権限は V283 の `general-ledger.*`・メニュー `general-ledger` のまま。閲覧専用 `gl-viewer` は参照のみ）。
- freee 取得は `AccountingProvider.fetchTrialBalance`（読み取り専用）を `FreeeAccountingProvider` が `trial_bs` / `trial_pl` の日付範囲指定で実装。`balances` のうち `account_item_id` を持つ科目行だけを取り、分類合計行は除く。`up_to_date` は応答最上位（無ければ報告書オブジェクト内）から読み、欠けていれば最新でないものとして扱う（fail-closed）。接続は法人別があればそれを、無ければ全社共通（`legal_entity_id` NULL）の会計接続を使う。他法人の接続は使わない。API取込は行の有無にかかわらず BS と PL の両方を対象として扱い、0行や片方のみの応答で前の取込の古い値・`up_to_date=1` を引き継がない。
- 自社側の4数字は `GlBookMapper.aggregateTrialBalance`（対象月、決算整理含む）から算出。期首・期末残高は正常残高側を正とし、freee の表示符号と並べる。複数 freee 科目が1つの自社科目に対応する場合は合算する。
- 判定: 未取込 `NOT_IMPORTED` / 対応なし科目・BSまたはPL未取込・`up_to_date=false` は `INCOMPLETE`（差なしとせず一致不可）/ 差0は自動で `NO_DIFF` / 理由の無い差0件で一致記録可（`AGREED`）/ 一致記録後の数値変化・未完了化は指紋不一致等で `RECHECK`（「もう一度確認」）。CSV運用で片方の区分に行が無い月は `POST /api/general-ledger/comparison/import-trial-empty`（「0件として記録」）で対象区分を0件として記録する（画面では未取込の区分にだけ出し、対象区分が集計途中 `up_to_date=false` の場合はサーバー側でも拒否する）。指紋は対象月・`up_to_date`・両区分揃い有無・全科目の自社/freee 4数字・対応なし科目・片方のみ仕訳明細の SHA-256。
- 仕訳1件比較は日付・借貸・科目・金額の多重集合マッチング（同額複数件は件数で対応）。摘要は対応条件に含めない。
- 切り替え確認表・送信停止・freee データ保存手順・期末残高の引継ぎは段8。決算後の BS/PL 比較は #1576。

## 段8 設計追記（#1574 切り替え・送信停止）
- 切り替え状態の読み取り口は `GlLedgerSwitchService.isSwitched(tenantId, legalEntityId)`。送信停止守衛は3入口に置く: (1) `IntegrationJobServiceImpl.createJob`（既存ジョブへの冪等統合は止めず、新規登録だけを `error.gl.switch.freeeStopped` 409 で拒否）と `resetForManualRetry`、(2) `AccountingIntegrationWorker.dispatchJob`（claim前に `cancelBySystem` で理由 `GL_SWITCHED_FREEE_STOPPED` 付き取消。FAILEDではなくCANCELLEDとするのは、送信失敗ではなく正式な帳簿の移転による意図的な停止のためで、経費自動連携も取消済みを終端として扱う）、(3) `MonthlyClosingServiceImpl` の照合条件（締め・照合とも tenant×月の全社母集団のため、全法人が切り替え済みのときだけ `assertReconciledForClosing` と summary の差異件数取得を止める。法人一覧は `AttendanceScopeMapper.selectAllLegalEntityIds`。`m_organization_unit.tenant_id` は値の入らない将来の列で、tenant で絞ると 0 件になり照合がいつまでも外れないため絞らない。空・未配線時は従来どおり照合する fail-safe）。
- 対象種別の分類は `FreeeAccountingJobTypes` が正本。現行種別（SALES_INVOICE_SYNC / SALES_INVOICE_CANCEL / BP_PURCHASE_SYNC / EXPENSE_DEAL_SYNC / PAYMENT_SYNC / DEPOSIT_RECONCILE_SYNC）に旧種別名（PURCHASE_DEAL_SYNC / PURCHASE_PAYMENT_SYNC / EXPENSE_PAYMENT_SYNC）を加える。SALES_INVOICE_CANCEL は freee取引削除という書き込みのため対象に含め、切り替え後の取消は自社帳簿の反対仕訳で表す。給与・勤怠は `t_integration_job` を使わないため分類に現れず、範囲外。
- 法人IDの無い会計ジョブは作成時に止めない。作成経路は `AccountingJobLegalEntityResolver` が法人を刻むため通常は法人を持ち、法人なしの行は Worker が `SCOPE_MISSING` で fail-closed に失敗させ freee へ送らない。切り替え判定の対象を特定できない行を一律拒否すると、既存の終端（SCOPE_MISSING として一覧に残る）まで変えてしまうため。
- 守衛の注入は既存テストslice互換のため `@Autowired(required = false)`。未配線の環境では切り替え機能自体が無く、切り替え済み法人も存在しないため守衛を通さない。
- 経費 `provider=ledger` は sender（#1572）実装済みだったが `SystemConfigServiceImpl` の enum に `ledger` が無く管理画面から選べなかったため、段8で enum に追加した（既定値は変えない）。Trunk Web通帳CSVと口座ごとの `deposit_source=CSV` は #1573 実装済みで、切り替え後はそちらへ寄せる運用とする。
- 確認表は `GlLedgerSwitchService`（V301）。自動判定は3項目: 全月一致（期首月〜期末月の比較が全て `AGREED` かつ期 `FINALIZED`）、繰越確定（確定繰越記録の存在、仕訳件数・借方合計を根拠表示）、経費の会計連携先（`expense.accounting.provider` の実際の設定値が `ledger` のときだけ済み。現在値を根拠表示し、手ではチェックできない）。手動項目は9項目: 税理士確認・法定書類（#1579）・freee保存6種（仕訳帳/総勘定元帳/試算表/固定資産台帳/決算書/証憑）・入金CSV。自動項目の根拠は表示文字列ではなく message key + 位置引数（`Item.detailParts`）で返し、画面が表示言語で組み立てる。対象は第1期のみ。切り替え後は確認表を凍結し、戻しは理由必須で `t_gl_switch_event` に追記、チェックは保持して再切り替えできる（旧・手動項目として保存された経費providerのチェック行は読まない）。
- 経費 `expense.accounting.provider` は法人別ではなくシステム全体で1つの設定のため、切り替えは全法人が同じ時期に切り替えるか経費を使う法人が実質1法人の前提（単一法人前提）。`ledger` に変えると未切り替え法人の経費も自社帳簿へ計上され freee へ送られなくなるため、一部法人だけの先行切り替えは想定外。法人別providerは残課題（providerの仕組みは段8では変えない）。運用手順は admin-guide 8.1.3。
- 機能スイッチ `app.general-ledger.enabled` を OFF にすると切り替え画面・API が 404 になり戻し操作もできないが、送信停止守衛は OFF でも `isSwitched` を見続ける。freee へ戻す場合は OFF の前に切り替えを戻す（admin-guide 8.1.3 に注意を明記）。
- 切り替え後に第1期を再び開いても（`FINALIZED` でなくなっても）状態は `SWITCHED` のままで送信停止も続く。自動判定項目は未完了表示に戻るが、正式な帳簿は自動では freee に戻らない（自動で戻すと送信が無言で再開し二重帳簿になるため、判定連動はしない）。戻すときは理由付きで明示的に戻し、再切り替えは再確定と自動項目の再判定を要する。


## 9. 段 4 設計追記（V293〜V294、#1575 / #1576）

### AC-11 固定資産・前払費用・繰延資産（`#1575`、V293）
- `V293__gl_fixed_assets_and_deferrals.sql`:
  - `m_gl_setting.depreciation_posting_frequency`（`YEAR_END` 既定 / `MONTHLY`）。
  - `m_gl_depreciation_rate`: 耐用年数省令 別表第八・別表第十の全99行（2〜100年）。
  - `t_fixed_asset` / `t_fixed_asset_depreciation`（`uk_fa_depr_once`: `tenant_id, fixed_asset_id, period_id, run_scope, target_month_key`）。
  - `t_deferral_schedule` / `t_deferral_schedule_line`（`uk_deferral_line_month`: `schedule_id, work_month`）。
- 初期科目追加（`GlDefaultAccounts`）: `1180 未収消費税等`、`7210 固定資産売却益`、`7310 固定資産除却損`、`7320 固定資産売却損`。
- 下書き確定・削除・仕訳取消との連携は `GlDraftLifecycleListener`（`GlEntryServiceImpl` へ任意注入、循環参照なし）で行う。
- 計算部品 `GlDepreciationCalculator`: DB 非依存・`BigDecimal` 専用。
- API: `/api/general-ledger/fixed-assets/**`（既存根 `general-ledger.*` を共用）。画面: `/general-ledger/fixed-assets`。

### AC-12 決算整理・決算書・消費税集計・繰越（`#1576`、V294）
- `V294__gl_year_end_closing.sql`:
  - `m_gl_setting.outsourcing_display_section`（`COST_OF_SALES` 既定 / `SGA`）。変更時に `5110 外注費` の表示区分を同期。
  - `t_gl_statement`: **追記専用**（`AppendOnlyMapper` + `trg_gl_statement_no_update` / `trg_gl_statement_no_delete`。trigger 総数 81 → 83）。
  - `t_gl_statement_note`: 個別注記表の編集内容。
  - `t_gl_carry_forward`: 仮繰越（`is_provisional=1`）/ 確定繰越（`is_provisional=0`）および `closing_entry_id`・`statement_id`・期末BS残高JSON。
- `GlBookMapper.aggregateTrialBalanceWithCarryForward`: 通常試算表・決算書は当期内の `CARRY_FORWARD`（およびその取消）を除外し、照合点検（`diagnose`）は含めて一致確認する。前期未確定で `CARRY_FORWARD` 未登録の次期試算表は前期PL累計を `3130` 期首へ仮合算し `provisionalOpening=true` を返す。
- 期再開（`GlPeriodClosingServiceImpl.reopenPeriod`）は `GlCarryForwardReopenHook` 経由で `CARRY_FORWARD` 仕訳を反対仕訳により自動取消し、`t_gl_carry_forward.is_provisional=1` へ戻す。
- 計算部品 `GlConsumptionTaxCalculator`: No.6401 の 5 億円・95% 判定を浮動小数なしの整数比較で実装し、No.6351 の 1,000 円/100 円未満切捨て・22/78 地方消費税計算を行う。
- API: `/api/general-ledger/year-end/**`（既存根 `general-ledger.*` を共用）。画面: `/general-ledger/year-end`。

## 10. 段 5 設計追記（V295、`#1579`）

### AC-15 電子帳簿保存

- **法定の書類**: 正本は `src/main/resources/accounting-docs/*.md`（概要書・仕様書・操作説明書・事務処理の手続・優良な電子帳簿の要件の表）。`GlAccountingDocumentService` が画面とPDFで出す。版は各ファイルの3行目と `BUNDLE_VERSION`。
- **調査用ZIP**: `GlAuditExportService` が範囲を1つの読取り専用transaction（REPEATABLE READ）で読み、`GlAuditZipWriter` が一時ファイルへ書く。出力する表と列は `GlAuditExportDataset` に1か所だけ書き、`columns.csv` も同じ定義から作る。書いた `journal.csv` を読み直して件数と合計を数え、試算表（＋除いた損益振替）と違えば 409 `error.gl.audit.totalMismatch` で止める。出力は `t_gl_audit_export`（追記専用）に残す。
- **期の保存**: `GlPeriodClosingServiceImpl.finalizePeriodStatusOnly` が `PeriodFinalizedEvent` を出し、commitの後に全期間のZIPを文書台帳（種別 `GL_PERIOD_ARCHIVE`）へ登録する。失敗しても期の確定は戻さず、画面に「未作成」と出してやり直せる。同じ確定の保存は1つ。再開して確定し直すと、前の保存を残して新しく作る。
- **マスタ履歴**: `GlBusinessMasterHistoryRecorder` が顧客・BP会社・BP口座・自社（発行者情報と組織名）・自社口座・固定資産台帳の、帳簿に関係する項目だけを `m_gl_master_history` に残す。変わっていなければ書かない。スイッチOFFでは書かない。顧客には登録番号の列が無い（適格請求書の登録番号は売手のもの）ため、登録番号の履歴はBP会社と自社で持つ。
- **削除の拒否**: `GlSourceDeletionGuard` が、取り消していない仕訳を持つ請求書・BP支払・経費の行の削除を 409 で断る。取消の仕訳がまだ作られていない間も断る（先に「止まった一覧」を片付ける）。削除する所の台帳は `AccountingRowDeletionGuardTest.ALLOWED`。
- **保存期間**: `GlRetentionPolicy` が会計の文書種別に、期の (a) 申告期限の翌日にあたる日 (b) 確定日の翌日 (c) 申告日の翌日 の最も遅い日から10年の下限を付ける。`DocumentEligibilityService` の申請・執行・定時の候補登録の全てで見る。取引日の期が無い文書は、取引日から1年の期だったとして長い側に倒し、取引日も無い文書は廃棄できない。設定で短くできない。
- **個人情報の削除との関係**: 保存の義務がある会計の資料は、削除の依頼があっても残す。文書台帳の廃棄の申請は、廃棄できる日付を付けて断る。追記専用の表と期のZIPは S-NF の自動の消去の対象に入れない（`DocumentFileProvider` の残存規則、`m_privacy_data_element` のV295の行）。

| 操作 | 対応する画面 |
|---|---|
| `GET /api/general-ledger/documents`・`/{code}`・`/{code}/pdf` | 書類・調査用出力 → 備え付けの書類 |
| `GET /api/general-ledger/audit-exports/download` | 同 → ZIPを出力 |
| `POST /api/general-ledger/audit-exports/archive` | 同 → 保存を作る |

## 11. 段 6 設計追記（V296〜V299、`#1577` / `#1578`）

- **部品**: `service/gl/etax/`。`Hot010Builder` / `HoiBuilder` は DB に依存しない計算で、`Hot010Reader` / `HoiReader` が出来たfileを読み直す。文字の決まり（全角にそろえる・Shift-JISで使えない文字）は `EtaxText` の1か所。直す所は `EtaxIssue.Code` で返し、文言は `gl.etax.issue.<CODE>`（4言語。`Hot010Test` が全コードを確かめる）。
- **科目の対応**: `m_gl_account.etax_account_code` と `detail_statement_type`（V283の列）を使う。初期値は `GlEtaxDefaults`。変更は `m_gl_master_history` に残る。
- **内訳明細書の行**: `GlEtaxFormRowMapper.aggregateByPartner` が決算書と同じ条件（期の損益振替とその取消を除く）で、科目・相手先・摘要ごとに合計する。相手の鍵は、番号があれば `科目|ID:番号`、名前だけなら `科目|N:名前`、雑益・雑損失で相手が無ければ `科目|S:摘要のhash`。番号ありと名前だけの同じ相手は1つにする。
- **人が入れる値**: `t_gl_etax_form_row`。`MANUAL` は人が足した行、`SUPPLEMENT` は帳簿から作る行への補い（鍵は `source_key`）。保存は期の行を `FOR UPDATE` でロックしてから行う。消すのは論理削除。帳簿ではないため追記専用にしない。
- **確定前**: 途中の決算書と比べて画面に出すが、fileは出せない。出力は、確定した期の、最新の確定版からだけ。
- **出した記録**: `t_gl_etax_export`（追記専用、trigger 2件）。中身のSHA-256を残す。ZIPは時刻を固定し、同じ中身なら同じSHA-256になる。
- **外へは送らない**: チェックコーナーとe-Taxソフトでの確認は人が行う。

| 操作 | 対応する画面 |
|---|---|
| `GET /api/general-ledger/etax`・`/codes`・`/mapping`、`PUT /mapping/{id}`、`POST /mapping/defaults` | 電子申告用のファイル → 科目の対応 |
| `GET /api/general-ledger/etax/statements/{id}/check`・`/download` | 同 → 財務諸表 |
| `GET /api/general-ledger/etax/details/{periodId}`、`POST /rows`、`DELETE /rows/{id}`、`POST /copy-previous` | 同 → 勘定科目内訳明細書 |
| `GET /api/general-ledger/etax/details/{periodId}/download`・`/checklist/download` | 同 → CSV・ZIP・確認表 |

## 12. 段 7 設計追記（`#1580`、migration V300）

- **部品**: `service/gl/eltax/`。`GlEltaxAssetService`（償却資産の種類別明細書CSV・増減判定・出した記録）・`GlEltaxLocalTaxService`（一覧の組み立て）・`GlEltaxLocalTaxPdf`（既存 `PdfFontUtils` 流用）・`GlDepreciableAssetEligibility`（償却資産の初期判定。CSV・一覧・12月通知で同じ判定を使う）・`GlEltaxAssetNotificationService`（12月通知）。
- **台帳拡張（V300）**: `t_fixed_asset` に償却資産の種類（1〜6）・提出先の団体コード（半角数字5桁）・区/事務所コード（半角数字3桁）・提出先名・申告に出す/出さないの上書き（理由必須）・数量（1〜999）・所有者コード（半角20文字以内）を足す。耐用年数は償却の扱いによらず台帳に残す（少額特例でも種類別明細書の列27に要る）。
- **判定の初期値**（`GlEltaxAssetService.decision`。上書きがあれば上書き優先）: 通常償却の有形資産（償却済み含む）と少額減価償却資産の特例（10万円以上40万円未満）は出す。10万円未満の費用化・一括償却資産・無形固定資産/ソフトウェア・繰延資産/創立費/開業費は出さない。車両（種類5）は自動車税の対象か台帳で分からないため初期値は出さず、要確認として知らせ、人が上書きできる。1月1日に持っているかは、供用開始日（無ければ取得日）が1月1日以前で、処分日が無いか1月1日より後かで決める。
- **CSV**: 51列・見出し無し・Shift_JIS（windows-31j）・引用符は必要なときだけ・CRLF。1月1日時点で持っている資産（供用開始日が1月1日以前で、処分日が無いか1月1日より後）を提出先ごとに分け、前回までの保有（出した記録の増減を年度順に積み上げて復元。同じ年度・提出先は最新の記録だけ）と比べて増加・減少だけを出す。初年度は全資産が増加、変わらなければ0件。名称・種類・数量・取得日・取得価額・耐用年数・資産コードの変更は減少（事由4）＋増加、提出先の移動は移る前で減少（事由3）＋移った先で増加。同じ資産コードでは減少行を増加行より先に並べる。名称は全角30文字超を切らずに直す所として止め、取得価額の円未満端数も切り捨てずに止める。任意列（28〜35）と団体独自列（39〜48）は空。除売却済みで処分日が無い資産は、保有かどうか決められないため提出先の直す所にして file を出さない。
- **出した記録**: `t_eltax_asset_export` / `t_eltax_asset_export_line`（追記専用、`AppendOnlyMapper` + trigger 4件）。年度・提出先・所有者コード・file名・SHA-256・増減行の写し・出した人と時刻を、CSV生成と同じtransactionで残す（失敗時は半成品を残さない）。
- **API**: `GET /api/general-ledger/etax/assets`・`POST /api/general-ledger/etax/assets/export`・`PUT /api/general-ledger/etax/assets/{id}`（償却資産）と、`GET /api/general-ledger/eltax/local-tax?legalEntityId=&periodId=`・`GET /api/general-ledger/eltax/local-tax/pdf`（入力用一覧）。既存の `/api/general-ledger` 配下のため権限は `general-ledger.*` 共用（export は create、更新は update、参照・PDF は view。閲覧専用 `gl-viewer` は参照のみ）、menu・seed は V283 の `general-ledger` を共用し、新しい `/api` 根は作らない。スイッチOFF時は既存filterで全入口404、通知も動かない。法人スコープは各 service で `GlScopeService` により確かめる。
- **月数**: 事業年度の月数は暦に従い切り上げ（法人事業税。起算日の応当日の前日に満了し、応当日が無い月はその月末日に満了するため、月末始期でも月末から月末が常にちょうどとは限らない。例: 1月31日〜3月31日は3か月、8月31日〜翌2月28日は6か月）、事業所の保有月数は切り捨て（均等割、地方税法52条3項・312条4項）。減価償却の `GlDepreciationCalculator.countCalendarMonths` とは数え方が違う（8月31日〜翌2月28日はあちらでは7か月）ため流用しない。画面とPDFは同じ `LocalTaxView` から作る。
- **資本金等の額**: `GlBookMapper.aggregateTrialBalance`（決算整理含む）で期末残高を取る。科目はコード3110/3120または名称で引く。仕訳の無い科目は集計行が無いため null（0円と区別）。
- **12月通知**: `GlEltaxAssetNotificationScheduler` が毎年12月の毎日09:00 JSTに、`@SchedulerLock`（戻り値void）で動く。テナントごとに `AccountingTenantContextHolder.runWithTenant` で文脈を張り、翌年1月1日時点の対象資産があれば、`general-ledger.view` を持つ管理者・マネージャー（有効な利用者）へ個別に `publishToUser`（menuKey `general-ledger`、遷移先 `/general-ledger/eltax`）。件数は受信者の法人スコープ内だけを数え（管理者は全法人、マネージャーは所属組織の法人）、スコープ内に対象が無い人には通知しない。申告期限は翌年1月31日（土日なら翌営業日）。dedupeキーは `GL_ELTAX_ASSET:{tenant}:{年}` で、受信者ごとの接尾辞は通知基盤が付けるため、12月中の再実行でも受信者ごとに年1回に抑え、月初の停止・スイッチOFF・送信失敗は12月中に取り戻せる。対象なし・宛先なしでは通知しない（宛先なしは警告ログ）。
- **外へは送らない**: eLTAXへの送信・外部ツール確認は人が行う。申告の手順は画面（決算確定→e-Taxソフトで法人税・消費税→国税情報ファイル書出→PCdesk取込と一覧からの入力→送信と納税）で示す。
