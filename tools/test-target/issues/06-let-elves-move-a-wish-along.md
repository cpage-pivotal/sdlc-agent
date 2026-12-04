---
title: Let elves move a wish along
labels: enhancement,large
---
Today wish statuses only change by editing `data.sql`. The elves want to do it from the app.

**What we want**
- On a child's page, each wish has a button to move it to its next status: Requested → Packed → Delivered.
- A delivered wish has no button.
- Packing a wish takes one toy off the shelf (its stock goes down by one). A wish for a toy with no stock left can't be packed, and the page says why.
- After a change, the page shows the new status.
