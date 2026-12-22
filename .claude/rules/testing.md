---
paths:
  - "src/test/**"
  - "scripts/**"
  - "pom.xml"
  - ".github/**"
  - "ops/backup/tests/**"
---

# Test gates and test infrastructure

## The gates (CI and `scripts/verify-like-ci.*` run the same ones)

The gates are the default fast suite, `-Pmysql-tests` and `-Pperformance-tests`. CI runs them as parallel jobs (the fast suite in two: shard 1 runs the classes matching `scripts/test-suites/fast-shard-1.txt`, shard 2 runs all the others, so a new test class needs no registration; `FastTestShardDefinitionTest` guards that shape); the local script runs them one after another and then the backup integration gate. Docker and Node are checked before the local run starts, so a missing capability fails fast instead of silently reducing coverage. **The CI contract is zero skipped tests across all three gates.** `clean` is required because the migration integrity tests read copied classpath resources.

1. **The fast suite runs on H2.** It is kept for business/service/controller regression speed. It is not evidence of MySQL dialect compatibility.
2. **MySQL is a separate required gate.** Every Testcontainers class carries `@Tag("mysql")`, and CI runs `-Pmysql-tests` with Docker required and zero skips. The tag is an explicit selection, not an environment-dependent skip: whether Docker is available no longer changes what plain `mvn test` means. The profile stays sequential, because in-JVM Testcontainers parallelism can corrupt per-class Surefire report attribution. CI parallelizes safely with eight isolated jobs defined by `scripts/test-suites/mysql-shard-{1..8}.txt`, and `MySqlTestShardInventoryTest` fails when a tagged test is missing from those lists or listed twice. The containers are disposable tmpfs-backed MySQL 8, and the gate covers dialect, migration ordering, locking and concurrency.
3. **Surefire `<runOrder>` is `random`.** Since surefire 3.6 this also shuffles the method order inside each class. Reproduce an order with `-Dsurefire.runOrder.random.seed=N`. Isolation never comes from a fixed order: H2 tests use `@Transactional` rollback (or explicit cleanup) and never read rows a test did not insert; concurrency and locking tests use `@Tag("mysql")` with Testcontainers.
4. **Schedulers are disabled in the test profile.** Scheduler tests invoke their target path explicitly; background cron jobs must not mutate the shared test DB.
5. **Timezone, locale and encoding are pinned** to `Asia/Tokyo`, `ja_JP` and UTF-8. CI runs Temurin 21; `<java.version>17</java.version>` is the bytecode target.
6. **Node-based tests** (`JsSyntaxCheckTest`, `AutocompleteSuggestMatchTest`) `assumeTrue` that Node is on the PATH and skip otherwise. That is compatible with the zero-skip contract only because CI and `verify-like-ci` require Node; a plain local `mvn test` without Node skips them.

## The Docker-free last line of defence

These hold in every environment, so extend them rather than relying on a Testcontainers run:

- `MigrationScriptIntegrityTest`: duplicate migration versions and empty scripts.
- `MessageBundleConsistencyTest`: key parity across the four `messages*.properties`, no duplicate keys, matching `{0}` placeholders, no stray bundle files, and (`testTemplateMessageKeysExist`) that every `#{...}` a template references exists. The last one matters because `spring.messages.use-code-as-default-message: true` renders a missing key as its raw name instead of throwing.

## The MySQL test image

- It is defined once, in `src/test/java/com/ses/test/MySqlTestImages.java`: MySQL 8.4.13 pinned by digest (`DEFAULT_IMAGE` = `mysql@sha256:a81d0439…0902`). Production runs MySQL 8.4 LTS; its exact patch version is still the DBA's decision (DBA-4). It is pinned by digest because Docker Hub re-pointed the `mysql:8.4.13` tag to another build on 2026-11-24, after Oracle released 8.4.13.1. The constant carries no tag because Testcontainers 1.20.6 rejects `tag@digest`; Docker/compose files use `DEFAULT_IMAGE_WITH_TAG` (`mysql:8.4.13@sha256:…`).
- The CI `mysql-test` shards run on that default without overriding it. Their evidence step reads the digest from the source and fails if the pulled image's digest differs or any other MySQL image was pulled. The CI `backup-integration` job runs the same server build: `ops/backup/tests/docker-compose.integration.yml` pins the same digest (`MySqlTestImagesTest` asserts the two are identical and rejects any other MySQL image there), and the backup tool image installs the 8.4.13.1 client (the 8.4.13 client was removed from Oracle's APT repository). **When the image changes, change the constant, the compose file and the offline simulation together.**
- A host that only has 8.0 images can override the image with `-Dses.test.mysql.image=mysql:8.0.36` or env `SES_TEST_MYSQL_IMAGE`. `verify-like-ci.sh` forwards `-D` arguments; `verify-like-ci.ps1` rejects them, so use the env var there. Such a run is an 8.0 regression check, not 8.4 evidence. `FlywayProdFreshInstallMySqlTest` honours the older `-Dses.flyway.fresh-install.mysql-image` first.
- Build containers only as `new MySQLContainer<>(MySqlTestImages.image())`, or from a variable assigned only from it. `MySqlTestImagesTest` scans `src/test/java` structurally and rejects: any other constructor argument; the no-arg constructor (Testcontainers 1.20.6 defaults to `mysql:5.7.34`); string literals and text-block lines that start with a MySQL image reference (`mysql:`/`mysql@`, optionally `docker.io/library/`); concatenation onto `"mysql"`; `String.format`/`formatted` with a `"mysql…"` argument; `DockerImageName.parse/of("mysql…")`; `asCompatibleSubstituteFor`; and `MySQLContainer.NAME/IMAGE/DEFAULT_TAG`. It also rejects image overrides in the workflow, in `scripts/` and in `pom.xml`. It is a source scan, so an image assembled some other way (e.g. read from another system property) is not caught.
