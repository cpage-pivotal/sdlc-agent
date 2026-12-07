---
title: Lowercase toys sort to the bottom of the catalog
labels: bug,small
---
On the toy catalog (`/toys`), "e-reader" and "yo-yo" show up at the very bottom, after "Zebra plush". They should be in alphabetical order with the rest.

**Steps**
1. Open `/toys`.
2. Look at the last rows.

**Expected:** ... Chemistry set, e-reader, Kite, ... Wooden train, yo-yo, Zebra plush.
**Actual:** ... Wooden train, Zebra plush, e-reader, yo-yo.

Names should keep their own capitalisation on the page.
