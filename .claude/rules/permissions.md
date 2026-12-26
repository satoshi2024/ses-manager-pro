---
paths:
  - "src/main/java/com/ses/config/SecurityConfig.java"
  - "src/main/java/com/ses/config/MenuPermissionFilter.java"
  - "src/main/java/com/ses/config/GlobalControllerAdvice.java"
  - "src/main/java/com/ses/service/security/**"
  - "src/main/java/com/ses/controller/api/**"
  - "src/main/java/com/ses/**/*RoleMenu*"
  - "src/main/java/com/ses/**/*PermissionGroup*"
  - "src/main/resources/templates/layout/sidebar.html"
  - "src/main/resources/templates/user/**"
  - "src/test/java/com/ses/service/security/**"
---

# Users, menus and action permissions

Spec: `.kiro/specs/user-account-management/` (requirements / design / tasks). The short form of the API-root rule is in the root `CLAUDE.md` / `AGENTS.md`.

## Account CRUD (admin only)

`controller/api/UserApiController` (`/api/users`) + `controller/page/UserPageController` (`/user/list`) + `templates/user/list.html` + `static/js/modules/user.js`, following the standard `Engineer`/`Customer` CRUD pattern.

- Passwords are stripped from list/detail responses. On update an empty password keeps the existing one (relies on MyBatis-Plus `update-strategy: not_null`). `UserApiController` always calls `passwordEncoder.encode(...)` before saving, so switching the profile-dependent encoder needs no code change.
- Guards: a user cannot delete or disable themselves, nor change their own role (prevents self-lockout). A duplicate `username` is checked before insert/update.
- **Every user must have a permission group.** `UserApiController` assigns the role's default group on create and re-assigns it on role change; V64/V66 backfilled existing rows. A user without a group falls back to `legacyRoleAllows`, which no admin can edit, so a missing assignment is a permission bug, not a default.

## Role → menu permissions

- Two tables: `m_menu` (`menu_key` / `path_prefix` / `api_prefix`) and `t_role_menu` (`role` × `menu_id`), seeded in `db/migration/V2__init_master_data.sql` (admin = all menus; other roles = everything except `user`).
- `controller/api/RoleMenuApiController` (`/api/role-menus`) reads/replaces a role's allowed menus; the replace is `@Transactional`. The permissions UI is the second tab of `templates/user/list.html`.
- **Hard admin-only boundary:** independent of the dynamic filter, `SecurityConfig` statically restricts `/user/**`, `/api/users/**` and `/api/role-menus/**` to `hasRole("管理者")`.

## Enforcement layers

1. **Sidebar:** `config/GlobalControllerAdvice` puts `allowedMenus` (the current role's allowed `menu_key`s) into every page model, and `layout/sidebar.html` shows each `<li>` only via `th:if="${allowedMenus.contains('...')}"`.
   - **"Can this user open this screen?" has one answer: `service/security/MenuAccessService`** (#1509). It combines the menu grant, the page's action permission and the `SecurityConfig` role rule (asked through `WebInvocationPrivilegeEvaluator`, so there is no second table to keep in sync). Use `canOpenPath` for links and server-built URLs instead of writing another check. The permissions tab disables menus whose screen the role can never open (`GET /api/role-menus/unopenable`); `compliance-gate` is the exception because its approval API needs the grant (#637). Guard: `SidebarMenuEntranceMySqlTest` (every menu × every role).
2. **URL/API:** `config/MenuPermissionFilter` (an `OncePerRequestFilter`, added to the Spring Security chain with `addFilterAfter(...)` in `SecurityConfig`) matches the request URI against `m_menu.path_prefix`/`api_prefix` (longest match wins) and returns 403 (JSON for `/api/**`, `sendError` → the unified error page for pages) when the role lacks the menu.
   - **`管理者` bypasses the menu check** (superuser), so admins can never lock themselves out via the permission settings. But the bypass comes *after* action-key resolution, so admins are denied too whenever the action key resolves to `null`: an `/api/**` root not registered in `ActionPermissionResolver`, or a page whose longest-matching `m_menu` row has an `api_prefix` whose root is not registered. That `api_prefix` fallback applies only to pages absent from the static `resolvePageAction` / `pageResource` mapping; mapped pages use the mapping. The fallback case was the original CRM-R2-P1-01 defect.
   - Both `GlobalControllerAdvice` and `MenuPermissionFilter` get their beans via `ObjectProvider` and fall back (empty menus / allow-through) when unavailable, so `@WebMvcTest` slices and H2 schemas without `m_menu`/`t_role_menu` still work.
3. **Action permissions.** `MenuPermissionFilter` also asks `AuthorizationService.isAllowed` for an action key derived by `service/security/ActionPermissionResolver`: the URI root is looked up in its explicit `RESOURCE_NAMES` registry (`/api/quotations` → resource `quotation`) and the HTTP method supplies the verb (`GET` → `quotation.view`, `DELETE /api/engineers/1` → `engineer.delete`).

## Action permissions are never a per-action allow-list

The set of action keys grows every time a controller or method is added, so *any* attempt to enumerate the permitted keys per role silently 403s the ones not enumerated. That happened once: V64 seeded per-role allow-lists and broke 営業/HR on the dashboard, analytics, quotations, work records and every `.delete`. The model since V66/V66_1 is **resource wildcard + deny**:

- `role-admin` holds the global baseline `action_key='*'`. V66_1 removed `*` from the non-admin default groups (`role-sales` / `role-hr` / `role-manager`) and replaced it with **one wildcard per known resource** (`dashboard.*`, `contract.*`, …), so an unknown action is denied for them (fail-closed). `role-member` holds only the self-service keys (`my.*` etc.).
- `t_permission_group_action.deny_flag = 1` is evaluated before allow rows. V66 denies include `user.*`, `permission.manage`, `audit.security.view`, `file.scan.retry`, `payroll.view` except HR, and `contract.cost.view` for HR; V110 adds `identity-provider.*` and `system-config.*`. Since V66_1 removed the non-admin global wildcard, deny rows for actions with no remaining grant are defense in depth; a deny still actively subtracts a sub-action from a resource wildcard the group holds.
- Independently of group rows, `AuthorizationServiceImpl.isAdminOnlyAction` first refuses exact `ADMIN_ONLY_ACTIONS` matches and action keys starting with `user.`, `identity-provider.` or `system-config.` for every non-admin role. The prefix checks are code in that method, not an enumeration of child actions in the constant.
- `AuthorizationServiceImpl.isAllowed` short-circuits `管理者` to allowed for every action except `one-on-one.confidential` (and `privacy.*`). For those, the group allow evaluation excludes the global `'*'`, so a plain `role-admin` admin cannot read 1on1 confidential notes; only HR (by role) and an admin with an explicit `one-on-one.confidential` grant can (`one-on-one.*` does not count).
- `legacyRoleAllows` (only for users with no group) lets 営業/HR/マネージャー through for any action `ActionPermissionResolver.isKnownAction` accepts, minus the same sensitive rules, and denies unknown actions.
- Guard: `ActionPermissionMatrixTest` (including "unknown actions are denied for grouped and legacy users"). If you find yourself editing its `BUSINESS_ACTIONS` list to make a new endpoint pass, the seed or the fallback has regressed to an allow-list. One resource-wildcard row per new root is not an allow-list; listing `quotation.view`, `quotation.delete`, … per role is.

## Adding an API root: three changes in the same commit

1. **Register the root in `ActionPermissionResolver.RESOURCE_NAMES`.** Otherwise `resolve()` returns `null` and `MenuPermissionFilter` 403s the whole root for every role, admins included, plus any page that falls back to that menu's `api_prefix` because its path is absent from the static page mapping (the "CRM-R2-P1-01 trap"; see the comments in `RESOURCE_NAMES`).
2. **A new migration seeding `<resource>.*` (`deny_flag = 0`)** for each non-admin default group that should reach it, matching the menu grant. Precedents: V74 (`crm.*`), V75 (`approval.*`), V149 (`copilot.*`). Without it, group-assigned non-admins get 403 while the admin you test with works, so the gap is easy to miss.
3. **If the root has a screen, the `m_menu` row (`path_prefix` / `api_prefix`) and its `t_role_menu` grants** in the same migration (V149 adds all three together).

For an ordinary root whose paths are all covered by its own menu, `legacyRoleAllows` follows `isKnownAction` once (1) is done. Nested paths and alias roots need the review below.

## Keeping a root away from some roles

- **No deny row is needed for group-assigned roles:** just don't seed `<resource>.*` for those groups. Since V66_1 they have no global `*`, so an unseeded resource is denied. This covers the group-assigned users in the V74 `crm.*` / `bp-company.*`, V149 `copilot.*` and V105 `expense-request.*` examples.
- **Users without a group are protected by the menu layer only according to the longest-matching menu**; root-level coverage is not enough. Paths nested under another menu (`/api/customers/{id}/contacts` or `/api/customers/{id}/timeline` resolve to `crm.*` but sit under the customer menu) and alias roots with no menu (`/api/bp-affiliations` resolves to `bp-company`) need explicit `legacyRoleAllows` restrictions when their roles must be limited. The fallback does not supply these exclusions, which is another reason a missing group assignment is a permission defect.
- A deny with a matching legacy rule can carve a sub-action out of a granted resource wildcard, as for `payroll.view`: V66_1 grants `payroll.*` to the three internal groups, V66 denies `payroll.view` for `role-sales` / `role-manager`, and legacy limits it to HR. The older broad V66 denies remain defense in depth.
