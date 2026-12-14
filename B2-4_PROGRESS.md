# B2-4 Progress

## Project identity
- Repository: `ba4679731-dot/arabic-keyboard1`
- Branch: `phase8_3-b2-4-drafts-session`
- Baseline: `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`
- HEAD at this update: `b9c73f84394afddc89df033fa72e98d99977752e`
- Relation to baseline: 20 commits ahead, 0 behind.
- `main` was not modified; no replacement branch was created.

## Unit status

### W1 — editor / coordinator integration
Status: **implementation and JVM unit-test gate completed**. API 29 and API 30 emulator runs are still in progress and remain part of final integration acceptance.

Implemented:
- `ClipDraftCoordinator.kt`: snapshot + generation captured as one immutable save candidate; one write per session; debounced autosave (1 second quiet interval) and an active-write deadline target of 5 seconds; stale generations are not marked saved; weak editor controllers; UI freeze invoked on Main Thread outside the coordinator monitor; lock preparation rejects a live controller that cannot produce a valid snapshot.
- `ClipEditSession.kt`: stable UUID `sessionId` retained through `onRetainNonConfigurationInstance`; separate `protectedDraftSession` state from `encryptedClip`.
- `FlingEditText.kt`: selection/cursor callback via `onSelectionChanged(selStart, selEnd)`, retaining the superclass call.
- `ClipEditActivity.kt`: protected-session registration after load, text/selection/first-tap updates, restoration suppression, rotation rebind, duplicate clip ownership rejection, protected Bundle guard, and `onStop` flush through the coordinator instead of plaintext legacy draft writes. Lock invalidation clears sensitive editor state on Main Thread. Legacy plaintext draft deletion remains on the successful-save path, not the lock path.
- `ClipEditSessionTest.kt`: stable session identity retention test.

Files changed by W1:
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCoordinator.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipEditSession.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/ClipEditActivity.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/FlingEditText.kt`
- `app/src/test/java/com/arabicsmart/keyboard/ClipEditSessionTest.kt`

Commits in W1:
- `6a949ebd9334105ef697199227907df753d4d3c9`
- `7b0180cde83142f6f934015bc68d77a6070e5c26`
- `557ce1766ff8fa405e6b4d70c2a47a2a168c3d12`
- `c827c52fef0f9dd47da1129db7450787240a5373`
- `46606cfcfa9477b61fc70594c11795dbd5a59303`
- `787351c2f11facad3465b27adc7c6b2f25f05a18`
- `128da27cf6aee80cf83b455cddad7cd22722e69d`
- `3520a042217c93bac960ab86deb5f5af67fed92c`
- `90c7f56e11626f32e9789c9e88b9e1e18c721fce`
- `bc6ccadb11ca16b1614826d0a2e86eb05b7fb693`
- `b9c73f84394afddc89df033fa72e98d99977752e`

### W1 validation evidence
GitHub Actions run: [49218703528](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49218703528)
- Build debug APK: **success**.
- JVM: **1171 tests, 1171 passed, 0 failures, 0 errors, 0 skipped**.
- API 29: instrumentation test compile succeeded; emulator execution is still in progress at this update.
- API 30: instrumentation test compile succeeded; emulator execution is still in progress at this update.
- Debug APK artifact: `arabic-smart-keyboard-debug-apk` (artifact id `16719946793`).
- JVM report artifact: `jvm-test-reports-268` (artifact id `16720370397`).
- Manual phone tests: not performed in this session.

## W2 — legacy migration and cleanup ordering
Status: **not started**.

Next exact implementation targets:
1. `ClipDraftCoordinator.onVaultUnlocked()` — replace the placeholder with a resumable legacy migration gate.
2. `ClipDraftStore.read(...)` — add targeted source-reading support for both `draft_<id>.bin` and `draft_<id>.tmp`, without changing the old writer semantics for unprotected sessions.
3. `ClipManager.requestMaintenance()` — defer `initialCleanupPending` consumption and `cleanOrphanDrafts()` until the editor-draft migration gate reports success; do not couple ClipManager to VaultManager.
4. `EncryptedClipDraftStore` — reconcile abandoned temp files after unlock by identity/GCM verification; do not blindly call `deleteUncommittedTemps()`.

## W3 — vault lock / restore integration
Status: **not started**.
Remaining: finish failure rollback, stale-write invalidation, resetPin interaction, Bundle and NEW_CLIP lifecycle integration, and clear all session data after successful or emergency closure.

## W4 — integration, instrumentation, and acceptance
Status: **not started**.
Required before B2-4 acceptance: full JVM suite, API 29 and API 30 instrumentation on final HEAD, Android Keystore-backed migration/restore/lock paths, performance observations within existing ClipLimits, regression review, and APK/report/package verification.

## Unresolved issues / constraints
- API 29 and API 30 emulator execution for W1 is still in progress; do not describe those runs as passed until their job conclusions are success.
- W1 coordinator registration/autosave has only the current JVM suite and CI build evidence; dedicated behavioral tests for owner contention, one-second debounce, save-generation races, and persisted editor selection remain to be added or demonstrated in W4.
- W2 migration, cleanup gating, temporary-file reconciliation, and readiness gating are not implemented yet.
- Natural/emergency lock, resetPin, protected NEW_CLIP restoration after process death, and full Android Keystore instrumentation remain to be completed and tested.
- No manual phone test result is claimed.

## Approved engineering decisions
- Continue only on `phase8_3-b2-4-drafts-session`; baseline remains `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`.
- Do not modify `main`, create a new branch, or begin B2-5.
- Protected draft session identity is separate from the encrypted body state of a clip.
- Protected draft payloads are written only through `EncryptedClipDraftStore`; legacy `ClipDraftStore` remains for unprotected sessions and source migration.
- `ClipManager` must not depend directly on `VaultManager`; maintenance readiness is provided via a separate injected gate.
- Continue to use the existing `clip-io` executor; do not add executors or block across vault/clip queues.
- No cryptographic algorithm, block size, or AAD changes.
- No weakening or deletion of regression tests to hide failures.
- Do not delete plaintext migration sources before encrypted copy read-back and verification.
- Do not announce B2-4 complete or create a final ZIP until all acceptance tests have passed.
