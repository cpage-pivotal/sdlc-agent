---
title: Keep the workshop in PostgreSQL
labels: enhancement,medium
---
The wishlists disappear every time the page is reloaded. Keep them in a PostgreSQL database instead of in the page.

**What we want**
- The server gets a small JSON API for the children, the toys and the wishes, backed by PostgreSQL (connection from `DATABASE_URL`).
- The Angular app loads its data from that API instead of from the seed data in the services.
- The starting data is loaded into an empty database when the server starts.

**Done when**
- The app shows the same children, toys and wishes as today, and they come from the database.
