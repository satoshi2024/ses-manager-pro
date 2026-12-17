# 17specコピー用対話索引

> **読み方（2026-12-17）**: 本書が参照する `jp-pint-digital-invoice`・`data-migration-import-center`・`customer-success-service-desk`・`integration-hub-public-api` の仕様書フォルダは、機能の撤去（PR #695、2026-12-16）に伴い `.kiro/specs/` から削除した。本書のそれらに関する記述は当時の記録で、今の仕様ではない。

各 `.txt` は説明やMarkdown fenceを含まない。そのまま全選択して新しいAI対話へ貼り付ける。
通常はSxxを実装対話へ渡し、spec完了後に対応するRxxを別のReview対話へ渡す。T001は対象外。

| # | spec | 着手対話 | Review対話 | 残task |
|---:|---|---|---|---:|
| 1 | `multi-company-tenant-isolation` | [S01](S01__multi-company-tenant-isolation__start.txt) | [R01](R01__multi-company-tenant-isolation__review.txt) | 6 |
| 2 | `organization-management-accounting` | [S02](S02__organization-management-accounting__start.txt) | [R02](R02__organization-management-accounting__review.txt) | 6 |
| 3 | `enterprise-identity-security` | [S03](S03__enterprise-identity-security__start.txt) | [R03](R03__enterprise-identity-security__review.txt) | 7 |
| 4 | `legal-document-ledger-archive` | [S04](S04__legal-document-ledger-archive__start.txt) | [R04](R04__legal-document-ledger-archive__review.txt) | 7 |
| 5 | `productivity-search-saved-view` | [S05](S05__productivity-search-saved-view__start.txt) | [R05](R05__productivity-search-saved-view__review.txt) | 6 |
| 6 | `bp-company-master-procurement-compliance` | [S06](S06__bp-company-master-procurement-compliance__start.txt) | [R06](R06__bp-company-master-procurement-compliance__review.txt) | 7 |
| 7 | `approval-workflow-internal-control` | [S07](S07__approval-workflow-internal-control__start.txt) | [R07](R07__approval-workflow-internal-control__review.txt) | 7 |
| 8 | `crm-contact-opportunity` | [S08](S08__crm-contact-opportunity__start.txt) | [R08](R08__crm-contact-opportunity__review.txt) | 6 |
| 9 | `order-acceptance-workflow` | [S09](S09__order-acceptance-workflow__start.txt) | [R09](R09__order-acceptance-workflow__review.txt) | 6 |
| 10 | `dispatch-outsourcing-compliance-ledger` | [S10](S10__dispatch-outsourcing-compliance-ledger__start.txt) | [R10](R10__dispatch-outsourcing-compliance-ledger__review.txt) | 1 |
| 11 | `attendance-leave-overtime-compliance` | [S11](S11__attendance-leave-overtime-compliance__start.txt) | [R11](R11__attendance-leave-overtime-compliance__review.txt) | 0 |
| 12 | `staffing-capacity-planning` | [S12](S12__staffing-capacity-planning__start.txt) | [R12](R12__staffing-capacity-planning__review.txt) | 6 |
| 13 | `external-customer-bp-portal` | [S13](S13__external-customer-bp-portal__start.txt) | [R13](R13__external-customer-bp-portal__review.txt) | 7 |
| 14 | `engineer-self-service-portal-v2` | [S14](S14__engineer-self-service-portal-v2__start.txt) | [R14](R14__engineer-self-service-portal-v2__review.txt) | 6 |
| 15 | `accounting-payment-integration` | [S15](S15__accounting-payment-integration__start.txt) | [R15](R15__accounting-payment-integration__review.txt) | 8 |
| 16 | `jp-pint-digital-invoice` | [S16](S16__jp-pint-digital-invoice__start.txt) | [R16](R16__jp-pint-digital-invoice__review.txt) | 7 |
| 17 | `ai-feedback-learning` | [S17](S17__ai-feedback-learning__start.txt) | [R17](R17__ai-feedback-learning__review.txt) | 7 |

## 現在の開始位置

- S01/R01はT002〜T007の将来再開用であり、現在はDEFERRED。
- T001は完了済みで、再実行・再Reviewしない。
- G1〜G6は決定済み。最初に使う実装対話はS02。
- 現行S10はT066/R19-P1-01のR21 canonical payload sync docs-only decision delta再Review（authoritative canonical payloadへのrecipient/display/company/config hash同期）とR10 acceptance待ち。R21-P2-02およびP1-02/P1-03/P1-04/P2-01はVERIFIED_CLOSED、P1-01はOPENを維持し、S12はS10/S11双方PASSまでNOT READY。
- 現行migration予約はS10 follow-up V102、S12〜S17 V103〜V108。common V99は永久欠番、V100はmigration-dev実在、common V101は既存用途維持。
