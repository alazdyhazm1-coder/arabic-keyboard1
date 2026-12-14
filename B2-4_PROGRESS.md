# B2-4 Progress

## Project identity
- Repository: `ba4679731-dot/arabic-keyboard1`
- Branch: `phase8_3-b2-4-drafts-session`
- Baseline: `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`
- Implementation HEAD before this progress update: `f99a7c94c09f4ca0573a7c4311a40a7a6b062f17`
- Relation to baseline before this progress update: 52 commits ahead, 0 behind.
- `main` was not modified; no replacement branch was created.

## Current phase status
B2-4 is **not complete**. No B2-5 work has started. This file is an interim state record; no unit is marked accepted until its own relevant tests pass on the implementation being accepted.

### W1 — editor / coordinator integration
Status: **implementation extended; final behavioral acceptance pending**.

Implemented in the current branch:
- Stable `ClipEditSession.sessionId` retained across configuration changes.
- `ClipDraftCoordinator` registration uses weak editor-controller references and enforces one active owner per `clipId`.
- Text, selection/cursor, and first-tap changes publish snapshots; programmatic restoration suppresses false updates.
- Debounced autosave uses the existing `clip-io` executor; snapshot and generation are captured together; writes are serialized per session; one-second quiet delay and five-second target deadline are implemented.
- Protected editor sessions no longer rely on the legacy plaintext draft writer in `onStop()`.
- Added encrypted-draft readback into a new editor session after migration/authentication. Protected sessions, including `NEW_CLIP`, bypass direct legacy plaintext draft reads.
- Persisted generation is used to seed the next generation after process recreation.
- Explicit discard removes the encrypted draft asynchronously behind prior `clip-io` writes.
- Switching to another clip recalculates protection and awaits migration readiness.

Key files:
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCoordinator.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftRecord.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipEditSession.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/ClipEditActivity.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/FlingEditText.kt`
- `app/src/test/java/com/arabicsmart/keyboard/ClipDraftRecordTest.kt`
- `app/src/test/java/com/arabicsmart/keyboard/ClipEditSessionTest.kt`

Validation:
- Actions [49227090185](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49227090185), at Commit `37baebde9846149b470d7f0cc7c247bb7075e347`: Build/APK and JVM succeeded; **1182 tests, 0 failures**. API 29 and API 30 emulator jobs were still running at last check.
- A later run [49227492050](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49227492050), at Commit `26d20efd14e05fcffad9ad17f887a4f0bba4150b`, is in progress; it includes persisted-generation seeding.
- Dedicated coordinator behavioral tests for owner contention, debounce cadence, save-generation races, and Activity/process-death restoration remain required. No manual phone tests have been performed.

### W2 — legacy migration and cleanup ordering
Status: **migration implementation present; latest readiness correction awaiting CI**.

Implemented:
- Legacy `draft_<id>.bin` and `draft_<id>.tmp` sources are enumerated independently; `bin` is preferred as primary, `tmp` becomes a separate recovery copy, and invalid sources are retained as encrypted raw recovery copies.
- Legacy source deletion follows encrypted readback verification; a failed deletion blocks readiness.
- Encrypted temporary files are reconciled after authenticated unlock: valid files are preserved as encrypted recovery files; invalid files are encrypted into recovery before source deletion; live temp files are not touched.
- Maintenance cleanup is gated through `ClipDraftMaintenanceGate`, without a direct `ClipManager` to `VaultManager` dependency.
- `initialCleanupPending` is consumed only after the gate permits cleanup.
- Latest change binds migration readiness to the authenticated `VaultSession`, so a locked vault cannot authorize orphan cleanup and a newly unlocked session re-runs temp reconciliation.

Key files:
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCoordinator.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftStore.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCleaner.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftMaintenanceGate.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipManager.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/EncryptedClipDraftStore.kt`
- `app/src/main/java/com/arabicsmart/keyboard/ArabicSmartKeyboardApplication.kt`

Validation:
- Actions [49226567156](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49226567156), at Commit `6d389b9e0f2d1a1bd8488b8a2c6f4012d0856431`: Build succeeded; **1182 JVM tests passed, 0 failures**; Instrumentation API 29 and API 30 both succeeded.
- This run predates the subsequent W1 encrypted-restore wiring and W2 authenticated-session readiness change. It does not validate those later changes.
- Latest readiness change is Commit `f99a7c94c09f4ca0573a7c4311a40a7a6b062f17`; Actions [49227738988](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49227738988) is in progress.
- Tests still needed for migration restart/idempotence, failed source deletion, bin+tmp recovery, corrupt raw recovery, locked maintenance gate, and temp reconciliation after a process restart.

### W3 — vault lock / restore integration
Status: **partially implemented; not accepted**.

Existing implementation includes a lock-preparation contract, session epoch validation, encrypted draft flush before natural lock, and emergency invalidation paths. It still requires a targeted review and tests for:
- multi-editor freeze and rollback;
- null snapshot rejection;
- write failure preserving open VMK/session;
- no duplicate lock notifications;
- resetPin during autosave;
- emergency close invalidating in-flight writes and clearing editor state on Main Thread;
- Bundle and `NEW_CLIP` protection under the real Activity lifecycle.

### W4 — integration, instrumentation, and acceptance
Status: **not started as a final acceptance unit**.

Required:
- complete JVM suite on final HEAD;
- API 29 and API 30 instrumentation on final HEAD;
- real Android Keystore-backed migration, restore, lock, process recreation, and resetPin scenarios;
- performance observations within existing `ClipLimits`;
- final diff review, APK artifact verification, report, changed-files-only ZIP and SHA-256;
- manual phone testing by the project owner. No phone test is claimed here.

## Current active CI runs
- [49227090185](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49227090185) — Build/JVM succeeded; API 29 and API 30 still running at last check.
- [49227492050](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49227492050) — includes persisted generation; in progress.
- [49227738988](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49227738988) — includes authenticated-session migration readiness; in progress.

## Unresolved issues
- W1 restore and explicit encrypted discard were added after the earlier fully green 492265 run; require final CI and behavioral coverage.
- Migration readiness must remain false while configured vault is locked and must be re-established for each newly authenticated session.
- W1 coordinator behavior is not yet covered by dedicated end-to-end instrumentation tests.
- W3 lock lifecycle and W4 acceptance remain incomplete.
- No manual phone tests have been performed.

## Next exact steps
1. Check Actions run `49227492050` and `49227738988`; inspect only failed job logs if any.
2. Add focused tests for `ClipDraftCoordinator.restoreEncryptedDraft()`, explicit discard ordering, and protected Activity restoration/rotation.
3. Complete W1 behavioral acceptance before marking W1 complete.
4. Validate W2 session-bound readiness and temp reconciliation on the latest HEAD; then add migration/maintenance integration tests.
5. Continue W3 lock tests, then W4 final acceptance. Stop at B2-4.

## Approved engineering decisions
- Continue only on `phase8_3-b2-4-drafts-session`; baseline remains `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`.
- Do not modify `main`, create another branch, or begin B2-5.
- Protected draft identity is independent of encrypted clip-body state.
- Protected draft payloads are written/read through `EncryptedClipDraftStore`; legacy `ClipDraftStore` is retained for unprotected editing and migration input only.
- `ClipManager` must not depend directly on `VaultManager`; maintenance readiness is injected through a separate gate.
- Continue using the existing `clip-io` executor; do not add executors or block across vault/clip queues.
- No encryption algorithm, block size, or AAD changes.
- Do not weaken or delete regression tests to hide failures.
- Never delete a plaintext migration source before encrypted copy readback and verification.
- Do not announce B2-4 complete or create a final ZIP until all acceptance criteria and tests pass.
