---
paths:
  - "src/main/resources/application*.yml"
  - "src/main/java/com/ses/mapper/**"
  - "src/main/java/com/ses/**/*Dashboard*"
  - "src/main/java/com/ses/**/*Export*"
  - "src/main/java/com/ses/common/util/PageUtils.java"
---

# Capacity and concurrency

The app is a single-process Spring Boot server with **no cache layer, no session store and no read replica**. Before promising a concurrency number, know where the ceiling is, in this order:

1. **DB connection pool** (`spring.datasource.hikari.maximum-pool-size`, default 20, env `DB_POOL_SIZE`). This is the real limit, not Tomcat's thread count. A request holds its connection for the whole transaction, and read-heavy screens issue many queries each: `DashboardService.getSummary` alone runs ~17, several of which load whole tables (all engineers, all contracts). Concurrency far above the pool size just queues until `connection-timeout` and then 500s. **Raising the pool is not the fix**: past roughly `DB cores × 2` it gets slower, not faster. The fix is fewer queries per request and caching.
2. **Tomcat threads** (`server.tomcat.threads.max`, default 200, env `TOMCAT_MAX_THREADS`), then `accept-count` (100). Beyond that, connections are refused at the socket.
3. **Sessions are in memory.** There is no Spring Session/Redis dependency, so scaling out needs sticky sessions, and a restart logs everyone out.
4. **Unbounded exports.** `/api/engineers/export` and `/api/contracts/export` build the whole result set in memory with no paging; concurrent exports on a large tenant are an OOM risk.
5. **Page sizes must be clamped.** Use `PageUtils.safePage` in every list endpoint. `PaginationInnerInterceptor.setMaxLimit(1000)` only protects queries that go through MyBatis-Plus paging; hand-written `LIMIT/OFFSET` (e.g. `NotificationMapper.selectPageForUser`) bypasses it and must normalize the size itself.

Scaling meaningfully past a few dozen concurrent active users needs work this codebase has not done yet: caching the dashboard aggregates, externalizing sessions, and read replicas or narrower queries. Treat those as design changes, not config tuning.
