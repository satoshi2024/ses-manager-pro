---
paths:
  - "src/main/resources/templates/**"
  - "src/main/resources/static/**"
  - "src/main/java/com/ses/controller/page/**"
  - "src/test/resources/js/**"
  - "src/test/java/com/ses/web/**"
---

# Frontend structure and conventions

No SPA framework, no bundler. Each feature page is `templates/<area>/list.html` (plus occasional `form.html`/`detail.html`) using the Thymeleaf Layout Dialect against `templates/layout/base.html`, which pulls in `layout/header.html` and `layout/sidebar.html` as fragments and loads Bootstrap 5, SweetAlert2, Chart.js and `common.js`. Page behavior lives in one JS file per area, `static/js/modules/<area>.js`, loaded via the `page-js` slot.

## Layout fragments

`layout/base.html` offers exactly three `layout:fragment` slots:
- `content`: the main page body.
- `page-css`: page-specific `<style>` or `<link rel="stylesheet">`.
- `page-js`: page-specific `<script>` tags. Don't use generic names like `scripts`.

## Module JS conventions

Follow these when adding a CRUD screen (`engineer.js`, `customer.js`, `project.js`, `contract.js`, `proposal-kanban.js`, `email-template.js`, …) rather than inventing a new pattern:
- List/search/pagination via `$.ajax` GET to `/api/<area>`, re-rendered into a table.
- Create/edit share one Bootstrap modal per area (`#<area>Modal`). `save<Area>()` POSTs or PUTs, then on `res.code === 200` calls `bootstrap.Modal.getInstance(...).hide()` and shows a success toast via the global `Toast` (`window.Toast = SES.toast`, defined in `common.js`).
- Delete confirms via SweetAlert2 (`Swal.fire({...}).then(...)`) before the DELETE request.
- `common.js` (`SES` global) also owns the sidebar toggle, header clock, Bootstrap tooltip init, the notification bell (`SES.notification.load()`, polls `/api/notifications`), and a global jQuery `ajaxSetup complete` handler that detects session expiry (an HTML response where JSON was expected) and redirects to `/login`.
- **A link or button that moves to another screen is shown only when `SES.menu.can('<menu key>')` is true** (in templates, test the same key against the allowed menus). Otherwise the viewer gets a link that 403s once an admin removes that menu (#1508). Keep the name or number as plain text when the link goes away. URLs built on the server (documents, approvals, notifications) use `MenuAccessService` for the same decision (#1509); do not write a second rule. Guard: `PermissionLinksJsTest`.

## Every asset is served from this app

No CDN, no web fonts, no external host of any kind. Libraries live in `static/lib/` (Bootstrap, Bootstrap Icons + its woff/woff2, jQuery, SweetAlert2, Chart.js + date-fns adapter, SortableJS, DOMPurify, frappe-gantt, marked) and are referenced as `/lib/...`, which `SecurityConfig` already `permitAll()`s.
- *Why:* Japanese corporate networks routinely block these domains, and jQuery or Bootstrap failing to load doesn't degrade the page, it makes the whole system unusable (blank lists, modals that never open).
- Web fonts were removed rather than vendored (Noto Sans JP/SC/KR at four weights would be ~15 MB with no build step to subset it), so `--ses-font-sans` in `common.css` is an OS-native CJK stack. Use that variable rather than naming fonts inline.
- Guard: `StaticAssetLocalityTest` fails on any external `src`/`href` in a template **and** on any `@import`/`url()` to an external host in `static/css`. The second check exists because `common.css` once had an `@import` of Google Fonts that a template-only scan could not see, and a CSS `@import` blocks first paint until the connection times out.

## Filter panels collapse on phones, generically

All list screens share the same markup (`.card > .card-body > form#searchForm`), so `SES.filterPanel` in `common.js` finds it and injects the toggle bar. Don't hand-roll one per template, and keep that structure when adding a list screen. Visibility is decided entirely by the `max-width: 768px` block in `common.css`; the JS only writes `data-filter-collapsed` on the card. Above the breakpoint the attribute is ignored, so the panel is always open on desktop and rotating a phone needs no resize listener. The badge showing how many filters are active is load-bearing: collapsed filters are otherwise invisible, and a user who forgot a filter will report the list as missing records.

## Values in HTML attributes built by JS

Free text never goes into an attribute unescaped: pass it through `SES.escapeHtml`, or better, put only the row id in the attribute and look the value up in the loaded list. Guard: `JsAttributeEscapeTest` (add a field to its allow-list only when the server type or validation fixes its shape). Inside inline `onclick` JS strings HTML escaping does not protect, and the guard does not check that; pass an id instead.

## Input suggestions never use `<datalist>`

Type-ahead inputs declare `data-suggest="<key>"` and are wired by `SES.autocomplete` in `common.js`: `bind()` for the shared `/api/autocomplete/*` sources, `attach(input, {items})` for a page-local source such as the station list in `engineer.js`.
- *Why native `datalist` was removed:* it shows suggestions that don't start with what was typed. Chrome/Edge match the option's **label text** as well as its `value` (the 最寄り駅 list carried 「都道府県 路線」 as the label, so typing 「東」 surfaced every station on 東海道本線 and in 東京都), and its filtering is substring-based in source order rather than prefix-first.
- `SES.autocomplete.match` fixes the caliber: match **the value only**, rank 完全一致 → 前方一致 → 部分一致, and normalize both sides (NFKC, case, カタカナ→ひらがな, spaces/中黒) so 「ＪＲ」/「JR」 and 「トウキョウ」/「とうきょう」 agree. Labels are display-only.
- Guard: `AutocompleteSuggestMatchTest` (Node.js; skips without `node`) runs the matcher against the real station data (over 8,000 entries) and fails if a suggestion no longer starts with the typed text.

## Translations in templates and JS

See `.claude/rules/i18n.md`.
