# B2-4 Progress

## Project identity
- Repository: `ba4679731-dot/arabic-keyboard1`
- Active branch: `phase8_3-b2-4-drafts-session`
- Baseline: `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`
- Implementation HEAD verified for this status snapshot: `9462198ce76740748b5a8caa50150a600913cc96`
- Comparison from baseline to that HEAD: **54 commits ahead, 0 behind**.
- `main` is not modified; no replacement branch exists.
- This progress-file update is a bookkeeping checkpoint based on that verified HEAD. W1 and W2 remain open until their focused behavioral tests and final CI pass.

## Current phase status
B2-4 is **not complete**. W1 and W2 implementation wiring is present, but their behavioral acceptance is incomplete. W3 has not been started as a new work unit. No B2-5 work has started.

## Latest verified CI at the implementation HEAD
Workflow run [49228132412](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49228132412), commit `9462198ce76740748b5a8caa50150a600913cc96`:
- Build debug APK: **success**; APK existence and upload steps succeeded.
- JVM: **1182 tests, 1182 passed, 0 failures**.
- Instrumentation API 29: job **success**, **64/64 passed**.
- Instrumentation API 30: job **success**, **64/64 passed**.
- All three Actions jobs completed successfully. This validates the current source at that HEAD, but it does not replace the missing focused behavioral coverage listed below.

## W1 — editor / coordinator integration
Status: **implementation wired; focused behavioral acceptance still pending**.

Implemented in the current implementation HEAD:
- Stable `ClipEditSession.sessionId` retained across configuration changes.
- `ClipDraftCoordinator` registration uses weak editor-controller references and enforces a single active owner per `clipId`.
- Text, selection/cursor, and first-tap changes publish snapshots; programmatic restoration suppresses false updates.
- Autosave uses the existing `clip-io` executor, captures snapshot and generation together, serializes writes, and implements a one-second quiet delay with a five-second target deadline.
- Protected editor sessions bypass the legacy plaintext draft writer.
- Protected-session encrypted restoration is wired after migration/authentication; protected sessions including `NEW_CLIP` bypass direct legacy plaintext draft reads.
- Persisted generation seeds a recreated editor session.
- Explicit discard is queued after prior writes; switching clips recalculates protection and waits for migration readiness.

Focused tests still required before W1 can be accepted:
1. Competing editor registration for the same clip: reject/retire the second owner without letting it replace the active owner.
2. Autosave occurs after the one-second quiet period; continuous edits exercise the five-second target without asserting a hard guarantee beyond storage throughput.
3. Save operations do not overlap on the shared clip I/O queue.
4. A stale/older generation cannot replace a newer committed draft.
5. Encrypted restoration into a newly created editor session, including generation continuity.
6. Exact selection/cursor preservation through save and restore.
7. `NEW_CLIP` follows the same protected encrypted persistence path.
8. Process-recreation/process-death restoration uses the encrypted store and does not rely on plaintext Bundle/Intent saved state.

Existing focused coverage at this HEAD includes the coordinator's authenticated-session restore test in `VaultManagerInstrumentedTest`, record serialization/snapshot conversion, and editor-session model tests. The coordinator instrumentation assertion verifies persisted text, generation, selection and first-tap state, and confirms focus/IME flags are not restored; it is not yet a full Activity/process-death lifecycle test.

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
1. Add focused W1 tests for owner contention, quiet-period autosave, serialized writes/generation race, selection and protected `NEW_CLIP` restoration. Add a lifecycle-level process-recreation assertion that proves the encrypted store is the source of truth, not Bundle/Intent text.
2. Add W2 coordinator tests for interruption/restart/idempotence, BIN+TMP and TMP-only migration, corrupt raw recovery, source-delete failure/readiness, locked cleanup gating, and post-restart encrypted-temp reconciliation.
3. Run the complete JVM suite and API 29/API 30 instrumentation after the focused tests are in place; inspect failures, fix production behavior rather than relaxing assertions.
4. Review the complete diff, update this file with actual test names/counts and the resulting HEAD, and create a dedicated W1/W2 acceptance commit only if all focused and full CI checks pass.
5. Only after W1/W2 closure, proceed to W3. Stop at B2-4; do not modify `main` or begin B2-5.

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
