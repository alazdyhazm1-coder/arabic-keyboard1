# B2-4 Progress

## Repository and branch
- Repository: `ba4679731-dot/arabic-keyboard1`
- Active branch: `phase8_3-b2-4-drafts-session`
- Baseline: `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`
- W1/W2 tested implementation HEAD: `f6a636b500a40dbfafe502f42f94e56318db2723`
- At the reference tested HEAD: **74 commits ahead, 0 behind** versus baseline.
- Verified `main` HEAD remains exactly `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`.
- The reference HEAD above includes the final W1/W2 implementation and tests exercised by the verified Actions run below.
- No replacement branch exists; no B2-5 work has started.

## Overall B2-4 status
- **W1 — closed for technical acceptance.**
- **W2 — closed for technical acceptance.**
- W3 is the current execution unit under the already approved design; W4 has not started.
- W4 final integration/owner-device acceptance is still open. B2-4 must not be announced as fully complete until W3 and W4 pass.
- No manual phone test or literal Android force-stop test is claimed.

## Final verified CI for W1 + W2 — W3 reference baseline
Workflow run [49241044198](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49241044198), tested commit `f6a636b500a40dbfafe502f42f94e56318db2723`:
- Debug APK build, signature verification, APK SHA-256 verification, and artifact upload: **success**.
- APK SHA-256: `e6bdc1474436116449d40bd1352e0c729f05f90d05fae7236057eb122e664121`.
- Signing certificate SHA-256: `5284b49d28dd510904cd19c4740c721009a7054d99923e6cbd777c9cc4e5fffb`.
- JVM: **1189 tests, 1189 passed, 0 failures**.
- Instrumentation API 29: **82 tests, 82 passed, 0 failures**.
- Instrumentation API 30: **82 tests, 82 passed, 0 failures**.
- All three Actions jobs completed with `success`.

This is the verified source/test baseline for W3; no W3 changes are included in run `49241044198`.

## W1 — editor / coordinator integration
Status: **closed** on the verified W1 code/test HEAD `0b730e5dd64d2a71ce81d9dc32e2046e15b550f1`; included unchanged in the final W1+W2 test HEAD above.

Implemented and verified:
- Stable `ClipEditSession.sessionId` survives editor recreation/rotation.
- `ClipDraftCoordinator` holds weak controller references and enforces one active editor owner per `clipId`.
- Text, cursor/selection, and first-tap state are snapshotted; restoration does not restore focus or IME visibility.
- Autosave uses the existing `clip-io` queue, serializes writes, uses snapshot+generation from one capture, saves after the one-second quiet period, and exercises the five-second continuous-edit target.
- A stale generation cannot replace a newer saved generation.
- Protected editors bypass plaintext legacy draft reads/writes.
- Encrypted restore is bound to the current authenticated `VaultSession`.
- `NEW_CLIP` uses the same protected encrypted persistence path.
- Discard and clip switching preserve queue ordering and protection mode.
- Protected editor text is excluded from the serialized Activity `Bundle`.

Focused tests in `app/src/androidTest/java/com/arabicsmart/keyboard/vault/VaultManagerInstrumentedTest.kt`:
1. `coordinatorRejectsASecondEditorOwnerForTheSameClip`
2. `coordinatorAutosavesOnlyAfterTheQuietPeriod`
3. `coordinatorAutosavesDuringContinuousInputAtTheFiveSecondTarget`
4. `overlappingFlushRequestsAreSerializedAndOlderGenerationCannotWin`
5. `coordinatorRestoresEncryptedDraftOnlyWithTheAuthenticatedSession`
6. `newClipUsesTheSameEncryptedDraftCoordinatorPath`
7. `recreatedVaultManagerAndCoordinatorRestoreWithoutRetainedEditorState`
8. `protectedEditorTextIsNotSerializedIntoTheActivityBundle`

Scope note: the recreation test discards the prior manager/coordinator/editor objects, reconstructs them, and restores from the encrypted files after vault authentication. It is a process-state-loss/restart simulation, not an Android OS force-stop of the instrumentation process. The separate Activity test serializes and scans the saved Bundle bytes. Literal force-stop/manual process-death validation remains in W4 owner-device checks.

## W2 — legacy migration and cleanup ordering
Status: **closed** for technical acceptance on final tested HEAD `f6a636b500a40dbfafe502f42f94e56318db2723`.

Implemented and verified:
- Legacy `draft_<id>.bin` and `draft_<id>.tmp` are discovered independently, with BIN preferred as primary and TMP retained as a separate recovery candidate.
- A valid TMP-only source is promoted to the encrypted primary draft.
- Corrupt legacy source bytes are copied into encrypted raw-recovery storage; source deletion follows encrypted read-back verification.
- A refused or failed source deletion leaves migration not-ready and keeps maintenance cleanup closed.
- Orphan cleanup is denied while the vault is locked and until migration is ready for the exact authenticated session.
- Abandoned encrypted temp files are reconciled on unlock using a newly created store/coordinator; valid temp files move to recovery, and the existing final draft remains intact.
- Migration and maintenance continue to use the existing `clip-io` executor and injected `ClipDraftMaintenanceGate`; `ClipManager` has no direct `VaultManager` dependency.
- Session-bound readiness causes a new authenticated session to rerun temp reconciliation rather than reuse a stale READY state.

Focused W2 tests in `VaultManagerInstrumentedTest`:
1. `migrationChoosesBinAndPreservesTmpAcrossInterruptionAndRepeatedRestart` — stages already-verified encrypted primary and recovery copies while BIN/TMP sources remain, reconstructs the vault manager/coordinator, resumes migration, then repeats after another recreation and verifies no duplicate recovery record.
2. `tmpOnlyLegacyDraftIsPromotedToTheEncryptedPrimaryDraft` — verifies the restored text and selection from a TMP-only source.
3. `corruptLegacyDraftIsPreservedAsVerifiedEncryptedRawRecovery` — verifies the raw bytes by reading the decrypted recovery stream to EOF (including GCM verification), then confirms the plaintext source was removed.
4. `migrationDoesNotBecomeReadyWhenLegacySourceDeletionIsRefused` — uses a legacy symlink that resolves outside the managed drafts directory; safe source deletion is refused, raw bytes are encrypted, and readiness remains closed.
5. `migrationDoesNotBecomeReadyWhenFilesystemRefusesLegacySourceDeletion` — removes write permission from the legacy parent directory; the encrypted primary is written and verified, filesystem unlink fails, the BIN remains, and migration/cleanup remain not-ready.
6. `orphanDraftCleanupGateRemainsClosedWhileVaultIsLocked` — cleanup is closed before migration, opens after successful readiness, and closes immediately after vault lock.
7. `abandonedEncryptedTempIsReconciledAfterAuthenticatedManagerRecreation` — creates a valid encrypted temp candidate, reconstructs the manager/store/coordinator, and verifies it is moved to recovery without replacing the current final draft.

Scope note: the interruption/restart tests model durable on-disk migration checkpoints and reconstruct all manager/coordinator/store objects. They do not kill the Android OS process. The filesystem deletion test is a real permission-denied unlink attempt; the symlink test separately covers path-validation refusal. No encryption bounds, block sizes, AAD, or production limits were changed to make these tests pass.

Key W2 files exercised:
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCoordinator.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftStore.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCleaner.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftMaintenanceGate.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipManager.kt`
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/EncryptedClipDraftStore.kt`
- `app/src/main/java/com/arabicsmart/keyboard/ArabicSmartKeyboardApplication.kt`

## W3 — vault lock / restore integration
Status: **in progress; existing implementation is partial and W3 acceptance is open**.

W3 reference baseline:
- Tested HEAD: `f6a636b500a40dbfafe502f42f94e56318db2723` (74 commits ahead, 0 behind baseline).
- CI: [49241044198](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49241044198), all jobs successful: 1189/1189 JVM, 82/82 API 29, 82/82 API 30.
- APK SHA-256: `e6bdc1474436116449d40bd1352e0c729f05f90d05fae7236057eb122e664121`.
- Signing certificate SHA-256: `5284b49d28dd510904cd19c4740c721009a7054d99923e6cbd777c9cc4e5fffb`.

Proceed with the approved design, without reopening architecture decisions. Focused validation and any necessary fixes:
- Multiple registered editors freeze and snapshot in a deterministic order; a missing/null snapshot rejects natural lock and resumes all frozen editors.
- Natural lock waits for draft writes, encrypted read-back, and verification of all GCM blocks before closing the vault session.
- Any preparation/write/verification failure leaves VMK and the current session open and resumes editors.
- Successful natural lock closes the session only after all preparations succeed.
- Duplicate lock requests/notifications do not emit duplicate close notifications; listener exceptions are isolated.
- Emergency close invalidates the session epoch immediately, clears editor state on Main Thread, and prevents pre-invalidation writes from committing.
- `resetPin` preserves the session when `vaultId` and VMK are unchanged; mismatched vault material fails closed.
- Autosave racing with `resetPin`, lock preparation, or emergency close is covered.

Relevant existing implementation files include `VaultManager`, `VaultSession`, `VaultLockPreparation`, `ClipDraftCoordinator`, and Activity/editor integration. Do not introduce another executor or change encryption parameters.

## W4 — final integration and acceptance
Status: **not started as the final acceptance unit**.

Still required on final B2-4 HEAD:
- Full JVM suite plus API 29 and API 30 instrumentation after W3 changes.
- Android Keystore-backed migration, restore, lock, resetPin and restart scenarios.
- Performance observations against existing `ClipLimits`.
- Complete final diff review, APK artifact verification, technical report, changed-files-only ZIP and SHA-256.
- Owner-side manual phone validation, including a literal process force-stop/restart. No manual phone validation is claimed here.

## Next exact steps
1. W1 and W2 remain technically closed on the reference tested HEAD `f6a636b500a40dbfafe502f42f94e56318db2723`; do not reopen them unless a W3 change causes a demonstrated regression.
2. Continue W3 from the documentation-only commit created for this baseline; inspect only the vault/session/lock-preparation, draft coordinator/store, editor lifecycle, and existing vault tests.
3. Complete natural-lock freeze/flush/verify/lease ordering and rollback, duplicate-close notifications, emergency invalidation, resetPin session identity, and deterministic concurrency tests.
4. Run full JVM/API 29/API 30 suites on the W3 source HEAD; review all diffs and record actual results before a dedicated W3 closure commit.
5. Proceed to W4 only after W3 acceptance. Do not modify `main`, create another branch, or start B2-5.

## Approved engineering decisions
- Continue only on `phase8_3-b2-4-drafts-session`; baseline remains `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`.
- Do not modify `main`, create another branch, or begin B2-5.
- Protected draft identity is independent of encrypted clip-body state.
- Protected draft payloads are written/read through `EncryptedClipDraftStore`; legacy `ClipDraftStore` is migration input and remains for unprotected editing only.
- `ClipManager` must not depend directly on `VaultManager`; maintenance readiness is injected through a separate gate.
- Continue using the existing `clip-io` executor; do not add executors or block across vault/clip queues.
- No encryption algorithm, block size, AAD, or production limit changes.
- Do not weaken or delete regression tests to hide failures.
- Never delete a plaintext migration source before encrypted copy read-back and verification.
- Do not announce B2-4 complete or create a final ZIP until W3 and W4 are accepted.
