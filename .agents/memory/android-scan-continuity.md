---
name: Android scan continuity
description: User's requirements for visible OCR progress, background reports and vault delivery.
---

The user wants Android to show the current page and OCR progress like the
website. They must be able to close the app while a report continues, receive
a completion notification when allowed, and find the finished report in the
vault automatically. Rotating the phone must not stop the scan.

**Why:** The user reported that Android gave no page-level progress and that
turning the phone sideways stopped the apparent scan.

**How to apply:** Preserve scan ownership independently of the visible screen
and reconnect the UI to the same work. Do not equate ordinary backgrounding
with Android force-stop, and do not promise that force-stopped work keeps
running. Host tests do not establish physical Samsung lifecycle or OCR parity.
