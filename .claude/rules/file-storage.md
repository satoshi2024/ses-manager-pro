---
paths:
  - "src/main/java/com/ses/**/File*"
  - "src/main/java/com/ses/**/*FileReferenceProvider*"
  - "src/main/java/com/ses/**/*Upload*"
  - "src/main/java/com/ses/privacy/production/exportpackage/**"
  - "src/main/java/com/ses/mapper/privacy/PrivacyExportPackageMapper.java"
  - "src/test/java/com/ses/**/File*"
  - "src/test/java/com/ses/**/*PrivacyExportPackage*"
---

# Stored files: registration, quarantine, server-generated kinds

## Storing a file obliges you to register it in two places

Both default to the *unsafe* answer when you forget, and neither failure shows until it bites:

1. **`FileReferenceProvider`.** `FileCleanupScheduler` deletes any file in the upload root that no provider claims. Miss it and live originals are deleted, but only after `cleanup-safety-hours`, so it looks fine in testing. The scan is **non-recursive**, which is the only reason contract PDFs under `uploads/contracts/{id}/` survive without a provider: don't change `Files.list` to `Files.walk` without adding one.
2. **`FileScopeValidationService`** decides who may download a stored name. Its final fallthrough is **deny** (`error.file.unknownReference`), so an unregistered table becomes undownloadable rather than world-readable. FR-01/FR-08 originals are gated on the `project-ingestion` / `bp-availability-ingestion` menu.

## Uploads are quarantine-then-publish; the metadata row makes a file readable

`FileStorageServiceImpl` writes to `uploads/quarantine/`, scans (`FileScanner`: ClamAV in prod, a signature fake elsewhere), and moves the file to `uploads/published/` only on `CLEAN`. `load()` refuses anything without a `t_file_security_metadata` row in `PUBLISHED`+`CLEAN`. Two consequences:

- `FileCleanupServiceImpl` must scan all three directories (root, `quarantine`, `published`).
- **Files that predate this scheme are unreachable until migrated.** `LegacyUploadMigrationService` (run at startup by `LegacyUploadMigrationRunner`, `app.upload.legacy-migration-enabled`) scans root-level files claimed by a provider and publishes the clean ones. If you change the storage layout again, ship the equivalent migration in the same change: a Flyway script cannot move files, so the DDL alone looks complete while every existing download 403s.

## Server-generated file kinds never use the generic file paths

`FileKind.isServerGeneratedOnly()` marks kinds the server writes from DB values instead of accepting as uploads; the only legitimate reader is the feature that made them. Today the only one is `PRIVACY_EXPORT` (the NF07 DSAR disclosure package). The DSAR screens and flow were removed, so no new package is written and nothing reads one; packages made before the removal stay until `PrivacyExportPackagePurger` deletes them after `purge_after`. The mechanism stays for future kinds:

1. **The generic `load` and `rescan` refuse them (403) for every role**, judged by the metadata row's `file_kind`. `FileScopeValidationService` refuses the name even earlier (package rows in every tenant; `PRIVACY_EXPORT` metadata in the caller's tenant only, so the lookup can use `uk_file_security_stored_name`; another tenant's metadata is unreadable anyway because `load`/`rescan` resolve metadata per tenant and refuse when it is missing). *Why:* `/api/files/**` authorizes by business-table ownership, which a package does not have, so the generic path would hand a subject's whole record set to anyone who learned the stored name. Guards: `FileStorageServiceImplTest#load_汎用の取得と再scanはserver生成の種別を開かず専用の経路だけが読める`, `FileStorageServiceImplTest#load_他tenantのmetadataだけを持つ保存名は照会者のtenantでは汎用の取得も再scanも開かない`, `FileScopeValidationServiceTest#DSARの開示packageは営業_要員_HR_管理者_privacy_adminの誰が汎用経路で求めても拒否し業務表を見ない`.
2. **Read them only through `FileStorageService.loadServerGenerated(name, kind)`**, which requires the metadata's kind to equal the requested kind (no caller remains since the DSAR flow was removed). *Why:* the dedicated path is where the feature re-checks its own approval, content hash and audit, and the kind match keeps one server-generated feature from opening another's files. Guard: the first `FileStorageServiceImplTest` case above (a non-matching kind is 403).
3. **A scan failure keeps no file.** `store` writes the rejection to the metadata row (`scan_status`, `rejection_reason`, `scanner_version`), deletes the quarantine and any published copy, and logically deletes the row, unlike uploads, which stay in quarantine for a rescan. *Why:* the content can be regenerated from the DB, rescan is refused anyway, and a kept copy would sit outside the feature's retention. An INFECTED verdict therefore means the source records contain the signature: investigate them, not quarantine (`deploy-runbook.md` §4.4 D14). Guard: `FileStorageServiceImplTest#store_server生成の種別はscanできなければ実体を残さずmetadataを論理削除する`.
4. **Adding a server-generated kind takes five registrations, not one:**
   - (a) Return `true` from `FileKind.isServerGeneratedOnly()`. This alone makes `FileApiController` refuse it as an upload kind and makes `store`/`load`/`rescan` apply rules 1–3. Guard: `FileApiControllerTest#server生成の種別は汎用のuploadで403になり保存しない`.
   - (b) Give it a dedicated reader that calls `loadServerGenerated`.
   - (c) Add its owning table to the early refusal in `FileScopeValidationService` (the DSAR query `PrivacyExportPackageMapper.countByStoredNames` hard-codes `'PRIVACY_EXPORT'`).
   - (d) Claim its live names in a `FileReferenceProvider` (DSAR: `PrivacyExportPackageFileReferenceProvider`).
   - (e) Sweep files whose owning row was never written (DSAR: `PrivacyExportPackageMapper.selectOrphanFiles`, also hard-coded to the kind). Compute the grace cutoff from `MyBatisPlusConfig.AutoFillMetaObjectHandler.rowTimestamp(clock)` and pass it as a parameter, never `LOCALTIMESTAMP`: `created_at` is written in the JVM zone, and a JVM in UTC would make the grace negative. Guard: `PrivacyExportPackagePurgerTest#孤児の猶予はcreated_atを書いた時計で数えJVMの時刻帯がUTCでも東京でも保存直後の実体を消さない`.

   *Why:* the enum flag covers only the storage layer. The scope validator, the reference provider and the sweep are per-kind queries; missing one leaves the name reachable through `/api/files/**`, deleted while live, or never cleaned up.

## Held files

`PrivacyHoldFileReferenceProvider` (D10) adds references for held subjects so the orphan sweep keeps their files; see `.claude/rules/privacy-snf.md`.
