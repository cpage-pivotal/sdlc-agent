---
title: JSON feed for the sleigh-loading team
labels: enhancement,medium
---
The sleigh-loading team is building a dashboard and needs the delivery list as JSON.

**What we want**
- `GET /api/deliveries` returns every wish that is packed and not yet delivered: the toy, the child's name and the city to deliver to.
- Grouped or sorted by city, so the sleigh can be loaded in route order.
- Naughty children never appear in it.
