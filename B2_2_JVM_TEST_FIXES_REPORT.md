# B2-2 — JVM test failure fixes

## Basis
Inspected the uploaded `jvm-test-reports-234.zip` JUnit XML reports (run 234). The report set contains 1,144 tests and exactly 3 failures, with no errors or skipped tests.

## Files changed

1. `app/src/test/java/com/arabicsmart/keyboard/ClipEditConfigTest.kt`
   - Corrected `rowHasNoRowLevelTouchHandlerAndTheMoreButtonFillsTheRowHeight`.
   - The old assertion prohibited `card.setOnClickListener` anywhere in `rowView`, contradicting the explicitly intended manage-mode behavior and the companion test `manageModeMakesTheWholeRowIncludingTheCheckboxSelectable`.
   - The revised assertion distinguishes the branches: the management branch must make the full card selectable; the ordinary branch must not attach a click handler to the card and keeps paste/long-press handling on the text column.

2. `app/src/test/java/com/arabicsmart/keyboard/ClipPanelStructureTest.kt`
   - Corrected the source path for `ClipRouterFactory.kt` from `keyboard/ClipRouterFactory.kt` to `keyboard/clip/ClipRouterFactory.kt`.
   - The XML showed a `FileNotFoundException` at this incorrect test path; production source is under the `clip` package directory.

3. `app/src/test/java/com/arabicsmart/keyboard/SecureClipRepositoryTest.kt`
   - Corrected `deletionNeverBypassesLockedClipsIndividuallyOrInBulk` to call `repo.deleteUnpinned(session)`.
   - The test creates an ordinary ACTIVE encrypted clip using the open vault `session`, then previously attempted bulk deletion without passing that session. The access policy correctly denies deletion of ACTIVE non-individually-locked clips without an open vault session, so the report was empty (`expected [1], was []`). The test now supplies the same session used to create the clip while still verifying that the individually locked clip is skipped without a per-clip grant.

## Verification performed
- Parsed all XML files in the uploaded report archive: 1,144 tests, 3 failures, 0 errors, 0 skipped.
- Confirmed the exact failure messages and source line locations from the three failing test cases.
- Confirmed the referenced production file exists at `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipRouterFactory.kt`.
- Reviewed the `rowView` manage-mode and ordinary-mode branches and the `ClipAccessAuthority` access rules against the failing assertions.
- Checked the edited test snippets for the intended branch/path/session corrections.

## Not run
- Gradle/JVM tests and Android build were not run: this reconstructed working tree does not contain `gradlew`, and no system `gradle` executable is available in the environment.
- No claim is made that the tests now pass; confirmation requires the next CI run.

## Scope and limitations
- This package changes test sources only; no production behavior was changed.
- Reconstructed baseline: local source assembled from the previously supplied project archive and follow-up repair/compile-fix packages. It was not fetched directly from the private GitHub repository during this operation. Apply only over the matching source state/branch used for CI run 234.
