# B2-4 Progress

## Repository and branch
- Repository: `ba4679731-dot/arabic-keyboard1`
- Active branch: `phase8_3-b2-4-drafts-session`
- Baseline: `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`
- W1/W2 tested implementation HEAD: `f6a636b500a40dbfafe502f42f94e56318db2723`.
- W3 core implementation/test HEAD with a successful full CI run: `f1f68cefbe431d155d4ba18420e91501b5f8f9d8`.
- W3 follow-up source/test HEAD: `4de2c71a7910a6d8d9d3898df45569813ab34ddf` (adds an end-to-end encrypted-coordinator Autosave during `resetPin` test; its CI run is pending runner availability).
- W3 documentation closure commit: `d26c05de5b0bab58cc9bdc531b1ba1cee134adde`; subsequent runner-note documentation commit: `5e52076dd889e30b9caaf0199ab004c7e6adfcc7`.
- At the fully tested core HEAD: **97 commits ahead, 0 behind**; at current follow-up source/test HEAD: **100 commits ahead, 0 behind** versus baseline.
- Verified `main` HEAD remains exactly `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`.
- W3 core paths passed the full suite on `f1f68ce`; final W3 acceptance remains open until the additional resetPin/Autosave integration test at `4de2c71` is executed successfully.
- No replacement branch exists; no B2-5 work has started.

## Overall B2-4 status
- **W1 — closed for technical acceptance.**
- **W2 — closed for technical acceptance.**
- **W3 — in progress / final acceptance pending.** Core vault-lock integration passed all three CI jobs on `f1f68cefbe431d155d4ba18420e91501b5f8f9d8`; a follow-up end-to-end resetPin/Autosave race test was added at `4de2c71a7910a6d8d9d3898df45569813ab34ddf`, but Actions has not assigned runners to validate that new head.
- W4 final integration/owner-device acceptance has **not started** and remains open. B2-4 must not be announced as fully complete until W3 and W4 pass.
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
Status: **in progress; core CI passed on `f1f68cefbe431d155d4ba18420e91501b5f8f9d8`, but final acceptance awaits the additional resetPin/Autosave integration test at `4de2c71a7910a6d8d9d3898df45569813ab34ddf`.**

### Verified CI
Workflow run [49249431058](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49249431058), tested source HEAD `f1f68cefbe431d155d4ba18420e91501b5f8f9d8`:
- Build debug APK, APK existence, signature verification, and artifact upload: **success**.
- JVM: **1193 tests, 1193 passed, 0 failures, 0 errors, 0 skipped**.
- Instrumentation API 29: **92 tests, 92 passed, 0 failures, 0 errors, 0 skipped**.
- Instrumentation API 30: **92 tests, 92 passed, 0 failures, 0 errors, 0 skipped**.
- All three Actions jobs completed with `success`.
- APK SHA-256: `998063da5bbfa032e5bc52bb05a9356e494b5af1215ae40cf1680c1701ff1862`.
- Signing certificate SHA-256: `5284b49d28dd510904cd19c4740c721009a7054d99923e6cbd777c9cc4e5fffb`.

### Production changes
Changes were limited to the vault/draft/editor integration:
- `ClipDraftCoordinator` reserves natural-lock preparation atomically. While preparation is active, it rejects new registrations, draft updates, discard, and ordinary flush requests so no new editor or non-Lease autosave can enter the snapshot set.
- Each registered editor is frozen and snapshotted on Main Thread. Missing/invalid snapshots, failed freezes, stale captured records, write/read-back verification errors, pending legacy plaintext sources, unresolved I/O, or pending encrypted temp files cause preparation rejection.
- All prepared records are saved with their latest generation through the existing `clip-io` executor. Encrypted temp and final files are read back and fully decrypted/verified by the existing store before the commit callback is authorized through `VaultLockLease.commitVerifiedFile`.
- Rejected preparation clears frozen flags, resumes every captured controller, and reschedules unsaved generations. No additional executor, blocking wait across vault/clip queues, encryption format, block-size, AAD, or production-limit change was introduced.
- Lock-time registration/update gates and final legacy/temp checks close the races between freeze and final Lease commit.
- `ClipEditActivity` checks the authenticated session identity again when an async restore result reaches Main Thread, and drops save/restore results after vault invalidation. Sensitive editor state is cleared on Main Thread; stale async results cannot re-populate it.
- `VaultSession.sameMaterialAs` compares vault identity and VMK using constant-time comparisons, copies key bytes only within the session boundary, and wipes temporary copies. The comparison avoids nested session-lock acquisition.
- `VaultManager.resetPin` retains the exact active session object when vaultId and VMK match and closes the temporary session. Mismatched VMK/vault identity is rejected; a temporary session that cannot be compared due to concurrent invalidation is closed before the error propagates.

### Focused W3 tests
Added to the existing suites; the complete CI counts above include the full W1/W2 regression suites.

Instrumentation tests in `VaultManagerInstrumentedTest.kt` include:
1. `naturalLockFreezesMultipleEditorsVerifiesDraftsAndClearsEachEditorOnMain` — multi-editor freeze, latest snapshots, verified writes, successful close, and Main Thread clearing.
2. `nullOrThrowingEditorFreezeRejectsNaturalLockAndResumesAllEditorsEvenWhenOneResumeThrows` — failure rollback of all previously frozen editors.
3. `encryptedWriteFailureDuringNaturalLockPreservesSessionAndResumesEditor` and `encryptedDraftGcmReadbackFailureDoesNotCommitOrReplaceLastVerifiedDraft` — write/read-back/GCM failure leaves the current session open and preserves the last verified file.
4. `naturalLockWaitsForClipIoAndRejectsEditorRegistrationDuringPreparation` — waits for queued clip I/O and rejects a late editor.
5. `naturalLockClosesRegistrationAndUpdateGateBeforeFreezingEditors` — blocks both new ownership and updates during preparation.
6. `naturalLockRejectsNewLegacyPlaintextSourcesAndResumesEveryEditor` — a source appearing after migration READY prevents lock acceptance and leaves the verified encrypted draft available.
7. `emergencyCloseBetweenEncryptedTempVerificationAndCommitPreservesPreviousFinal`, `emergencyCloseDuringEncryptedWriteRejectsCommitAndPreservesPreviousFinal`, and `emergencyCloseClearsEditorsOnMainAndRejectsAQueuedOldDraftWrite` — stale commits are rejected after invalidation, old final remains trusted, and UI clearing occurs on Main Thread.
8. `encryptedRestoreQueuedBeforeNaturalLockCannotReturnAStaleFoundResult`, `encryptedRestoreResultQueuedBeforeEmergencyCloseCannotReturnFound`, and `encryptedRestoreFoundResultQueuedOnMainIsRejectedAfterEmergencyClose` — stale decrypted results are rejected both before callback dispatch and when a Found result is already queued on Main Thread.
9. `autosaveAlreadyWritingWhenNaturalLockBeginsCannotCommitAfterLeaseStarts` — an encrypted older autosave held at its write boundary is rejected once the natural-lock Lease starts; the latest frozen generation remains the final draft.

JVM tests in `VaultManagerTest.kt` include:
- `duplicateLockDuringPreparationDoesNotDuplicateLockNotification`, `aThrowingLockListenerNeitherKeepsTheSessionOpenNorStopsTheOthers`, `lockPreparationCompletionCallbackIsConsumedExactlyOnce`, and `throwingLockPreparationFailsClosedWithoutClosingTheSession`.
- `resetPinOnAnOpenVaultPreservesTheExactSessionObject`, `resetPinRejectsDifferentVmkAndNeverInstallsTheTemporarySession`, `resetPinRejectsDifferentVaultIdAndNeverInstallsTheTemporarySession`, and `vaultSessionMaterialComparisonRejectsDifferentVmkOrVaultId`.
- `resetPinKeepsAutosaveCommitsAvailableAndRejectsNaturalLockUntilDone` and `resetPinRequestedDuringNaturalLockCannotReplaceSessionOrInvalidateItsLease`.
- `emergencyCloseInvalidatesSessionAndRejectsEveryLaterDraftCommit` and `emergencyCloseInvalidatesAnOutstandingNaturalLockLeaseAndIgnoresLateCompletion`.

### Follow-up resetPin / Autosave race test — validation pending
- Added `resetPinDuringEncryptedCoordinatorAutosaveKeepsSessionAndLatestGeneration` at source/test HEAD `4de2c71a7910a6d8d9d3898df45569813ab34ddf`.
- The test first persists generation 11 through `ClipDraftCoordinator` and `EncryptedClipDraftStore`, holds `resetPin` during its device-envelope operation, updates the editor to generation 12, and waits for the coordinator's scheduled one-second encrypted Autosave on the existing `clip-io` queue. It then reads the encrypted record before releasing `resetPin` and asserts the same `VaultSession` object remains active and generation 12 is preserved afterward.
- The test is present in the current Instrumentation source (44 test methods in `VaultManagerInstrumentedTest.kt`) but **has not been executed or passed**.
- Actions run [49252525763](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49252525763) targeted this exact HEAD. Both attempt 1 and retry attempt 2 failed before runner allocation: all three jobs report `runner_id=0`, no runner name, and zero executed steps. This is an infrastructure/runner-start failure, not a reported test assertion or compilation result; the test outcome remains unknown.
- Earlier core W3 run [49249431058](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49249431058) remains successful for HEAD `f1f68ce` (1193/1193 JVM, 92/92 API 29, 92/92 API 30), but it predates this additional test and must not be presented as validation of `4de2c71`.

### Known validation limits
- The Instrumentation recreation tests model process state loss by reconstructing managers/coordinators and restoring from encrypted disk. They do **not** kill/force-stop the Android OS process.
- Manual phone validation has not been performed.
- These limits remain assigned to W4 owner-device acceptance; they are not represented as passed W3 tests.

### Documentation-only closure commit and CI runner note
- Documentation closure commit: `d26c05de5b0bab58cc9bdc531b1ba1cee134adde`, parent is the tested W3 source HEAD `f1f68cefbe431d155d4ba18420e91501b5f8f9d8`.
- Its only changed path is `B2-4_PROGRESS.md`; it does not change production or test source.
- Follow-up Actions run [49251257910](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49251257910) targeted the documentation-only HEAD but failed before any job obtained a runner: all three jobs ended within two seconds, had `runner_id=0`, and contained no executed steps. The run reached attempt 3 with the same no-runner outcome.
- Therefore the W3 acceptance counts above are attributed to the full successful source/test run [49249431058](https://github.com/ba4679731-dot/arabic-keyboard1/actions/runs/49249431058) on `f1f68cefbe431d155d4ba18420e91501b5f8f9d8`, not to the documentation-only commit. The doc commit contains no code or test changes.

### W3 source diff review
Compared with the W3 reference baseline `f6a636b500a40dbfafe502f42f94e56318db2723`, the tested W3 source HEAD is **23 commits ahead, 0 behind**. The diff contains only:
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCoordinator.kt` — lock preparation gates, rollback, autosave generation retry, final checks.
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/ClipEditActivity.kt` — reject stale async editor results after session invalidation.
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/vault/VaultManager.kt` — resetPin identity/mismatch handling and temporary-session cleanup.
- `app/src/main/java/com/arabicsmart/keyboard/keyboard/vault/VaultSession.kt` — constant-time session-material comparison and safe temporary-key cleanup.
- `app/src/androidTest/java/com/arabicsmart/keyboard/vault/VaultManagerInstrumentedTest.kt` — deterministic W3 integration/race cases.
- `app/src/test/java/com/arabicsmart/keyboard/VaultManagerTest.kt` — resetPin, lock notification/lease, and emergency invalidation cases.
- `B2-4_PROGRESS.md` — phase/acceptance record only.

No changes were made to `main`. The existing `VaultLockPreparation` and `EncryptedClipDraftStore` contracts were reused; the W3 diff does not change their APIs or encryption format.


### Current branch snapshot after follow-up test addition
- Current branch HEAD: `4de2c71a7910a6d8d9d3898df45569813ab34ddf`.
- Compared with the successful W3 core test HEAD `f1f68cefbe431d155d4ba18420e91501b5f8f9d8`, the only changed paths are `VaultManagerInstrumentedTest.kt` (one focused test plus helper executor injection) and this progress file.
- Compared with the W3 reference baseline `f6a636b500a40dbfafe502f42f94e56318db2723`, current HEAD is 26 commits ahead, 0 behind. `main` remains `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`.

## W4 — final integration and acceptance
Status: **not started as the final acceptance unit**.

Still required on final B2-4 HEAD:
- Full JVM suite plus API 29 and API 30 instrumentation after W3 changes.
- Android Keystore-backed migration, restore, lock, resetPin and restart scenarios.
- Performance observations against existing `ClipLimits`.
- Complete final diff review, APK artifact verification, technical report, changed-files-only ZIP and SHA-256.
- Owner-side manual phone validation, including a literal process force-stop/restart. No manual phone validation is claimed here.

## Next exact steps
1. W1 and W2 remain technically closed on their accepted tested heads; do not reopen them unless a later change causes a demonstrated regression.
2. Complete CI execution for follow-up HEAD `4de2c71a7910a6d8d9d3898df45569813ab34ddf` when GitHub Actions can allocate runners. The full JVM, API 29, and API 30 suites must include the new resetPin/Autosave integration test.
3. Only after that exact HEAD passes all three suites, record W3 as closed and provide the final W3 report for user review.
4. W4 has not started; do not proceed to W4, announce B2-4 complete, create a final ZIP, modify `main`, create another branch, or start B2-5 until W3 is accepted and the user approves moving on.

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
