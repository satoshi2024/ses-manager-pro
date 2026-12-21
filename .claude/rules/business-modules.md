---
paths:
  - "src/main/java/com/ses/**/*Contract*"
  - "src/main/java/com/ses/**/*EngineerSales*"
  - "src/main/java/com/ses/**/*SalesPerformance*"
  - "src/main/java/com/ses/**/*Utilization*"
  - "src/main/java/com/ses/**/*Analytics*"
  - "src/main/java/com/ses/**/*Dashboard*"
  - "src/main/java/com/ses/**/*RetentionRisk*"
  - "src/main/java/com/ses/**/*EngineerFollowup*"
  - "src/main/java/com/ses/**/*Compliance*"
  - "src/main/java/com/ses/**/*MonthlyClosing*"
  - "src/main/java/com/ses/**/*Renewal*"
  - "src/main/java/com/ses/**/*CashFlow*"
  - "src/main/java/com/ses/**/*SkillSheet*"
  - "src/main/java/com/ses/**/*Proposal*"
---

# Business modules: sales reps and commission, roadmap features

## Engineer ↔ sales rep and commission

Spec: `.kiro/specs/engineer-sales-commission/`.

- **担当営業 association.** `t_engineer_sales` (`entity/EngineerSales`, `mapper/EngineerSalesMapper`, `service/EngineerSalesService`) maps engineer × sales user (`sys_user.role = '営業'`) with a `primary_flag`. **History is kept via `released_at` (NULL = current), not soft-delete**: soft-deleted rows are hidden by the global `@TableLogic`, so history would be unqueryable. Business rules live in `EngineerSalesServiceImpl` (`@Transactional`): the assignee must be an active `営業`; no duplicate active assignment; the first assignment is forced primary; setting a new primary demotes the old one in the same transaction; releasing a primary while other reps remain is blocked. The API is under `/api/engineers/{id}/sales-reps` (reuses the `engineer` menu's `api_prefix`, so no new permission wiring). UI: a card on `templates/engineer/detail.html`, a column/filter on the engineer list; the bench list (`analytics`) also shows the primary rep.
- **Contract attribution.** `t_contract` has `sales_user_id` (+ optional `commission_base_type`/`commission_rate` overrides). On proposal→contract conversion (`ContractServiceImpl.createDraftFromProposal`) it defaults to the engineer's current primary rep; the contract form can change it. `ContractMapper.selectPageWithNames` joins `sys_user` for the rep name (**`sys_user`'s name column is `real_name`, not `full_name`**) and filters by `salesUserId`.
- **Performance and commission.** `SalesPerformanceService`/`Impl` computes per-rep monthly figures on the fly (no ledger table): assigned-engineer count, closed-deal count (契約, excluding renewals), win rate (提案 basis via `proposed_by`), active-contract sales/gross profit (mirrors `DashboardServiceImpl`'s work-record-preferred / contract-price-fallback), and commission = `max(0, floor(base × rate ÷ 100))` per contract. The **default commission rule is in `m_system_config`** (`commission.base-type` = 粗利/売上, `commission.rate` = %), edited from the admin `/system-config` screen; no new table. Page: `/sales-performance` (`sales-performance` menu, seeded in V14 for 管理者/営業/マネージャー).
- **Clearable override fields.** Because of the global `update-strategy: not_null`, a `null` field is skipped on update, so a nullable column normally can't be cleared. `Contract.salesUserId`/`commissionBaseType`/`commissionRate`/`renewalDecision` use `@TableField(updateStrategy = FieldStrategy.ALWAYS)` so "revert to default" (send `null`) persists. **That makes sparse `updateById` destructive** (see the root `CLAUDE.md` / `AGENTS.md`): `new Contract(){id, renewalDecision}` passed to `updateById` also writes `sales_user_id = NULL`, detaching the contract from its rep and commission overrides. Use an explicit `UpdateWrapper` for single-column updates, as `ContractServiceImpl.updateRenewalDecision` does.

## Roadmap features (FR-01〜FR-11): module notes

The index (spec, menu, core classes) is in the root `CLAUDE.md` / `AGENTS.md`. Notes per feature:

- **FR-02 AI提案生成:** `POST /api/ai/proposal-draft`; the prompt gets `initialName`, never the real name. Drafts need an external provider (see `.claude/rules/ai-ingestion.md`).
- **FR-03 重複提案ガード:** warns, never blocks.
- **FR-04 スキルシート匿名化:** templates live in `m_system_config: skillsheet.templates`; the PDF and Excel outputs must stay in sync.
- **FR-05 資金繰り予測:** `/api/cashflow` is `@PreAuthorize` 管理者/マネージャー (no `m_menu` prefix covers it).
- **FR-06 契約更新カレンダー:** `t_contract.renewal_decision`; escalation stages in `renewal.escalation-days`.
- **FR-07 将来稼働率予測:** see the utilization caliber below.
- **FR-09 入金消込:** see `.claude/rules/freee-accounting.md`.
- **FR-10 労務コンプライアンス:** findings are derived, never persisted.
- **FR-11 要員フォロー・定着:** see the batch-scoring rule below.

## Utilization has one shared caliber

`UtilizationCalcService` is the single contract-based definition of "working vs bench", used by the dashboard KPI, the FR-07 forecast *and* the analytics utilization trend (`AnalyticsServiceImpl.utilizationTrend` only supplies the per-month enrolled population and delegates the working/bench judgment to `calc(...)`), so the current-month figure is identical across them. The trend's enrolled population is aligned the same way: tenant-filtered `selectCreatedAtOnly(tenantId)`, the same data/organization scope resolution as the dashboard, and logically-deleted engineers excluded for the current month. For past months a since-deleted engineer still counts if they were working that month or were updated after that month-end, so historical points do not change. Don't compute utilization inline anywhere else; extend this service. It is deliberately a different caliber from the `Engineer.status` breakdown chart.

## Retention risk must be scored in batch

`RetentionRiskService.score(id)` costs several queries, and the engineer list needs a score for every row. Call `scoreBatch(ids)` from list/collection paths; `score(id)` is for single-record screens only.

## Compliance findings are permission-gated at the source

`/api/compliance` is 管理者/マネージャー only via `m_menu`, but the same findings are embedded in the monthly-closing summary, which HR can also reach. `MonthlyClosingServiceImpl.canViewCompliance()` re-checks the `compliance` menu before filling that section. If you surface compliance data on another screen, gate it the same way rather than relying on that screen's own menu.
