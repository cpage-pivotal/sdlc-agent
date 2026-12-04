---
title: Keep the workshop in PostgreSQL
labels: enhancement,medium
---
Every restart of the app loses whatever changed, because the workshop lives in an in-memory database. Production should keep its data.

**What we want**
- The app stores the workshop in PostgreSQL, configured from the environment (`SPRING_DATASOURCE_URL`, `_USERNAME`, `_PASSWORD`).
- The schema and the seed data are created on first start only, and kept after that.
- The tests still run without a PostgreSQL server.
