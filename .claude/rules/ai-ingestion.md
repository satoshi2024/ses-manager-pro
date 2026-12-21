---
paths:
  - "src/main/java/com/ses/service/ai/**"
  - "src/main/java/com/ses/service/resume/**"
  - "src/main/java/com/ses/**/*Ingestion*"
  - "src/main/java/com/ses/**/*ParseService*"
  - "src/main/java/com/ses/**/Document*Extractor.java"
  - "src/main/java/com/ses/config/Ai*.java"
  - "src/main/java/com/ses/controller/api/Ai*"
  - "src/test/java/com/ses/service/ai/**"
---

# AI providers and the ingestion-job pattern

## AI providers

- `ai.provider` in `application.yml` defaults to `rule` (#724 AI-01: rule-based matching, nothing sent outside). The provider names are fixed in `AiProviderRegistry`: `mock` (tests only; `AiProductionSafetyValidator` warns at prod startup), `rule`, `gemini`, `openai-compatible`. An unregistered value is rejected, never silently replaced by mock.
- External providers (`gemini` / `openai-compatible`) also need the per-use-case `ai.ordinary-external-send.*` permits (#657) before anything is sent. Settings: `config/AiConfig.java` (`ai.api-key`, `ai.api-url`, `ai.model`).
- `AiTextService` is the main abstraction. `RuleAiTextServiceImpl`, `GeminiTextServiceImpl` and `OpenAiCompatibleTextServiceImpl` each carry `@ConditionalOnProperty(name = "ai.provider", havingValue = "...")`; `MockAiTextServiceImpl` uses an `@ConditionalOnExpression` that excludes every other provider.
- **Invariant: for any provider value exactly one `AiTextService` bean resolves** (otherwise `@SpringBootTest` and profile switches fail with duplicate or missing beans). To add a provider: register it in `AiProviderRegistry` (an external one must be `localOnly = false`, so the external-send controls apply), give its implementation `@ConditionalOnProperty(havingValue = ...)`, and add its name to the mock's exclusion expression.
- Proposal drafts are external-provider only (#724 AI-02): with a local provider the API returns 503 `error.ai.mockUnavailable` and the kanban hides the button. `MockAiResponses` must never return a fabricated proposal draft.

## Personal data in prompts (A8-01/A8-02)

- Don't inject raw personal data (names, contact details) into prompts sent to an LLM. Mask it (e.g. initials) or sanitize it in the AI service layer. The exception is AI features whose purpose is to extract that data, such as the ingestion parsers.
- Make sure data past its retention period (`app.resume.retention-days`) is logically deleted and purged.

## The ingestion-job pattern (FR-01 / FR-08 / `skillsheet-ingestion`)

- All three share one shape: upload/paste → `DocumentTextExtractor` → `*ParseService` (AI, with a deterministic mock) → a job row with status `取込待ち→抽出中→要確認→確定済/却下/失敗` → human review → entity creation. Copy an existing one rather than inventing a new flow.
- `@Async` parse is invoked through `ObjectProvider` self-injection, never a direct self-call (which would bypass the proxy).
- Status transitions are CAS updates, so a double confirm returns 409.
- A parse that dies with any `Throwable` (including `StackOverflowError`) marks the job `失敗`, and a job stuck in `抽出中` for over 10 minutes can be re-parsed.
- `extracted_text` holds personal data and is purged by `ResumeRetentionCleanupServiceImpl` after `app.resume.retention-days`.

## Skill-sheet parsing without AI

- The non-AI parser is `RuleBasedResumeParseServiceImpl` (not a mock). xlsx/xls, ruled PDFs and docx are parsed from the cell grid (`service/resume/parse`: legend-driven skill matrix, career table, labelled profile fields) via `ResumeParseService.parseDocument`. Formats without a grid (unruled PDF, unreadable docx, plain text) fall back to the extracted text split into rows/columns; a runtime failure in grid parsing also falls back to text parsing, with a warning.
- Guessed, corrected or unread values are recorded as `FieldNote`s (INFERRED/CORRECTED/UNREAD, with the raw text and cell location), not just `warnings`. The server refuses to confirm while an INFERRED/CORRECTED note is unconfirmed, checked against the stored parse result as well as the submitted one.
- Employment type has no default: the reviewer must choose it. An unreadable name stays empty.
