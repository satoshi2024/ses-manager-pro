---
paths:
  - "src/main/java/com/ses/privacy/**"
  - "src/main/java/com/ses/nf01/**"
  - "src/main/java/com/ses/config/feature/**"
  - "src/main/java/com/ses/common/mybatis/**"
  - "src/main/java/com/ses/**/*LifecycleDual*"
  - "src/main/java/com/ses/**/*Purge*"
  - "src/main/java/com/ses/**/*Cleanup*"
  - "src/main/java/com/ses/**/*Disposal*"
  - "src/main/java/com/ses/**/*Retention*"
  - "infra/**"
  - ".kiro/specs/production-launch/**"
---

# S-NF feature units, NF01 dual confirmation, NF07 retention hold

Pointers only: the specs and runbooks are the source of truth.

## Feature switches

- The seven S-NF feature units (`NF01`, `NF01_DUAL_CONFIRMATION`, `NF03`, `NF03_CERTIFICATION_PII`, `NF04`, `NF07_RETENTION`, `NF10`; `com.ses.config.feature.Feature`) are switched by configuration only (`FeatureSwitchProperties`: `FEATURE_*_ENABLED`, and `PRIVACY_RETENTION_ENABLED` for NF07), in every profile. Every switch defaults to ON in `application.yml`. A child is ON only while its parent is ON.
- The in-system console `/feature-enablement` and its master switch `FEATURE_ENABLEMENT_ALLOWED` were removed (V223 deletes the menu rows; the `t_feature_enablement_*` tables stay, unused).
- `infra/ecs/offline/validate-task-definition.ps1` accepts only the seven switch names (plus `PRIVACY_TWO_PERSON_RULE_ENABLED`, which is not a feature switch), only with the exact values `true`/`false`, only in `environment`, and refuses retired switches and settings (`.kiro/specs/production-launch/feature-switches.md`).
- NF08 stays behind its `prod` startup hard gate until B2c-2. NF09 is always on.
- Go-live prerequisites and per-feature preparation: `deploy-runbook.md` §1.7; facts for the company's own procedures: §8.

## NF01 二者確認

Child unit `NF01_DUAL_CONFIRMATION` (parent `NF01`), `LifecycleDualConfirmationApiController`, V195 tables. Six of them are immutable and use `AppendOnlyMapper` (`t_lifecycle_dual_projection` is the mutable one); see the root `CLAUDE.md` / `AGENTS.md`. Design: `.kiro/roadmap/2026-11-14-snf-nf01-fine-grained-epoch-plan.md`. Operations: `.kiro/specs/engineer-lifecycle-workflow/runbook.md`, feature-switches §4.9.

## NF07 保全hold

- Package `com.ses.privacy.production` (`retention/hold`), top-level unit `NF07_RETENTION`. When it is ON, `PrivacyProductionConfigurationValidator` checks at startup (WARN only, never blocking `prod` startup) that `privacy-admin` or `role-admin` grants `privacy.*` and that at least one effective privacy administrator exists. Trust documents gate release and registration.
- The two-person rules inside hold release and policy registration (registrant vs activator, envelope requester vs approver, hold-release requester/issuer/approver and starter separation) are off by default, so one privacy administrator can finish alone (`privacy.two-person-rule.enabled` / `PRIVACY_TWO_PERSON_RULE_ENABLED`, default `false`; `true` restores the separation rules; V226 drops the DB check). DSAR two-person checks and the 24-hour `SensitiveActorPolicy` cooling stay.
- **Who may use it (#1017, V241):** every `privacy.*` action is open to `管理者` users in `role-admin` or `privacy-admin`. `'*'` never counts as a grant for `privacy.*`, so both groups carry an explicit `privacy.*` allow row; every other group keeps its `privacy.*` deny row (`ProductionSecurityConfigurationValidator.validatePrivacyDenyInvariant` stops `prod` startup when a `'*'` group other than these two lacks it). Non-administrators, administrators without a permission group and break-glass accounts stay refused; the last is decided by name in `AuthorizationServiceImpl.isAllowed`, because an emergency account normally sits in `role-admin`. Guards: `ActionPermissionMatrixTest`, `PrivacyRoleAdminAccessH2Test`, `FlywayV241PrivacyRoleAdminMySqlTest`.
- The DSAR screens and flow (`NF07_DSAR`) were removed (V222). Only `exportpackage` remains, to purge packages made before the removal (see `.claude/rules/file-storage.md`).
- Plan: `.kiro/specs/privacy-retention-dsar/production-bridge-phased-plan.md`. Operations: `deploy-runbook.md` §4.4–§4.6, feature-switches §4.7.

## The hold gate sits on the destructive paths, not behind the NF07 switch

- Document disposal, the retention purges and the orphan-file sweep (the numbered path list in `deploy-runbook.md` §4.4) are ordinary prod paths that run whether NF07 is ON or OFF, and a hold must keep protecting data after the switch is turned back OFF.
- So every path that list marks as gated calls `PrivacyHoldPathGuard` (D1〜D7・D9 when this was written; manual paths inside the deleting transaction, batches once per run). D10 is the file provider below; the remaining entries are exclusions with reasons. D11 records the known gap where a referencing row is physically deleted and the held file can no longer be resolved.
- A tenant that has never used holds pays one gate query and behaves exactly as before.
- **A new path that physically deletes or purges personal data must be wired to the guard, or added to the exclusions with a reason.** Otherwise holds silently stop covering it. Guard: `PrivacyHoldPathGuardTest`.

## `PrivacyHoldFileReferenceProvider` (D10) only adds references

It claims the stored names of held subjects/elements so the orphan sweep keeps them even after their rows are logically deleted, and never removes another provider's claim. If the gate is UNAVAILABLE (or a held element cannot be resolved) it throws, and that sweep run deletes nothing: an unverifiable hold must not turn into deleted originals. Guard: `PrivacyHoldFileReferenceProviderTest`.
