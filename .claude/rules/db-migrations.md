---
paths:
  - "src/main/resources/db/**"
  - "src/main/resources/application*.yml"
  - "src/main/java/com/ses/entity/**"
  - "src/main/java/com/ses/config/LegacyDatabaseFlywayCallback.java"
  - "src/test/resources/application-test.yml"
  - "src/test/resources/sql/**"
  - "src/test/java/com/ses/migration/**"
---

# Flyway migrations and the H2 test schema

The short form of these rules is in the root `CLAUDE.md` / `AGENTS.md` ("Rules that break things when forgotten"). This file holds the background.

## Directory and version numbers

- `src/main/resources/db/migration` is the source of truth for the latest version and for the versions that were intentionally never used. Don't write the current number into docs: it goes stale with every migration.
- **Never modify a script after it has been applied.** Everyone who applied the original gets `FlywayValidateException` (checksum mismatch). Change schema or data with a new `Vxx__...sql`.
- **Versions must be unique.** Flyway resolves migrations before it touches the DB and throws `FlywayException: Found more than one migration with version NN`, so *every* environment (dev and prod) fails at startup, not only the one running the new script. This is the most likely merge accident in this repo: parallel branches each take "the next free number" against `main`, and the collision appears only once both are merged. Check the *merged* state of `db/migration` before adding a script. To resolve a collision, **renumber the later script upward to the next free number** (V50→V52, V49→V55). Never fill an earlier gap: a DB that already applied a higher version rejects the lower one with `FlywayValidateException: Detected resolved migration not applied to database`.
- Guard: `MigrationScriptIntegrityTest` (no DB or Docker). It reads migrations from the **classpath**, so run `mvn clean test` after renaming a script, or a stale copy under `target/classes` is still seen.
- An intentional no-op still needs `SELECT 1;`: `spring.sql.init` (the H2 test schema load) rejects an empty script.

## V1 is a consolidated baseline (historical and closed)

`V1__create_tables.sql` is not the original first migration. Later columns (e.g. `t_engineer.prefecture`/`railway_company`, `sys_user.failed_count`/`locked_until`) were folded back into its `CREATE TABLE`s, so the migrations that originally added them (`V3`, `V8`) are kept as `SELECT 1;` no-ops. That folding is over: production is created from these scripts at first launch, after which V1 is immutable like every applied script. **Add every new column or table in its own new migration.** First make sure the column is not already in V1 or an earlier migration: a duplicate `ADD COLUMN` breaks both the empty-DB Flyway startup and test context init, and MySQL 8 has no `ADD COLUMN IF NOT EXISTS`.

## Databases from before Flyway

A database built by hand from the old `sql/001`–`sql/008` scripts (since removed from the repo) is handled by `baseline-on-migrate: true` with `baseline-version: 9`: Flyway treats it as already at V9 and applies only newer scripts. It never re-runs V1–V9 against a non-empty schema.

## Checksum mismatch: the `flyway repair` runbook

1. **Backup**: take a full database dump.
2. **Verify checksums**: check which scripts fail validation and that they are on the allowed repair list.
3. **Repair**: `mvn org.flywaydb:flyway-maven-plugin:repair -Dflyway.url=jdbc:mysql://localhost:3306/ses_manager_db -Dflyway.user=root -Dflyway.password=123456`
4. **Schema alignment**: start the app and check that `LegacyDatabaseFlywayCallback` finished any schema compensations (e.g. adding missing columns).
5. **Login test**: confirm the app starts and you can log in.

## Dev seed scripts (`db/migration-dev`)

The `dev` profile also applies `db/migration-dev`. It shares one version space with `db/migration` (`MigrationScriptIntegrityTest` checks the merged set against the locations in `application-dev.yml`), so give a dev seed a version `db/migration` will never use. `migration-dev/V172_1` gives the V145 AI-recommendation sample run its tenant before `V173` requires one; without it an empty dev database always stopped at V173. A local database that already failed at V173 keeps V173's first DDL statements (MySQL DDL is not transactional): recreate it empty instead of running `flyway repair`.

## prod-only script

`application-prod.yml` also applies `db/migration-prod/R__update_admin_password_bcrypt.sql`, which rewrites the seeded plaintext `admin123` to its BCrypt hash (prod uses `BCryptPasswordEncoder`; dev/test use `NoOpPasswordEncoder`). Change the admin password right after first login in any real deployment.

## The H2 test schema: two mechanisms to keep in sync

Fast tests use H2 in MySQL mode with Flyway disabled (`spring.flyway.enabled: false`), so plain `mvn test` never runs migration SQL against MySQL; only the `mysql` gate does. When you change the schema, update both:

1. `spring.sql.init.schema-locations` in `src/test/resources/application-test.yml` replays a curated subset of `db/migration` (plus H2 variants under `src/test/resources/sql/` for MySQL-only migrations) to build the schema for `@SpringBootTest`s on the real datasource. `V3` is deliberately left out because it duplicated V1's columns. A non-idempotent migration fails *here*, at context init, even if it is fine on a baselined prod.
2. `@Sql("/sql/engineer-schema-h2.sql")` is a hand-maintained consolidated H2 schema for tests that need a fuller or isolated schema. **Add new columns and tables here too**, or MyBatis-Plus's generated `SELECT` (which lists every entity column) fails with "Unknown column".
