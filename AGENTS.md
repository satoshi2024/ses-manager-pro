# AGENTS.md

This file provides guidance to AI coding agents (Antigravity, Codex and others) when working with code in this repository. Topic details live in `.claude/rules/*.md` (the directory name comes from Claude Code, which loads them automatically). **Read the matching rule file yourself before you edit files in its area**; the index is at the end.

`CLAUDE.md` (Claude Code) and `AGENTS.md` (Antigravity and other agents) share the same body; only the opening paragraph and the note and column heading under "Where the details are" differ. When you change one, make the same change in the other.

## Project overview

SES Manager Pro is a management system for a Japanese SES (システムエンジニアリングサービス) company: engineer/skill management, customer & project management, a Kanban-style proposal pipeline, contract/assignment tracking, a KPI dashboard (utilization rate, bench count, projected revenue, gross profit), engineer↔sales-rep assignment with a per-rep performance/commission rollup, and an admin-only user/permission module (account CRUD + role-based menu access).

The 2026H2 roadmap (`.kiro/roadmap/2026-07-24-ses-feature-roadmap.md`, FR-01〜FR-11) added AI email ingestion for projects and partner-engineer availability, AI proposal drafting with match scoring, a duplicate-proposal guard, anonymized/multi-format skill-sheet export, cash-flow forecasting, a contract-renewal calendar with escalation, forward utilization/bench forecasting, semi-automatic payment reconciliation, and labor-compliance checks plus engineer follow-up/retention tracking. The S-NF units (NF01〜NF10) added production controls such as dual confirmation and retention holds.

Stack: Spring Boot 4.2 + MyBatis-Plus 3.5.19 + MySQL 8.4, schema managed by Flyway. Frontend: Thymeleaf server-rendered pages with jQuery/vanilla JS + Bootstrap 5; no build step, no bundler (static JS/CSS served directly).

The UI, comments, log messages, commit conventions, `.kiro` documents and SQL migration comments are in Japanese. Match that when editing templates, JS, Java comments/log strings, specs and migration files. Do not add Chinese prose to repository files unless the file is explicitly a Chinese localization resource such as `messages_zh_CN.properties`.

Files are UTF-8 (keep an existing BOM as it is). Never write files from Windows PowerShell 5.1 with `Out-File`, `Set-Content` or `>` without an explicit encoding: the default is ANSI (Shift-JIS on Japanese Windows) and destroys Japanese text. Prefer the agent's own file tools; if PowerShell is unavoidable, use `[System.IO.File]::WriteAllText(path, text, (New-Object System.Text.UTF8Encoding $false))`.

## Commands

No Maven wrapper is checked in; use the bundled Maven under `apache-maven-3.9.6/` or a system `mvn`.

```
# run the app (requires MySQL running locally, see "Running locally" below)
.\apache-maven-3.9.6\bin\mvn spring-boot:run

# run the fast feedback suite (H2/unit/MVC; excludes mysql/performance tags)
.\apache-maven-3.9.6\bin\mvn test

# run the real MySQL/Flyway suite sequentially (Docker required; CI uses isolated parallel shards)
.\apache-maven-3.9.6\bin\mvn test -Pmysql-tests

# run the isolated performance regression without JaCoCo instrumentation
.\apache-maven-3.9.6\bin\mvn test -Pperformance-tests

# run every JUnit test sequentially in one Maven invocation (Docker required)
.\apache-maven-3.9.6\bin\mvn test -Pfull-tests

# run the same three test gates and backup integration gate as CI
.\scripts\verify-like-ci.ps1

# run a single test class / method
.\apache-maven-3.9.6\bin\mvn test -Dtest=DashboardServiceImplTest
.\apache-maven-3.9.6\bin\mvn test -Dtest=DashboardServiceImplTest#getSummary_returnsSixMonthTrailingWindow

# build a jar
.\apache-maven-3.9.6\bin\mvn package
```

The app listens on `http://localhost:8080`; the login page is `/login`, seeded credentials `admin` / `admin123` (`db/migration/V2__init_master_data.sql`).

## Running locally

1. Start MySQL and create an empty `ses_manager_db`. `application.yml` points at `jdbc:mysql://localhost:3306/ses_manager_db`; `DB_URL`/`DB_USERNAME`/`DB_PASSWORD` override it (the defaults are for local dev only).
2. `mvn spring-boot:run`. Flyway applies every migration on startup; no manual SQL is needed.

- **Tenant settings.** `spring-boot:run` activates the `dev` profile, and `application-dev.yml` defaults both `OIDC_TENANT_ID` and `ACCOUNTING_TENANT_IDS` to `default` (the tenant of the V2 `admin` and its permission group). Set them yourself, to `default`, only when running another profile locally. Without `ACCOUNTING_TENANT_IDS`, `AccountingTenantInventoryStartupValidator` stops startup in every profile except `test`. Without `OIDC_TENANT_ID`, form login still succeeds, but `CustomUserDetailsService` binds the principal to that empty setting instead of `sys_user.tenant_id`, so every page and API afterwards returns 403 `TENANT_CONTEXT_REQUIRED` from `InternalTenantContextFilter`. prod never reads `application-dev.yml` and refuses to start unless both are set explicitly (deploy-runbook §1.0 rows 5 and 26).
- The `dev` profile also applies seed scripts from `db/migration-dev`, which share one version space with `db/migration`. A local database that failed at V173 must be recreated empty, not repaired. Details, and the `flyway repair` runbook for checksum mismatches: `.claude/rules/db-migrations.md`.
- **The password encoder is profile-switched** (two `@Bean`s in `SecurityConfig`): `!prod` → `NoOpPasswordEncoder` (matches the plaintext seed and the H2 test data), `prod` → `BCryptPasswordEncoder`, and the prod profile applies `db/migration-prod/R__update_admin_password_bcrypt.sql` to rehash the seed. Change the admin password right after first login in any real deployment.
- **The settings prod refuses to start without are listed in one place: `.kiro/specs/production-launch/deploy-runbook.md` §1.0.** `infra/ecs/task-definition.prod.json` is only a placeholder template. The freee client is required only when `freee.enabled` / `FREEE_ENABLED` is true (off by default in prod).

## Tests

- Plain `mvn test` is the fast suite: H2 in MySQL compatibility mode (`src/test/resources/application-test.yml`) with Flyway disabled, so migration SQL never runs against MySQL there. Real-MySQL tests carry `@Tag("mysql")` and run only through `-Pmysql-tests`, `-Pfull-tests` or `verify-like-ci` (Testcontainers, Docker required). This is an explicit selection: Docker availability does not change what plain `mvn test` runs.
- CI and `scripts/verify-like-ci.*` run the same three gates (fast, `mysql-tests`, `performance-tests`; the script adds the backup integration gate), and **the CI contract is zero skipped tests**; do not reintroduce environment-probing assumptions. Before pushing, run `verify-like-ci`. Keep `clean` after renaming resources: the migration integrity tests read the copied classpath.
- Test order is random (`-Dsurefire.runOrder.random.seed=N` reproduces one). Tests isolate through `@Transactional` rollback or explicit cleanup and never read rows they did not insert. Schedulers are off in the test profile. Timezone/locale/encoding are pinned to `Asia/Tokyo` / `ja_JP` / UTF-8.
- Details (the gates, MySQL image pinning, Docker-free guard tests): `.claude/rules/testing.md`.

## Architecture

Standard Spring MVC / MyBatis-Plus layering under `com.ses`:

- `controller/page/*PageController` return Thymeleaf view names only (e.g. `engineer/list`), no business logic. One per feature area.
- `controller/api/*ApiController` are `@RestController`s under `/api/**`, called via AJAX from page JS. Every response is wrapped in `ApiResult<T>` (`common/result/ApiResult.java`: `{code, message, data}`, success code `200`; JS checks `res.code === 200`).
- `service/*Service` + `service/impl/*ServiceImpl`. Many simply extend `IService<Entity>` with no custom methods (e.g. `EngineerService`), so their CRUD is generic (`page()`, `save()`, `updateById()`, `removeById()` called straight from the API controller). Custom query/aggregation logic (e.g. `DashboardService`, `NotificationService`) lives in the impl.
- `mapper/*Mapper` are thin `@Mapper` interfaces extending `BaseMapper<Entity>`. **There are no MyBatis XML files**: queries are `LambdaQueryWrapper`s built inline, plus a few annotation `@Select` methods where the wrapper can't express it (e.g. `SysUserMapper.selectByUsername`, `RoleMenuMapper.selectMenuKeysByRole`).
- `entity/*`: one `@TableName` entity per table (schema in `db/migration/V1__create_tables.sql` and later scripts). **Soft delete is global** (`logic-delete-field: deletedFlag`): `removeById()` etc. do not hard-delete.
- `dto/<area>/*`: response shapes for endpoints that aggregate across entities.
- **Errors.** `BusinessException` + `GlobalExceptionHandler` (`@RestControllerAdvice(basePackages = "com.ses.controller.api")`) turn failures thrown by REST controllers into `ApiResult` JSON, so `/api/**` always answers JSON. It is scoped to the api package so page exceptions are not rendered as raw JSON. `controller/CustomErrorController` (`/error`) handles every error dispatch (404, 403, uncaught page exceptions, `sendError`): JSON for API/AJAX requests (`/api/**`, `X-Requested-With: XMLHttpRequest`, or `Accept: application/json`), otherwise an error page: authenticated internal users get `templates/error-layout.html` on the usual `layout/base` (header/sidebar, #935; `CustomErrorController` supplies the `GlobalControllerAdvice` model attributes itself, since that advice is scoped to the page package), while anonymous, portal, restricted-session (break-glass/bootstrap), and layout-info-unavailable cases fall back to the self-contained `templates/error.html` (no `layout/base`) so it renders even when sidebar/DB/auth are broken. `spring.web.error` in `application.yml` (Boot 4's name for the former `server.error`, which is silently ignored) disables the Whitelabel page and hides message/stacktrace/exception details.
- **Security** (`config/SecurityConfig`): form login at `/login`, session-based auth. CSRF is enabled for every path, `/api/**` included (any older note saying the API needs no CSRF is wrong): `CookieCsrfTokenRepository.withHttpOnlyFalse()` issues the `XSRF-TOKEN` cookie, and `SES.csrf.token()` / `header()` in `common.js` copy it into the `X-XSRF-TOKEN` header of POST/PUT/DELETE/PATCH requests. `CustomUserDetailsService` loads users via `SysUserMapper` and maps `sys_user.role` to a single `ROLE_<role>` authority. There are five roles: `管理者 / 営業 / HR / マネージャー / 要員` (要員 added in V32). `LoginSuccessHandler` sends every role to `/`, and `LoginPageController.index` forwards 要員 to `/my/timesheet`; 要員 can reach only `/my/**`, `/api/my/**`, `/`, `/api/profile/**` and `/api/notifications/**`, everything else is 403 (`anyRequest` is limited to the four management roles). Menus and action permissions: `.claude/rules/permissions.md`.
- **Frontend**: `templates/<area>/list.html` on `layout/base.html` (slots `content` / `page-css` / `page-js`), one `static/js/modules/<area>.js` per area, shared behavior in `common.js` (the `SES` global). Conventions: `.claude/rules/frontend.md`.
- **Capacity**: one process, no cache layer, in-memory sessions; the DB connection pool is the real ceiling, and raising it is not the fix. Read `.claude/rules/capacity.md` before promising a concurrency number.

## Rules that break things when forgotten

Each of these has caused a real defect. The guard test named is the one that catches it; the rule file holds the background.

**Migrations and schema** (`.claude/rules/db-migrations.md`)
- Never modify a migration after it has been applied; always add a new `Vxx__...sql`. Never edit V1 (or any existing script) to add a column.
- Versions must be unique: a duplicate stops *every* environment from booting. After a merge collision, renumber the later script **upward** to the next free number, never into an earlier gap. Guard: `MigrationScriptIntegrityTest` (run `mvn clean test` after renaming, because it reads the classpath).
- A new column or table needs its own migration (first check it isn't already in V1 or earlier: MySQL 8 has no `ADD COLUMN IF NOT EXISTS`) **and** both H2 test schemas: the replay list in `application-test.yml` and `src/test/resources/sql/engineer-schema-h2.sql`.

**Persistence**
- `@TableField(updateStrategy = FieldStrategy.ALWAYS)` fields are written on *every* `updateById(entity)`, nulls included. The global strategy is `not_null`, and `ALWAYS` is how a nullable field is made clearable (e.g. `Contract.salesUserId`), so a sparse patch object passed to `updateById` silently nulls those columns. Use `updateById` only with a full entity; for single-column updates use an `UpdateWrapper` naming the column (see `ContractServiceImpl.updateRenewalDecision`).
- `mybatis-plus.configuration.local-cache-scope: statement` is deliberate. With session scope, the re-read after taking a row lock returned the cached pre-lock row, so version checks ran on stale values (W3-16b M6). It is set once for the whole app instead of `flushCache` on each `FOR UPDATE` / `FOR SHARE` read; don't revert it or paper over it with `clearCache()`. Guard: `MyBatisLocalCacheScopeTest`.
- Leave `mapper-locations` at MyBatis-Plus's default (`classpath*:/mapper/**/*.xml`, which matches nothing) and only ever use `classpath*:` locations. A star-less `classpath:` or bare path is resolved with the current thread's class loader and cached JVM-wide by MyBatis-Plus, so once the first context to resolve it was starting an embedded Tomcat (RANDOM_PORT), every later context in the same test JVM fails to boot after that one closes. Guard: `MyBatisMapperLocationsTest`.
- Append-only tables (today the six immutable NF01 dual-confirmation B0 tables; `t_lifecycle_dual_projection` is the mutable one) use `common/mybatis/AppendOnlyMapper`, not `BaseMapper`. Its default methods reject every update/delete, and `AppendOnlySqlInjector` does not register those statements, so `ServiceImpl` batch methods, `Db` and `SqlSession#update` fail too. *Why:* the MySQL triggers that enforce immutability are not replayed into the H2 schema, so in the fast suite the mapper layer is the only defense. Guards: `LifecycleDualConfirmationMapperImmutabilityTest`, `LifecycleDualConfirmationMapperH2Test`.
- A `@SchedulerLock` method returns `void` or a reference type, never a primitive. ShedLock's default `PROXY_METHOD` mode throws `LockingNotSupportedException` on every call to a primitive-returning method before taking the lock, so the job never runs, and unit tests that `new` the scheduler never pass through the proxy. Guards: `ScheduledMethodsHaveSchedulerLockTest` (static), `SchedulerLockProxyInvocationTest` (real proxy).
- `t_audit_log.method` is `VARCHAR(10)` (V11). A longer fixed value (e.g. `PRIVACY_HOLD`) fails the insert under MySQL strict mode, which fails every operation that writes a *required* audit, invisibly in tests that mock the audit service. Guard: `AuditLogMethodLengthGuardTest` (scans main sources for the values passed to `record` / `recordRequired` / `setMethod`).
- Every list endpoint clamps its page size with `PageUtils.safePage`. Hand-written `LIMIT/OFFSET` bypasses the paging interceptor's limit and must normalize the size itself.

**Permissions** (`.claude/rules/permissions.md`)
- Adding an `/api/**` root takes three changes in one commit: (1) register it in `ActionPermissionResolver.RESOURCE_NAMES`, or the whole root 403s for every role, admins included; (2) a migration seeding `<resource>.*` (`deny_flag = 0`) for each non-admin default group that should reach it; (3) if it has a screen, its `m_menu` row and `t_role_menu` grants. Testing only as admin hides a missing (2).
- Action permissions are resource wildcard + deny, never a per-role list of individual action keys. Guard: `ActionPermissionMatrixTest`; having to edit its `BUSINESS_ACTIONS` to make an endpoint pass means the model has regressed.
- Every user must have a permission group (`UserApiController` assigns one on create and on role change). A user without one falls back to `legacyRoleAllows`, which no admin can edit.

**Files and personal data** (`.claude/rules/file-storage.md`, `.claude/rules/privacy-snf.md`)
- A newly stored file must be claimed by a `FileReferenceProvider` (or the cleanup job deletes live originals) and handled in `FileScopeValidationService` (or nobody can download it).
- A new path that physically deletes or purges personal data must call `PrivacyHoldPathGuard`, or be added to the exclusions in `deploy-runbook.md` §4.4 with a reason. Guard: `PrivacyHoldPathGuardTest`.

**Production configuration**
- A new prod fail-fast check (a validator, or a `@Value` whose empty or development default prod rejects) needs its row in `deploy-runbook.md` §1.0 and its name in `infra/ecs/task-definition.prod.json` in the same change; nothing else lists it, so the first deployment would fail at startup.
- Decide "prod" with `Environment.acceptsProfiles`, not only the `spring.profiles.active` property: `@ActiveProfiles("prod")` tests don't set that property, so a check reading only it never runs in CI. `BpCompanyServiceImpl` still reads only the property, so CI does not exercise its check.

**Frontend and i18n** (`.claude/rules/frontend.md`, `.claude/rules/i18n.md`)
- No CDN, web font or other external host in templates or CSS; libraries live in `static/lib/`. Corporate networks block them and the whole UI stops working. Guard: `StaticAssetLocalityTest`.
- No `<datalist>`: type-ahead inputs use `data-suggest` with `SES.autocomplete`. Guard: `AutocompleteSuggestMatchTest`.
- Exactly four message bundles (`messages`, `_en`, `_zh_CN`, `_ko`); never add `messages_ja` or `messages_zh`. Translate every new key into all four (copying the Japanese value passes the test but ships Japanese to other users). Validation messages on `@Valid` DTOs are message keys, not Japanese literals. Guard: `MessageBundleConsistencyTest`.

**AI and business logic** (`.claude/rules/ai-ingestion.md`, `.claude/rules/business-modules.md`)
- No raw personal data in LLM prompts (mask it, e.g. initials), except in ingestion parsers whose purpose is extraction. A new AI provider is registered in `AiProviderRegistry`, and every provider value must still resolve exactly one `AiTextService` bean.
- Utilization is computed only through `UtilizationCalcService`; list screens score retention risk only through `scoreBatch`; compliance data shown on any screen re-checks the `compliance` menu.

## Where the details are

These files are not loaded for you automatically. Before you edit a file in one of the areas below, read the matching rule file: it holds rules and background that this summary leaves out.

| Rule file (`.claude/rules/`) | Read before touching | Covers |
|---|---|---|
| `db-migrations.md` | `db/**`, `application*.yml`, entities, test schema | Flyway rules, V1 baseline history, repair runbook, dev seeds, H2 schema sync |
| `testing.md` | `src/test/**`, `scripts/**`, `pom.xml`, `.github/**` | Test gates, random order, MySQL image pinning, Docker-free guards |
| `permissions.md` | security config, `service/security/**`, `controller/api/**` | Account CRUD, menus, action keys, adding or restricting API roots |
| `freee-accounting.md` | accounting, attendance, expense, invoice, reconciliation code | FR-09 reconciliation, send-job generations and dedup, attendance sync |
| `file-storage.md` | `File*` classes, upload code | Two registrations, quarantine/publish, server-generated kinds |
| `privacy-snf.md` | `privacy/**`, `nf01/**`, feature switches, purge/cleanup code, `infra/**` | S-NF switches, NF01, NF07 hold gate |
| `business-modules.md` | contract, sales, utilization, compliance, proposal code | Sales reps and commission, FR notes, utilization caliber, batch scoring |
| `ai-ingestion.md` | `service/ai/**`, `service/resume/**`, ingestion code | AI providers, personal data in prompts, ingestion jobs, resume parsing |
| `frontend.md` | `templates/**`, `static/**`, page controllers | Layout slots, module JS conventions, local assets, filter panel, autocomplete |
| `i18n.md` | bundles, templates, JS, DTOs | Bundle rules, translation, validation message keys |
| `capacity.md` | `application*.yml`, mappers, dashboard/export code | Concurrency ceilings, unbounded exports, page clamps |

### Feature modules

| FR | Spec (`.kiro/specs/`) / menu | Core classes |
|---|---|---|
| 01 案件メール取込 | `project-email-ingestion` / `project-ingestion` | `ProjectIngestionService(Impl)`, `ProjectParseService`, V44 |
| 02 AI提案生成 | `ai-proposal-generation` | `ProposalDraftService(Impl)`, `GeminiMatchingServiceImpl` |
| 03 重複提案ガード | `duplicate-proposal-guard` | `ProposalService.findActiveDuplicates`, `ProposalMapper.selectActiveDuplicates` |
| 04 スキルシート匿名化 | `skillsheet-anonymized-export` | `SkillSheetGenerator`, `SkillSheetOptions`, `SkillSheetConstants`, V55 |
| 05 資金繰り予測 | `cashflow-forecast` | `CashFlowForecastService(Impl)`, V46/V48/V49 |
| 06 契約更新カレンダー | `contract-renewal-calendar` | `RenewalCalendarService(Impl)`, `RenewalEscalationService(Impl)`, V50 |
| 07 将来稼働率予測 | `utilization-forecast` | `UtilizationForecastService(Impl)`, `UtilizationCalcService`, V51 |
| 08 要員空き取込 | `bp-availability-ingestion` | `BpAvailabilityIngestionService(Impl)`, `BpAvailabilityParseService`, V45 |
| 09 入金消込 | `payment-reconciliation` | `PaymentReconciliationService(Impl)`, `BankDepositSource`, `t_bank_deposit`, V52 |
| 10 労務コンプライアンス | `labor-compliance-check` | `LaborComplianceService(Impl)`, V53 |
| 11 要員フォロー・定着 | `engineer-followup-retention` | `EngineerFollowupService`, `RetentionRiskService(Impl)`, V54 |

### Other main modules

| モジュール | 主要ファイル | 説明 |
|---|---|---|
| データスコープ | `service/security/DataScopeService`, `service/impl/DataScopeServiceImpl` | `m_system_config` の `scope.sales-own-data-only` が true の時、営業ロールは担当顧客/エンジニア分のみ参照可。detail/update/delete で `dataScopeService.assertAllowedCustomer(id)` を呼ぶのが規約。請求書や各機能に適用済。 |
| 月次締め | `service/impl/MonthlyClosingServiceImpl` | `assertOpenForUpdate(workMonth)` で締め済み月への更新を拒否。勤怠・請求・BP支払に対応済。 |
| 電子契約 | `service/impl/ContractDocumentServiceImpl`, `service/cloudsign/CloudSignApiClientImpl` | CloudSign 連携。`cloudsign.enabled`（`CLOUDSIGN_ENABLED`、既定 false）が kill switch で、false の間は新規の queue/dispatch/poll が動かない。PDF生成に日本語フォント埋め込み済、署名済み PDF 保存も実装済。 |
| 監査ログ | `config/ApiAuditFilter`, `controller/api/AuditLogApiController` | 更新系 API の全操作を `t_audit_log` に記録。管理者専用 `/audit-log/**`。 |
| freee連携 | `service/impl/FreeeIntegrationServiceImpl`, `controller/api/FreeePayrollApiController`, `AccountingIntegrationWorker`, `FreeeAttendanceProvider` | 給与（payroll）接続: OAuth2 + 給与明細取得・勤怠の月次集計の送信（refresh の並行競合ガード実装済）。会計（accounting）接続: 請求・BP支払・経費の取引送信job、入金消込の freee への反映。不変条件は `.claude/rules/freee-accounting.md`。 |
| AI機能 | `controller/api/AiApiController`, `controller/api/AiRestController` | provider と外部送信の統制は `.claude/rules/ai-ingestion.md`。金額単位: DB値は「円」単位、AIプロンプトへ渡す際は円表記で統一すること（A7-24）。 |
| 候補者管理 | `controller/api/CandidateApiController` | 採用候補者 CRUD + ステージ管理 + エンジニア変換。 |
| 請求書・AR | `service/impl/InvoiceServiceImpl`, `controller/api/InvoiceApiController` | 請求書生成・入金管理・督促・売掛金管理。 |

Other specs and runbooks: user/permission module `.kiro/specs/user-account-management/`; sales rep and commission `.kiro/specs/engineer-sales-commission/`; production settings and go-live `.kiro/specs/production-launch/deploy-runbook.md` (§1.0 required settings, §1.7 S-NF prerequisites, §4.4 hold-gated paths) and `feature-switches.md`.

## Spec-driven task workflow (`.kiro/specs/`)

This repo uses a lightweight spec convention for planned work: each feature/fix lives under `.kiro/specs/<name>/` with three files: `requirements.md` (numbered requirements + acceptance criteria), `design.md` (technical approach per requirement, naming concrete files/methods), and `tasks.md` (an ordered checkbox task list, each with Objective / implementation guidance / test requirements / a manual "Demo" verification step). When asked to work from one of these specs, follow `tasks.md` in order, and check off (`- [x]`) each task once it is completed and verified via its Demo step.
