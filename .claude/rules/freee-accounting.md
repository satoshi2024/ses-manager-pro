---
paths:
  - "src/main/java/com/ses/service/accounting/**"
  - "src/main/java/com/ses/service/attendance/**"
  - "src/main/java/com/ses/service/expense/**"
  - "src/main/java/com/ses/service/billing/**"
  - "src/main/java/com/ses/**/*Freee*"
  - "src/main/java/com/ses/**/*Accounting*"
  - "src/main/java/com/ses/**/*Invoice*"
  - "src/main/java/com/ses/**/*Reconcil*"
  - "src/main/java/com/ses/**/*BankDeposit*"
  - "src/test/java/com/ses/**/*Freee*"
  - "src/test/java/com/ses/**/*Accounting*"
  - "src/test/java/com/ses/**/*Reconcil*"
---

# freee integration: accounting send jobs, payment reconciliation, attendance sync

## Payment reconciliation (FR-09, spec `payment-reconciliation`)

Core: `PaymentReconciliationService(Impl)`, `BankDepositSource`, `t_bank_deposit`, V52.

- Deposits are freee `wallet_txns` (bank_account, income) read through the **accounting** connection. Never `deals` (those are receivables), never the payroll token.
- Auto-apply happens only on a unique amount+name match. `InvoiceService.addPayment` is the overpayment guard.
- An applied deposit is written back to freee as `DEPOSIT_RECONCILE_SYNC` (`POST /wallet_txns/{id}/reconcile` against the invoice deal), but only when the invoice was sent and its deal is neither cancelled nor being cancelled. Without it the monthly reconciliation keeps the SES payment INTERNAL_ONLY and the month cannot close.
- The job is enqueued in the same transaction but inside a savepoint (`Propagation.NESTED`), so a failed or conflicting enqueue never rolls the SES match back (audited as `FREEE_RECONCILE_NOT_QUEUED`). Its key is deposit × payment row × deal, so deleting the payment and matching again makes a new job, and an invoice sent *after* its deposit was matched gets the job when the send succeeds.
- Undoing a match (`InvoiceService.deletePayment`) cancels the unfinished jobs. If freee already reconciled it, the undo still succeeds but returns a warning, flags the job `DEPOSIT_RECONCILE_ACTION_REQUIRED` and audits `FREEE_UNRECONCILE_REQUIRED`, because SES cannot undo a freee reconciliation.
- The worker re-reads `t_bank_deposit` with a locking read before calling freee and cancels a job whose snapshot no longer matches.

## Accounting send jobs take their legal entity from the record, not the connection

- `AccountingIntegrationWorker` fails any job with `legal_entity_id IS NULL` as `SCOPE_MISSING` before calling freee (NF09), and the freee accounting connection is normally company-wide (`legal_entity_id` NULL).
- So `AccountingJobLegalEntityResolver` stamps invoice → `t_invoice.legal_entity_id`, BP payment → work record → `t_contract.legal_entity_id`, expense → `t_engineer.legal_entity_id`, and refuses the send up front (`error.accounting.legalEntityMissing` / `Mismatch`) instead of queuing a job that dies silently.
- Tests that call `process*Job` directly skip the worker check, so cover new job types through `worker.dispatchJob`.
- Mappings feed the deal: `partner_id` comes from the verified `*_PARTNER` mapping, never `partner_code` (freee rejects it when partner codes are disabled). freee IDs are `long`.

## Trap 1: monthly reconciliation fetches deals twice

It fetches all **settled** deals, then the month's **unsettled** ones, judging duplicate IDs per fetch. A deal that reverts to unsettled between the fetches shows up in both and is taken once; one that settles in between shows up in neither. So a sent deal missing from the lists must be confirmed with a per-deal lookup (`AccountingProvider.lookupDeal`) before it is called deleted.

## Trap 2: send idempotency keys carry a generation

- `AccountingSendKeyResolver` appends `:gN` (generation 0 = the original key), so a cancelled invoice can be corrected and re-sent without duplicating already-sent ones.
- The generation counts **closed send jobs** (CANCELLED, or SUCCEEDED whose deal a cancel job deleted), never cancel jobs. An in-flight cancel is closed once as CANCELLED and again by its compensating cancel, which once let a third send duplicate the second.
- A FAILED send job also blocks re-sending (`previousJobFailed`; its retry replays the frozen snapshot). So the deal-create types (SALES_INVOICE_SYNC / BP_PURCHASE_SYNC / EXPENSE_DEAL_SYNC) may be cancelled even when FAILED (e.g. freee refusing an issue date before the fiscal-year start), which opens the next generation.
- A re-send is refused while any cancel job for the record is unfinished or FAILED.
- The generation after a job cancelled *after* it had been sent (attempt_count > 0, outcome unknown) carries `verifyNoExistingDeal` plus `priorDealScopes` (each cancelled generation's partner and issue date). The provider then refuses to create when freee already has that ref_number in the new scope *or any prior one*; otherwise a partner mapping corrected between sends would hide the first deal. For such a job the pre-create guard refuses on every attempt and never adopts, because a compensating cancel may still delete what it found. Only the same attempt's post-timeout check may adopt the deal that POST itself just created. A prior generation whose snapshot cannot be read is scanned by type only.
- Retries of the *same* create job (attempt_count > 1: timeout, 5xx, stale-lease recovery, manual retry) check first too (`AccountingProvider.DealCreateGuard`): a unique ref+amount+company match is adopted as this job's deal (recorded as an `ADOPTED_EXISTING_DEAL` event); any other match refuses. Stale-lease recovery therefore only reschedules; it must not adopt deals by its own rules.
- freee cannot filter deals by ref_number, so every scan (including the post-timeout check) is narrowed by type and partner (±1 year) or by the exact issue date. freee answers a `partner_id` that does not exist with 400, so a partner-filtered scan rejected on its first page is rescanned without the partner. A failure on a later page keeps the matches found so far (found means refuse). Hitting the 50-page cap fails the job instead of retrying, since waiting never makes the count confirmable.

## Trap 3: expenses have two entry points into one freee path

- `expense.accounting.provider=freee` makes `ExpenseAccountingJobScheduler` queue the same EXPENSE_DEAL_SYNC job right after approval. `FreeeExpenseAccountingSender` only enqueues and waits; it never calls freee itself.
- `manual` leaves it to the 会計・支払連携 screen. `mock` is dev-only: it marks 会計連携済 without sending, and in prod it has no sender and does nothing.
- Whichever path wins: the expense reaches 会計連携済 only after the deal exists; the scheduler accepts a status the freee job already advanced; a CANCELLED send job is terminal for the automatic path (`ACCOUNTING_JOB_CANCELLED`, re-send manually; re-creating it would undo the admin's cancel within a minute); `ExpenseAccountingNotifier` sends the engineer one notice keyed by expense id.
- A still-running freee job returns `ExpenseAccountingSender.PENDING`, which must not consume the outbox attempt budget.

## Attendance sync sends monthly summaries, keyed by pay month

- `FreeeAttendanceProvider` PUTs `work_record_summaries` (never daily `work_records`, which need break start/end times SES does not store) through the payroll connection (`t_freee_connection`, needs the HR 勤怠 write scope) and `t_freee_employee_link`.
- freee files a summary under the **給与支払月**, so the provider looks up work month, +1 and +2 and sends only to the one whose start_date/end_date equals the work month. If the company closes on a day other than month end there is no such summary, and the push refuses (`error.attendance.sync.freeePeriodMismatch`) rather than send totals for a different period.
- Pull returns a whole-month snapshot with `updatedAt = null`, so `AttendanceSyncServiceImpl` treats a closed-month record equal to SES as matched instead of an external overwrite.

## Which ledger is official: parallel comparison, then switch at the fiscal-year start (#1564 / #1574)

- During the parallel period (first fiscal year) **freee is the official ledger** and this system keeps a shadow general ledger (`com.ses.service.gl`, switch `app.general-ledger.enabled`), comparing trial balances monthly (`GlFreeeComparisonService`, `/general-ledger/comparison`). From the first day of the second fiscal year **this system becomes the official ledger**; freee is stopped only after exporting and archiving its data (the switch checklist, send stop and archive procedure are #1574 stage 8). Never switch mid-period.
- After a legal entity is switched (`GlLedgerSwitchService.isSwitched`), freee accounting sends for that entity stop at three gates: `IntegrationJobServiceImpl.createJob` / `resetForManualRetry` refuse new accounting jobs (`error.gl.switch.freeeStopped`), and `AccountingIntegrationWorker` cancels still-queued accounting jobs with reason `GL_SWITCHED_FREEE_STOPPED` instead of sending them. The stopped types are exactly `FreeeAccountingJobTypes` (sales/BP/expense/payment/deposit-reconcile sync, sales cancel, and the legacy aliases); payroll/attendance (payroll connection, no `t_integration_job`) is out of scope and keeps using freee. A job with no legal entity is not stopped at creation — the worker fails it `SCOPE_MISSING` before any freee call. Re-enqueueing an existing job returns it unchanged; the worker then cancels it, which the expense auto path treats as terminal.
- Monthly closing is tenant×month, so the freee reconciliation gate (`assertReconciledForClosing` and the summary discrepancy count) is skipped only when **every** legal entity is switched. In a mixed tenant the gate stays; switched entities' new records then show as internal-only until reconciliation is split per entity (stage-8 residual).
- Post-switch operation: set `expense.accounting.provider=ledger` (expense posts to the in-house ledger; the config enum includes `ledger` since stage 8 — before that the sender existed but could not be selected) and import bank statements via the Trunk Web-passbook CSV (`deposit_source=CSV` per account) instead of freee wallet txns. Neither default is changed by the switch itself. The expense provider is an auto-judged checklist item (done only when the actual `expense.accounting.provider` value is `ledger`; it cannot be checked by hand), and because that setting is one global value, not per legal entity, switching assumes every entity switches together or only one entity uses expenses (per-entity provider is a residual; see admin-guide 8.1.3). The deposit CSV step stays a manual checklist item.
- The comparison reads freee trial balances (`GET /api/1/reports/trial_bs` / `trial_pl`, date range) through `AccountingProvider.fetchTrialBalance` — read-only, no new freee writes. `up_to_date=false` (aggregation not current) must never be judged "no difference"; unmapped freee accounts leave the comparison incomplete; imported figures are kept with their fetch timestamp (`t_gl_freee_trial_snapshot`) so later freee-side corrections are visible. CSV import (trial balance and journal) is the fallback when the API cannot be used.
- A month is recorded as agreed only with zero unexplained differences (difference reasons carry a fingerprint of the figures; if either side's numbers change afterwards the month returns to "needs re-check").
- The old rule "総勘定元帳は自作しない / freee is the system of record" in `canonical-mapping.md` §1 was replaced by this plan; do not reintroduce it.
