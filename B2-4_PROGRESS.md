# B2-4 Progress


## Repository and branch
- Repository: alazdyhazm1-coder/arabic-keyboard1 (working mirror; the original repository is out of scope).
- Active branch: phase8_3-b2-4-drafts-session.
- Required comparison baseline: 110e757ff0a8e0fb3ac54696807be2eb17ac5c8b.
- W3 full CI validation commit: b2ee710f142b850270fbe4ca43ac777b14f276ce.
- W3 acceptance workflow: run 27, https://github.com/alazdyhazm1-coder/arabic-keyboard1/actions/runs/49910085612, event workflow_dispatch, conclusion success.
- The W3 follow-up resetPin/Autosave test is included and passed in both API 29 and API 30 XML reports; do not attribute this result to any earlier commit.
- Owner-confirmed installed update for W4: versionName 0.1.258, versionCode 100258, applicationId com.arabicsmart.keyboard, permanent certificate SHA-256 5284b49d28dd510904cd19c4740c721009a7054d99923e6cbd777c9cc4e5fffb.
- W4 APK artifact: arabic-smart-keyboard-signed-apk-27-1 (artifact ID 17051743032).
- main remains 110e757ff0a8e0fb3ac54696807be2eb17ac5c8b. No alternate branch, merge, or B2-5 work is in scope.


## Overall B2-4 status
- **W1 — closed for technical acceptance.** Retained as previously accepted.
- **W2 — closed for technical acceptance.** Retained as previously accepted.
- **W3 — closed for technical acceptance** on the exact CI-tested tree at b2ee710f142b850270fbe4ca43ac777b14f276ce; see run 27 results below.
- **W4 — closed for owner-device acceptance.** The project owner reports PASS for all six W4 test groups on the installed 0.1.258 build; detailed caveats are retained in the W4 record below.
- **B2-4 — accepted / complete for the defined scope** after W1, W2, W3 technical CI acceptance and W4 owner-device acceptance. No B2-5 work is included.
- Instrumentation object recreation remains distinct from Android OS process force-stop. W4.2 now has a separate owner-confirmed real-device PASS.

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
Status: **CLOSED — technical acceptance passed** on commit b2ee710f142b850270fbe4ca43ac777b14f276ce.

### Verified CI — workflow run 27
Workflow: [49910085612](https://github.com/alazdyhazm1-coder/arabic-keyboard1/actions/runs/49910085612)  
Repository: alazdyhazm1-coder/arabic-keyboard1  
Branch: phase8_3-b2-4-drafts-session  
Event: workflow_dispatch  
Head SHA: b2ee710f142b850270fbe4ca43ac777b14f276ce  
Conclusion: success.

| Suite / job | Result | Evidence |
|---|---:|---|
| JVM | 1193 / 1193 passed; 0 failures, 0 errors | Build debug APK job summary and JVM report artifact 17050158193 |
| Instrumentation API 29 | 93 / 93 passed; 0 failures, 0 errors, 0 skipped | Report artifact 17051483767 |
| Instrumentation API 30 | 93 / 93 passed; 0 failures, 0 errors, 0 skipped | Report artifact 17050678334 |
| Permanent-signed APK build, certificate/package/version verification, upload | success | Signed APK artifact 17051743032 |

The test resetPinDuringEncryptedCoordinatorAutosaveKeepsSessionAndLatestGeneration appears in the XML test case list for **both** API 29 and API 30, and each report records it as a passing testcase. The two report suites each contain 44 cases in VaultManagerInstrumentedTest; total instrumentation count per API is 93.

The signing job verified the configured and output APK certificate against SHA-256 5284b49d28dd510904cd19c4740c721009a7054d99923e6cbd777c9cc4e5fffb, and checked applicationId com.arabicsmart.keyboard, versionName 0.1.258, and versionCode 100258 before upload. The owner subsequently confirmed that this APK installed successfully as an update over the previous installed version. This installation confirmation is an owner-reported fact, not an emulator result.

Artifacts:
- API 29 reports: instrumentation-reports-api-29-27-1, ID 17051483767, GitHub digest sha256:dd5611432f4907bc282845aff828b6b0c87c6bfa571c6832601b22c25412dfd2.
- API 30 reports: instrumentation-reports-api-30-27-1, ID 17050678334, GitHub digest sha256:691d5cb34dc6ac8ac60732450dedddff808ca4be6eb137f4391c0f9eae15efb1.
- Permanent-signed APK: arabic-smart-keyboard-signed-apk-27-1, ID 17051743032, GitHub digest sha256:c76e3eac473a7e2dd6fc172045adb093aaad6524c9af96d09f188e171db74727.

W3 closes the technical CI acceptance gate. It does **not** close W4: device-level persistence after an actual Android force-stop, owner-phone lock/reset/migration behavior, and measured device performance remain manual acceptance items.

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


### Follow-up resetPin / Autosave race test — PASS
- Test: resetPinDuringEncryptedCoordinatorAutosaveKeepsSessionAndLatestGeneration.
- Exact validated commit: b2ee710f142b850270fbe4ca43ac777b14f276ce.
- API 29 report 17051483767: testcase present; suite has 93 tests, 0 failures, 0 errors, 0 skipped.
- API 30 report 17050678334: testcase present; suite has 93 tests, 0 failures, 0 errors, 0 skipped.
- The result is attributed to workflow run 27 / commit b2ee710f142b850270fbe4ca43ac777b14f276ce only. It must not be attributed to the older f1f68ce or 4de2c71 validation records.

### Known validation limits
- The Instrumentation recreation tests model process state loss by reconstructing managers/coordinators and restoring from encrypted disk. They do **not** kill/force-stop the Android OS process.
- W4 owner-device validation was subsequently performed and is recorded below. The Instrumentation recreation tests still do not substitute for the separately reported Android Force stop test.


### Superseded validation history
Earlier notes in this file recorded the follow-up resetPin/Autosave test as pending because Actions had not allocated runners for earlier attempts. Those notes are superseded by workflow run 27. Run 27 executed the exact current validation commit b2ee710f142b850270fbe4ca43ac777b14f276ce and both emulator reports explicitly contain the test as passed.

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



### W3 accepted snapshot
- W3 tested commit: b2ee710f142b850270fbe4ca43ac777b14f276ce.
- W3 acceptance evidence: workflow run 27, JVM 1193/1193, API 29 93/93, API 30 93/93, permanent-signing verification and upload successful.
- Both main and the original repository remain outside the scope of changes. main is still 110e757ff0a8e0fb3ac54696807be2eb17ac5c8b.


## W4 — final integration and acceptance
Status: **CLOSED — owner-device acceptance passed (all six test groups PASS).** W3 remains closed. B2-4 acceptance is complete for the defined scope.

### Installed test build
The owner reports successful installation as an update of:
- Artifact: arabic-smart-keyboard-signed-apk-27-1 (run 27, artifact ID 17051743032).
- versionName: 0.1.258.
- versionCode: 100258.
- applicationId: com.arabicsmart.keyboard.
- Permanent certificate SHA-256: 5284b49d28dd510904cd19c4740c721009a7054d99923e6cbd777c9cc4e5fffb.
- Update installation: **PASS (owner-confirmed)**. This confirms the build/update baseline only; it is not a pass for the six W4 test groups.

### ClipLimits — production values read from source
Source: app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipLimits.kt.
- Maximum clip count: **300**.
- Maximum lines per clip: **10,000**.
- Maximum Unicode code points per clip: **1,000,000**.
- Maximum aggregate content bytes: **100 MiB = 104,857,600 bytes**.
- checkPerClip enforces the line/code-point limits; checkCapacity considers clip count and aggregate bytes. The validation rejects excess; the source comment explicitly says there is no truncation or automatic deletion.
- Do not change any production limit to make W4 pass. For large-data measurements, use disposable test content and proceed in stages. Do not fill the live vault or approach the aggregate byte ceiling unless there is sufficient free storage and the owner has confirmed the test data is expendable. Stop on abnormal lag, memory pressure, or storage warnings.

### W4.1 — Encrypted draft continuity
**Preconditions**
- The installed build above is active and the vault can be opened through the normal authentication path.
- Have one existing protected clip and room to create one disposable protected draft. Do not use private or irreplaceable content.
- Record device model and Android version; do not record or share the PIN.

**Steps**
1. Open the vault using the usual authentication.
2. Create a protected draft; enter Arabic text with multiple lines. Include punctuation and a short mixed Arabic/Latin segment.
3. Move the cursor to several positions, select a range, replace selected text, and continue editing.
4. Stop typing and wait beyond the designed one-second quiet/debounce period; then continue editing without a long pause for a continuous-edit interval up to the designed five-second save target. Stop and allow the save operation to settle.
5. Open an existing protected clip, make comparable edits, and allow autosave to settle.
6. Close each editor normally, reopen it, and compare the latest text, cursor position, and selection state with the state at the last completed save.

**Expected**
- The newly created and existing protected drafts restore the latest completed generation.
- Arabic, newlines, cursor, and selection are restored consistently.
- The quiet-period save and continuous-edit save complete without an older generation replacing the latest one.

**Actual / status:** **PASS (owner-reported, 2026-12-17).** The project owner reports successful completion of the encrypted draft-continuity test. The prerequisites (installed 0.1.258 build, vault authentication, protected clip, and space for a test draft) had already been confirmed. No private draft text was included in the report.

### W4.2 — Real Android process force-stop and restart
**Preconditions**
- W4.1 has produced a protected draft whose autosave completion has been confirmed.
- The owner knows the ordinary app-launch and vault-authentication route. No PIN is to be shared.

**Steps**
1. Make a small, identifiable change to a protected draft.
2. Wait until the autosave has completed; do not proceed while the save is still pending.
3. Open Android Settings → Apps → Arabic Smart Keyboard → Force stop. Use the actual Android **Force stop** action; do not substitute Back, closing the editor, dismissing the keyboard, swiping away Recents, or screen rotation.
4. Launch the application again, authenticate normally, and open the same protected draft.
5. Compare the restored text and latest saved state with the version whose save had completed before the force-stop.

**Expected**
- The last generation whose autosave completed before Force stop is restored.
- No older generation or incomplete pre-save edit replaces it.
- This is the W4 process-death check; Instrumentation object recreation is not a substitute.

**Actual / status:** **PASS (owner-confirmed, 2026-12-17).** The owner used Android's Force stop action from app settings after confirming autosave completion. On relaunch the editor indicated that the clipboard was locked; after unlocking through Clipboard settings and opening the same clip, the latest edits were present. This is an actual OS process force-stop/restart, not an Instrumentation object-recreation simulation.

### W4.3 — Natural lock and editor restoration
**Preconditions**
- At least one protected draft is open and contains a completed autosave.
- Use only the currently implemented lock mechanism in the existing clipboard area.

**Steps**
1. With the protected editor open, make a small edit and allow autosave to begin/complete.
2. Trigger the existing natural-lock action. Do not add a lock button or change its placement/design.
3. While locked, inspect the editor surface and verify sensitive text/state is cleared.
4. Authenticate again and reopen the same protected draft.
5. Repeat once with the lock initiated close to an autosave boundary, then reopen after authentication.

**Expected**
- Sensitive editor state is cleared on lock.
- Valid encrypted drafts restore after authentication.
- A save/lock overlap cannot replace the newest verified generation with an older one.

**Actual / status:** **PASS (owner-reported, 2026-12-17).** The owner reports successful natural-lock and editor-restoration testing. UI note: there is currently no dedicated lock button in the Clipboard section. This is recorded as an existing UI/interaction limitation; no new lock button or placement change was introduced as part of B2-4 acceptance. Detailed timing evidence for a lock exactly at the autosave boundary was not supplied separately.

### W4.4 — PIN reset on the device
**Preconditions**
- The existing device-authentication method required by the approved reset flow is available.
- The owner can create a new local PIN without disclosing either old or new PIN.

**Steps**
1. Start the already-approved “forgot PIN” / PIN reset path.
2. Complete the device authentication prompt.
3. Set a new PIN locally.
4. Open the vault using the new PIN.
5. Verify previous protected clips and drafts remain accessible and readable.
6. Verify the old PIN is rejected according to the existing reset behavior.
7. Confirm the open vault session remains usable and no draft returns to an older generation.

**Expected**
- Device authentication authorizes reset.
- The new PIN unlocks the existing vault.
- Existing encrypted clips and drafts remain accessible.
- The previous PIN is rejected; the operation does not replace or corrupt the active vault session or saved draft generation.

**Actual / status:** **PASS (owner-reported, 2026-12-17).** The owner reports successful completion of the on-device PIN-reset test. The owner additionally notes that the Clipboard section has no dedicated lock button; this UI note is recorded separately and does not change the reported reset result. No PIN, recovery secret, or clipboard text was shared.

### W4.5 — Legacy draft migration and BIN/TMP recovery
**Preconditions**
- First determine whether the device actually contains eligible legacy draft sources from an earlier app version.
- Do not create synthetic legacy files inside the real app data directory. Do not manually delete, rename, or modify any source file to force migration.

**Steps**
1. Open the vault through the normal application flow and allow its existing migration/recovery logic to run.
2. Establish whether eligible legacy draft_<id>.bin or draft_<id>.tmp sources actually exist, using only existing app diagnostics or information normally exposed by the app.
3. If eligible sources exist, verify their content is available after migration through the normal UI.
4. Where the app exposes diagnostics, verify the encrypted copy is written and read-back-verified before the legacy source is removed; verify BIN/TMP candidates and recovery behavior follow W2 rules.
5. Do not attempt to access private app storage through root, third-party tools, or destructive manual operations merely to force this test.

**Expected**
- Existing eligible drafts become available from encrypted storage.
- A legacy source is not deleted before encrypted copy verification.
- BIN/TMP recovery does not replace a valid final draft with a stale/incomplete candidate.
- If no eligible legacy sources are present, record **NOT APPLICABLE**; do not describe the migration as manually passed on this device.
- If the internal source-deletion ordering cannot be observed through existing diagnostics, record that sub-check as **BLOCKED**, not PASS.

**Actual / status:** **PASS (owner-reported, 2026-12-17).** The owner reports successful completion of the legacy migration and BIN/TMP recovery test. The owner also confirmed that all previously existing clips remained visible and unchanged after the app update. No private file contents or application secrets were requested or recorded.

### W4.6 — Performance and ClipLimits
**Preconditions**
- Record device manufacturer/model, Android version/API, free storage before testing, and whether the phone is otherwise idle.
- Use disposable test data only. Keep existing personal clips and drafts intact.
- Have sufficient free storage before attempting aggregate-size testing. Do not continue through warning signs or out-of-memory behavior.

**Steps**
1. **Ordinary profile:** use a protected draft of approximately 10–20 lines and 1,000–5,000 Unicode code points. Measure save completion and restore time; note any UI freeze.
2. **Per-clip near-limit profile:** in disposable content, approach (but do not exceed) about 80–90% of the limits: approximately 8,000–9,000 lines and/or 800,000–900,000 Unicode code points. Test the line and code-point dimensions separately if combining them creates excessive memory pressure. Verify exact content after encrypted save and restore.
3. **Clip-count profile:** only if safe and practical with disposable content, approach 240–270 clips out of 300. Record the count and any degradation.
4. **Aggregate-storage profile:** only if there is ample free storage and the data is disposable, approach approximately 80–90 MiB of the 100 MiB aggregate ceiling. Do not approach the actual ceiling or exceed it on the live vault. If this cannot be done safely, mark this sub-check BLOCKED.
5. Measure elapsed time for save, restore, and migration if migration is applicable. Observe UI responsiveness, abnormal memory growth, application restarts, storage warnings, and any visible data loss.

**Expected**
- Ordinary data saves/restores without noticeable interruption.
- Near-limit data below the configured caps remains intact through encrypted save/restore, with no older-generation overwrite.
- No truncation or automatic deletion occurs.
- Save/restore/migration timings and any UI or memory issues are recorded; production limits remain unchanged.

**Actual / status:** **PASS (owner-reported, 2026-12-17).** The owner reports successful completion of performance and ClipLimits validation without reporting a failure. Numerical elapsed times, free-storage figures, device memory readings, test data sizes, and device/API identity were not included in the result message, so this is recorded as an owner-reported functional PASS rather than a quantitative benchmark report.

### W4 result recording template
Use exactly one status for each test group: **PASS**, **FAIL**, **BLOCKED**, or **NOT APPLICABLE**. A CI pass must never be copied into the owner-phone result column.

| Test | Owner-phone status | Actual result / measurements |
|---|---|---|
| W4.1 Draft continuity | PASS | Owner-confirmed; the test was reported complete |
| W4.2 Android Force stop/restart | PASS | Real Force stop from Android settings; app relaunched locked; after vault authentication, latest edits in the same clip were present |
| W4.3 Natural lock/restore | PASS | Owner-confirmed; no dedicated lock button exists in Clipboard UI, retained as a UI note |
| W4.4 PIN reset | PASS | Owner-confirmed; no PIN or recovery secret was shared |
| W4.5 Legacy migration/BIN/TMP | PASS | Owner-confirmed; previously existing clips remained visible and unchanged after update |
| W4.6 Performance/ClipLimits | PASS | Owner-confirmed; numerical timings, size/counts, memory and free-storage readings were not supplied |

Owner phone results consolidated: 2026-12-17. Device manufacturer/model, Android version/API, free storage, and numerical performance readings were not provided. All six W4 statuses are recorded as owner-reported PASS. No PINs, keys, recovery secrets, or protected clipboard contents were requested or recorded.

### Final acceptance outcome
1. W4.1–W4.6 are recorded PASS based on the project owner's explicit report dated 2026-12-17. W4.2 also has a described actual Android Force stop/restart sequence.
2. The absence of a dedicated lock button in Clipboard UI is retained as a non-blocking UI note; no new control or placement change was made.
3. W4.6 is an owner-reported functional PASS, but no numeric timing, memory, or free-storage measurements were supplied. This is a reporting limitation, not an invented benchmark.
4. The independent final diff review against baseline 110e757ff0a8e0fb3ac54696807be2eb17ac5c8b is recorded below.
5. B2-4 is accepted for its defined scope. Do not modify main, create another branch, merge, or begin B2-5 as part of this closure.


## Final independent diff review — baseline 110e757ff0a8e0fb3ac54696807be2eb17ac5c8b
Compared the full branch tree against the exact main baseline using GitHub's compare result:
- Branch: phase8_3-b2-4-drafts-session.
- Final review starting point: documentation/tested source lineage from b2ee710f142b850270fbe4ca43ac777b14f276ce, followed by documentation-only W4 result updates.
- Branch was 123 commits ahead and 0 behind the baseline; the tree comparison contains **30 changed paths**, no deleted paths.
- The 30 paths are grouped below. The ZIP package contains these 30 changed/new repository paths only; the final report is separate.

### Application runtime and configuration — 17 paths
1. app/src/main/java/com/arabicsmart/keyboard/ArabicSmartKeyboardApplication.kt
2. app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftCoordinator.kt
3. app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftMaintenanceGate.kt
4. app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftRecord.kt
5. app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipDraftStore.kt
6. app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipEditSession.kt
7. app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipManager.kt
8. app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/EncryptedClipDraftStore.kt
9. app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/ClipEditActivity.kt
10. app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/FlingEditText.kt
11. app/src/main/java/com/arabicsmart/keyboard/keyboard/settings/ProtectionMessages.kt
12. app/src/main/java/com/arabicsmart/keyboard/keyboard/vault/VaultErrors.kt
13. app/src/main/java/com/arabicsmart/keyboard/keyboard/vault/VaultLockPreparation.kt
14. app/src/main/java/com/arabicsmart/keyboard/keyboard/vault/VaultManager.kt
15. app/src/main/java/com/arabicsmart/keyboard/keyboard/vault/VaultSession.kt
16. app/src/main/AndroidManifest.xml
17. app/build.gradle.kts

### Automated tests — 7 paths
Android instrumentation:
- app/src/androidTest/java/com/arabicsmart/keyboard/clip/ClipDraftPathsInstrumentedTest.kt
- app/src/androidTest/java/com/arabicsmart/keyboard/vault/VaultManagerInstrumentedTest.kt

JVM:
- app/src/test/java/com/arabicsmart/keyboard/ClipDraftCleanerTest.kt
- app/src/test/java/com/arabicsmart/keyboard/ClipDraftRecordTest.kt
- app/src/test/java/com/arabicsmart/keyboard/ClipDraftStoreTest.kt
- app/src/test/java/com/arabicsmart/keyboard/ClipEditSessionTest.kt
- app/src/test/java/com/arabicsmart/keyboard/VaultManagerTest.kt

### Infrastructure and CI — 4 paths
- .github/scripts/resolve-utp.init.gradle.kts
- .github/workflows/build.yml
- build.gradle.kts
- settings.gradle.kts

### Documentation — 2 paths
- ANDROID_SIGNING_SETUP.md
- B2-4_PROGRESS.md

### Security, storage, and manifest review
- The only AndroidManifest.xml change is android:name=".ArabicSmartKeyboardApplication". No permission declarations were added or changed; no new exported component or package identifier change appears in this diff.
- ClipLimits.kt is unchanged from the baseline: 300 clips, 10,000 lines per clip, 1,000,000 Unicode code points per clip, and 100 MiB aggregate text limit remain as before.
- The underlying AES-GCM implementation, EncryptedBlockFormat, EncryptedBlockWriter, and KeyWrapper implementation were not modified. EncryptedClipDraftStore uses the existing A1/AES-GCM block format and KeyWrapper, adding the purpose-specific DraftKeyWrapper domain label ASKDRAFT-KEY-V1. No algorithm, nonce/tag parameters, AAD format in the crypto core, or block-size change was made.
- The draft coordinator reuses the existing clip-io executor. No second executor was added for draft persistence.
- Legacy BIN/TMP sources are retained until their encrypted copy/recovery has been read back and verified; failed verification or failed source deletion prevents migration readiness.
- app/build.gradle.kts adds comments explaining the already-configured conditional signing behavior; it does not change the permanent key or certificate. The signing workflow verifies the existing approved certificate.
- The root Gradle repository changes and the UTP diagnostics init script/workflow changes are classified as infrastructure, not application behavior. They are kept separate from the application/test file list in the final report.

### Validation attribution and remaining reporting limits
- W3 code/test validation belongs to run 27 / commit b2ee710f142b850270fbe4ca43ac777b14f276ce: JVM 1193/1193; API 29 93/93; API 30 93/93; permanent-signed APK build/certificate/version verification/upload succeeded.
- The additional resetPinDuringEncryptedCoordinatorAutosaveKeepsSessionAndLatestGeneration testcase is present and passing in both API reports for that exact commit.
- Later commits for W4 status, this review, and final report update are documentation-only. No application source or test source changed after the run-27-tested commit, so the CI results are not misattributed to a later code change.
- W4 phone statuses are owner-reported. The report does not include device model/API, exact performance timing, memory usage, or pre-test free storage because these were not supplied.
- The dedicated lock button is absent from the Clipboard section, as reported by the owner; no UI button was added or moved during acceptance.
- The ZIP excludes .git metadata, build outputs, downloaded APKs, signing keys, Actions logs, local user data, and this standalone final report.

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


## Final package artifact
- `B2-4_FINAL_PATCH.zip` contains the 30 repository paths changed relative to the accepted baseline.
- SHA-256: `8fef908fdd6dda8449b93cca57e0070d3848383943c534242c6c6ecff3e4eda1` (467527 bytes).
- `B2-4_FINAL_REPORT.md` is separate and is not included in the ZIP.
