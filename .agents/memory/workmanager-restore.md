---
name: WorkManager restore quirk
description: Why restoring a saved report job must query WorkManager directly instead of waiting on LiveData.
---

`getWorkInfoByIdLiveData` never emits `null` for an unknown or pruned work ID
(its deduped mapping swallows the initial null). Waiting on it for a missing job
leaves the UI "restoring" forever.

**Why:** This caused the Seal screen to stay stuck after the user emptied the vault.

**How to apply:** On launch, check `getWorkInfoById(id).get()` off the main thread
before restoring busy state; clear the saved job marker when it is null or finished.
