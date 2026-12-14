# B2-4 Progress

## Project identity
- Repository: `ba4679731-dot/arabic-keyboard1`
- Active branch: `phase8_3-b2-4-drafts-session`
- Baseline: `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`
- Tested implementation HEAD for W1 closure: `0b730e5dd64d2a71ce81d9dc32e2046e15b550f1`
- Comparison from baseline to that tested HEAD: **58 commits ahead, 0 behind**.
- `main` is not modified; no replacement branch exists.
- This entry records the verified W1 acceptance run. W2 remains open; B2-4 is not complete.

## Current phase status
B2-4 is **not complete**. W1 is closed as technically accepted on the tested HEAD below. W2 implementation is wired but its focused behavioral acceptance is still pending. W3 has not been started as a new work unit. No B2-5 work has started.

## Latest verified CI at the W1 acceptance HEAD
Workflow run [49233046146](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49233046146), commit `0b730e5dd64d2a71ce81d9dc32e2046e15b550f1`:
- Build debug APK: **success**; APK verification and upload steps succeeded.
- JVM: **1182 tests, 1182 passed, 0 failures**.
- Instrumentation API 29: **71 tests, 71 passed, 0 failures**.
- Instrumentation API 30: **71 tests, 71 passed, 0 failures**.
- All three Actions jobs completed successfully.

Earlier W1 verification runs:
- [49230793996](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49230793996## W1 — editor / coordinator integration
Status: **closed for technical acceptance** on tested HEAD `0b730e5dd64d2a71ce81d9dc32e2046e15b550f1`.

Implemented and verified:
- Stable `ClipEditSession.sessionId` retained across configuration changes.
- `ClipDraftCoordinator` uses weak editor-controller references and enforces one active owner per `clipId`.
- Text, cursor/selection and first-tap changes publish snapshots; programmatic restoration suppresses false updates.
- Autosave uses the existing `clip-io` executor, captures snapshot and generation together, serializes writes, waits one second after quiet, and exercises the five-second maximum-interval target during continuous input.
- Protected editor sessions bypass the legacy plaintext draft writer.
- Protected-session encrypted restoration is wired after migration/authentication; protected sessions including `NEW_CLIP` bypass legacy plaintext reads.
- Persisted generation seeds a newly created editor session.
- Explicit discard is queued after prior writes; switching clips recalculates protection and waits for migration readiness.
- Protected editor state is not serialized into `Bundle`; intents carry the clip ID, not draft text.

Focused instrumentation coverage added/verified in `VaultManagerInstrumentedTest`:
1. `coordinatorRejectsASecondEditorOwnerForTheSameClip` — second editor cannot take ownership.
2. `coordinatorAutosavesOnlyAfterTheQuietPeriod` — save does not happen at 450ms and does commit after the quiet period; saved generation and selection are checked.
3. `coordinatorAutosavesDuringContinuousInputAtTheFiveSecondTarget` — saves while updates continue, then final flush preserves the latest text and cursor.
4. `overlappingFlushRequestsAreSerializedAndOlderGenerationCannotWin` — queued flushes complete, newest generation/text/selection win.
5. `coordinatorRestoresEncryptedDraftOnlyWithTheAuthenticatedSession` — restore verifies text, selection, generation and focus/IME exclusion.
6. `newClipUsesTheSameEncryptedDraftCoordinatorPath` — `NEW_CLIP` persists and restores through encrypted storage.
7. `recreatedVaultManagerAndCoordinatorRestoreWithoutRetainedEditorState` — reconstructs the vault manager and coordinator over the persisted encrypted store, reopens the vault, and verifies generation/text/selection without retained editor memory.
8. `protectedEditorTextIsNotSerializedIntoTheActivityBundle` — invokes the protected Activity save-state branch and inspects serialized Bundle bytes for a secret editor string.

The manager/coordinator recreation test deliberately removes retained editor/session objects and reopens the authenticated vault, representing the process-restart storage path. It does **not** force-stop/kill the Android application process within the instrumentation runner. The Bundle-leak assertion is a separate actual-Activity lifecycle test. A literal force-stop/manual process-death exercise remains part of owner-side W4 device validation; this limitation is not represented as a test pass.

Key files:
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCoordinator.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftRecord.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipEditSession.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/ClipEditActivity.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/FlingEditText.kt`
- `app/src/test/java/com/arabicsmart/keyboard/ClipDraftRecordTest.kt`
- `app/src/test/java/com/arabicsmart/keyboard/ClipEditSessionTest.kt`
- `app/src/androidTest/java/com/arabicsmart/keyboard/vault/VaultManagerInstrumentedTest.kt`

## W2 — legacy migration and cleanup ordering
Status: **migration implementation wired; restart/failure behavioral acceptance still pending**.

Implemented in the current implementation HEAD:
- Legacy `draft_<id>.bin` and `draft_<id>.tmp` sources are enumerated independently; `bin` is preferred as primary, while `tmp` is retained as a separate recovery candidate.
- A valid tmp-only source can be restored when no bin exists.
- Invalid legacy source bytes are retained through encrypted recovery handling.
- Legacy source deletion follows encrypted-copy readback verification; deletion failure must block readiness.
- Encrypted temporary files are reconciled after authenticated unlock; live temp files are excluded from reconciliation.
- Maintenance cleanup is gated through `ClipDraftMaintenanceGate`, without a direct `ClipManager` → `VaultManager` dependency.
- `initialCleanupPending` is consumed only after the gate permits cleanup.
- Migration readiness is bound to the authenticated `VaultSession`; a locked vault cannot authorize orphan cleanup, and a newly authenticated session re-runs temp reconciliation.

Focused tests still required before W2 can be accepted:
1. Resume migration after process interruption, without losing a recoverable source.
2. Restart migration repeatedly and prove idempotence/no duplicate recovery artifacts.
3. Both `BIN` and `TMP`: publish BIN as primary and preserve TMP separately as recovery.
4. TMP-only valid source restoration.
5. Corrupt legacy input is preserved as an encrypted raw recovery object, with source deletion only after verified encrypted copy.
6. Simulated source-delete failure keeps migration not-ready and prevents editor/cleanup admission.
7. Maintenance/orphan cleanup is blocked while the vault is locked and until the current authenticated session is migration-ready.
8. Abandoned encrypted temp reconciliation after application/process restart, with active write temps left untouched.

Existing legacy-store unit tests cover source ordering (BIN before TMP), tmp-only candidate discovery, malformed legacy file rejection, and basic source-path protection. Those tests do not yet prove the full coordinator migration/restart/readiness behavior above.

Key files:
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCoordinator.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftStore.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCleaner.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftMaintenanceGate.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipManager.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/EncryptedClipDraftStore.kt`
- `app/src/main/java/com/arabicsmart/keyboard/ArabicSmartKeyboardApplication.kt`

## W3 — vault lock / restore integration
Status: **partially implemented; not accepted and not to be started until W1/W2 are closed**.

Existing code includes a lock-preparation contract, session epoch validation, encrypted draft flush before natural lock, and emergency invalidation paths. After W1/W2 acceptance, review and test:
- multi-editor freeze and rollback;
- null snapshot rejection;
- write failure preserving the open VMK/session;
- duplicate lock notification behavior;
- resetPin during autosave;
- emergency close invalidating in-flight writes and clearing editor state on Main Thread;
- protected Bundle/`NEW_CLIP` handling under the real Activity lifecycle.

## W4 — integration and final acceptance
Status: **not started as a final acceptance unit**.

Required on final HEAD:
- full JVM suite;
- API 29 and API 30 instrumentation;
- Android Keystore-backed migration, restore, lock, process recreation and resetPin scenarios;
- performance observations within existing `ClipLimits`;
- complete diff review, APK artifact verification, report, changed-files-only ZIP and SHA-256;
- manual phone testing by the project owner. No manual phone test is claimed here.

## Next exact steps
1. W1 is closed on tested HEAD `0b730e5dd64d2a71ce81d9dc32e2046e15b550f1`; its tests and actual CI counts are recorded above. Do not reopen it unless a later W2 integration change regresses it.
2. Add focused W2 coordinator tests for migration interruption/resume and idempotence, BIN+TMP and TMP-only inputs, corrupt raw recovery, source-delete failure/readiness, locked cleanup gating, and post-restart encrypted-temp reconciliation.
3. Run the complete JVM suite and API 29/API 30 instrumentation on the W2 test HEAD; inspect failures and fix production behavior rather than relaxing assertions.
4. Review the W2 diffs, update this file with actual test names/counts and the tested HEAD, then create a dedicated W2 closure commit. W1 closure is already recorded separately.
5. Only after W2 closure, proceed to W3. Stop at B2-4; do not modify `main` or begin B2-5.

## Approved engineering decisions
- Continue only on `phase8_3-b2-4-drafts-session`; baseline remains `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`.
- Do not modify `main`, create another branch, or begin B2-5.
- Protected draft identity is independent of encrypted clip-body state.
- Protected draft payloads are written/read through `EncryptedClipDraftStore`; legacy `ClipDraftStore` is migration input and remains for unprotected editing only.
- `ClipManager` must not depend directly on `VaultManager`; maintenance readiness is injected through a separate gate.
- Continue using the existing `clip-io` executor; do not add executors or block across vault/clip queues.
- No encryption algorithm, block size, or AAD changes.
- Do not weaken or delete regression tests to hide failures.
- Never delete a plaintext migration source before encrypted copy readback and verification.
- Do not announce B2-4 complete or create a final ZIP until all acceptance criteria and tests pass.
