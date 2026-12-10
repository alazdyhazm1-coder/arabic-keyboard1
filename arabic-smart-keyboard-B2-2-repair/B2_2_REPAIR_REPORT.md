# Arabic Smart Keyboard — B2-2 corrective review slice

## Baseline

- Project source: `arabic-keyboard1-main (22).zip`.
- Checkpoint reference: `phase8_2-B2-2-clip-routing-CHECKPOINT1.zip`.
- The 22 files contained in CHECKPOINT1 were compared with the matching paths in project (22): all 22 are byte-for-byte identical. CHECKPOINT1 is therefore already integrated into the supplied project; this repair does not reapply or overwrite it as a separate patch.
- This package is an incremental corrective slice for B2-2, not a claim that the entire clipboard roadmap is complete.

## Changes

1. **Bind vault lifecycle to clipboard authorization and presentation**
   - `ClipVaultLifecycleBinding` registers with `VaultManager` lock and state listeners.
   - On lock, it calls `ClipAccessAuthority.revokeAll()` before requesting a clipboard refresh.
   - On vault state changes (including unlock), it requests a refresh so the clipboard view does not remain stale after returning from Protection.
   - `ClipRouterFactory` owns the binding; `ClipManager` supplies `notifyChanged`.

2. **Preserve the reason for access denial in the independent editor**
   - Added `ClipManager.runWithDenial`, retaining the existing `run` API for all existing callers.
   - `ClipEditActivity` uses the explicit denial callback while loading an existing clip. A locked/encrypted clip is no longer reported as “not found”.
   - The denial exception still aborts the loading lambda before draft cleanup, so a draft is not deleted merely because the vault is locked.

3. **Tests**
   - Updated `ClipRoutingStructureTest` for the lifecycle-aware factory wiring and the new denial-aware runner.
   - Added `ClipVaultLifecycleBindingTest` to verify that lock revokes grants before the refresh callback and that state changes request a refresh.

## Validation actually performed

- CHECKPOINT1 integration comparison: 22/22 files byte-for-byte identical.
- `ClipRoutingStructureTest`: 6/6 passed using the installed Kotlin compiler and a minimal local JUnit compatibility shim. This executes the test logic; it is not a Gradle test task.
- `ClipVaultLifecycleBindingTest`: passed when compiled and executed against the project's actual `ClipAccessAuthority`, `VaultSession`, `PurposeKeys`, `AesGcm`, and `KeyWrapper` source. Minimal stubs were used only for unrelated model types/JUnit because the Android/Gradle toolchain is unavailable here.
- Not run: full Gradle compilation, full JVM suite, Instrumentation on API 29/30, `assembleDebug`, APK signature checks, or physical-device tests. Gradle and Android SDK are not installed in this environment, and network access is unavailable. No result is claimed for those checks.

## Remaining clipboard roadmap

This slice does **not** complete the clipboard. Work remains staged and must follow the approved order:

1. B2-2 — finish integration, run the complete CI matrix, and verify on device.
2. B2-3 — gradual LEGACY migration and interruption/restart reconciliation.
3. B2-4 — encrypted drafts and editor/Bundle lifecycle.
4. B2-5 — enforce central authorization across all foreground/background operations and revalidate asynchronous results.
5. B3 — secure share/export temporary files and URI lifecycle.
6. C — independent DEK and cryptographic per-clip locking.
7. Clipboard lock UX/policies and the remaining approved clipboard/editor polish, without enabling system clipboard capture or screenshot retention.

Only after clipboard completion and verification should the project move to the emoji library.
