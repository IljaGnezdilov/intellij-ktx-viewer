# AGENTS.md

Working notes for AI coding agents. User-facing documentation lives in [README.md](README.md)
(English, canonical) and [README.ru.md](README.ru.md) (translation); this file covers how to
build, change and ship the plugin without breaking it.

## Project

IntelliJ IDEA plugin **KTX Viewer** (`org.cprime.ktxviewer`, group `org.cprime`): a read-only
viewer for Khronos texture containers — `.ktx` (KTX1) and `.ktx2` (KTX2) — that decodes ASTC,
Basis Universal UASTC, ETC1/ETC2 and uncompressed payloads to RGBA in pure Kotlin/Java. One
artifact serves IntelliJ IDEA 2025.2+ (`since-build=252`), i.e. 2025.2 through 2026.3 and newer.

## Non-negotiable constraints

- The plugin is **read-only**. Never add code that writes or modifies textures.
- **No internal platform API.** `verifyPlugin` fails on `INTERNAL_API_USAGES` and the
  Marketplace review rejects such builds.
- Do not rename the plugin id, the `org.cprime.ktxviewer` package or the vendor metadata.
- Releases must stay compatible with **build 252**: compile against the 2025.2 IDE.
- **Bytecode target is Java 21, never 25.** 2025.2–2026.1 run on JBR 21; Java 25 classes fail
  there with `UnsupportedClassVersionError` before any plugin code runs. JDK 25 is only the
  compiler (`jvmToolchain(25)` + `jvmTarget = JVM_21`). Do not drop 2025.2 from the Verifier
  matrix.
- **Kotlin API level is pinned to 2.1** (`apiVersion`/`languageVersion`): 2025.2 bundles
  stdlib 2.1.20 and the stdlib is not packaged with the plugin.
- Decoders must keep **integer arithmetic end to end**. They are ports of reference decoders
  (see [THIRD-PARTY.md](THIRD-PARTY.md)); any "simplification" that changes rounding will break
  the pixel-exact comparison against the reference output.
- No native libraries and no downloaded tools. Zstandard is decoded by the bundled pure Java
  `aircompressor`; do not replace it with a JNI/CLI dependency.
- Do not register a **text/language** `FileType` for `.ktx`/`.ktx2`: the file type in `plugin.xml`
  points at `KtxFileType`, which is binary and read-only on purpose, so textures are never indexed,
  never opened as text and never treated as source. Keep `isBinary()`/`isReadOnly()` true; the
  extension registration is also what stops the Project view's "Open" action from showing the
  "Register New File Type Association" dialog (`FileTypeChooser`) before an editor is picked.

## Environment

- Windows, PowerShell; invoke `.\gradlew.bat`.
- JDK 25 (`jvmToolchain(25)`) compiling to Java 21 bytecode; Gradle wrapper 9.4.1;
  IntelliJ Platform Gradle Plugin 2.20.1; Kotlin 2.4.21 (language/API 2.1);
  `io.airlift:aircompressor:2.0.3`.
- By default the build targets the **downloaded 2025.2** (build 252) distribution, so the
  artifact is binary compatible with every supported IDE. `-PtargetIde=local` switches to the
  locally installed IDE behind `-PidePath` (default
  `D:/Program Files/JetBrains/Toolbox2/IntelliJ IDEA Community Edition`) for the dev loop.
- IntelliJ IDEA Community is not published after 2025.2: for newer releases the build and the
  Verifier use the unified `IntelliJPlatformType.IntellijIdea` product
  (`communityAvailable(...)` in `build.gradle.kts` picks the right one).

## Commands

| Task | Command |
| --- | --- |
| Compile | `.\gradlew.bat compileKotlin` |
| All tests | `.\gradlew.bat test` |
| One test | `.\gradlew.bat test --tests "org.cprime.ktxviewer.decode.SyntheticTextureTest"` |
| Real-asset PSNR check | `.\gradlew.bat test --tests "*SampleOracleTest" "-Dktx.samples=E:/path/to/textures"` |
| Release build (2025.2, default) | `.\gradlew.bat clean build buildPlugin` |
| Dev build against the local IDE | `.\gradlew.bat -PtargetIde=local buildPlugin` |
| Plugin Verifier (2025.2, 2026.2, 2026.3) | `.\gradlew.bat verifyPlugin` |
| Metadata/structure checks | `.\gradlew.bat verifyPluginStructure verifyPluginProjectConfiguration` |
| Sandbox with a texture | `.\gradlew.bat runIde -Psample=path/to/texture.ktx2` |

Quote paths in PowerShell: `-Dktx.samples=...` and `-Dktx.file=...` must be quoted as a whole
argument, otherwise PowerShell splits the argument at `=`. The first build against 2025.2
downloads that distribution (~1.3 GB); the Verifier downloads 2026.2 and 2026.3 as well.
Artifact: `build/distributions/ktx-viewer-<version>.zip`.

## Source map

```
parse/   KtxReader       KTX1/KTX2 header, level index, DFD, key/value data, lazy level
                         payloads (ZLIB via java.util.zip, Zstandard via aircompressor),
                         LRU cache of inflated levels
         TextureFormat   Vulkan/OpenGL format -> codec, block geometry, channel layout,
                         punch-through alpha flag
         Dfd, Kvd, VkFormatNames, GlFormatNames
decode/  TextureDecoder  dispatch + parallel strip decoding (one decoder instance per strip;
                         decoders keep mutable state and are not thread safe)
         AstcDecoder     ASTC LDR port of android_astc_decomp.cpp
         UastcDecoder    UASTC 4x4 LDR, port of basisu_transcoder's unpack_uastc
         EtcDecoder      ETC1/ETC2/EAC, port of ETCPACK
         AstcCommon      BISE tables, partition patterns, interpolation
         AstcSequenceTables  generated trits/quints tables
         UncompressedDecoder, DecodedImage
ui/      ImageCanvas     zoom/pan/checkerboard/pixel hover/offscreen renderable;
                         silent fit (`fitSilently`) for state changes
         ChannelRender    RGB/R/G/B/A views
         KtxInfoPanel     metadata panel
         KtxToolbarButton flat button (port of XlsToolbarButton): self-painted hover/pressed
                          tints, square icon mode, disabled-icon sync
         KtxToggleButton  flat square icon toggle (port of XlsToggleButton; compare "Sync
                          views"): normal/selected icon slots, self-painted pressed state
         KtxColorSwatchButton flat square icon-only colour swatch button: rebuilds its icon
                          over a transparency checkerboard when the colour changes
         KtxToolbarLayout toolbar LayoutManager (port of XlsHeaderLayout): left group plus
                          actions pinned right, actions wrap below when the width is tight
         KtxToolbar       toolbar factory: iconButton / labeledButton / toggle / slider /
                          colorSwatch (icon, tooltip, accessible name, margin, listener)
         UvViewSync       UvView/UvViewMath (UV <-> transform); UvViewSync (two-canvas sync,
                          re-entrancy guard)
editor/  KtxFileEditorProvider / KtxFileEditor / KtxEditorPanel / KtxEditorState
                          single-view editor; KtxEditorState carries no compare fields
         KtxDiffFileEditorProvider / KtxDiffFileEditor / KtxDiffEditorState
                          comparison tab (editor id ktx-diff-viewer, HIDE_OTHER_EDITORS);
                          provider accepts only KtxDiffVirtualFile; view state is carried by
                          FileEditor.getState/setState and cached on KtxDiffVirtualFile.lastState
                          so split/move preserve it
         KtxDiffVirtualFile / KtxDiffFileType
                          synthetic LightVirtualFile + VirtualFileWithoutContent and the
                          unregistered binary/read-only "KTX Comparison" type
         KtxOverlay       DiffViewMode (NORMAL/SUBTRACT), SubtractStage (BEFORE/COMPARE/
                          AFTER), OverlayMath (threshold, max-channel delta, SrcOver,
                          nearest-neighbour), OverlaySource (per-texel delta mask + render)
         KtxDiffPanel     comparison tab content: two sides in a JBSplitter, Sync views
                          toggle, UvViewSync wiring, captureState/restoreState; two modes
                          NORMAL/SUBTRACT; SUBTRACT hides one side of the JBSplitter via
                          isVisible and shows one viewport with stage slider, threshold slider
                          and match colour swatch; view continuity: silent fit on NORMAL <->
                          SUBTRACT (fitOnModeChange: immediate fit + one-shot resize correction,
                          cancelModeFitListener), one-shot sync on stage transitions
                          (applyViewAfterLayout); toolbar leftCount = 5:
                          syncToggle, subtractToggle, stageSlider, thresholdSlider,
                          thresholdValueLabel | swatchButton, back
         KtxDiffSidePanel one side: own combos/canvas/decode/LRU 128 MiB, own error card;
                          setDisplayOverride/clearDisplayOverride swap the canvas pixels
                          without touching current, cache or combos
         KtxCompareFilesAction / KtxCompareActionInstaller
                          replaces CompareTwoFiles (Ctrl+D) via ActionManager.replaceAction
                          and opens a comparison tab for exactly two KTX files in the
                          Project view; delegates everything else to the original
         KtxDiffTool / KtxDiffViewer
                          EP com.intellij.diff.DiffTool (Git Log/Local Changes diffs);
                          FrameDiffTool + SuppressiveDiffTool(BinaryDiffTool); sides come from
                          FileContent.getFile(); embeds KtxDiffPanel(showBackButton = false)
         KtxErrorText     shared describeError
KtxViewerBundle (messages + _ru bundle)
```

## Decoder notes (hard-won)

- ASTC colours are interpolated in 16 bits: `c0 = (e0 << 8) | e0` (or `| 0x80` for sRGB), then
  `(c0*(64-w) + c1*w + 32) / 64`, then `>> 8`. An 8-bit lerp differs by ±1 on many texels.
- Endpoint unquantization (`unquantizeEndpoints`) is indexed by
  `rangeCase = numBits*2 - (trit ? 2 : 1)` and uses `Ca = {204,113,93,54,44,26,22,13,11,6,5}`
  with the bit patterns `000000000`, `000000000`, `b000b0bb0`, `b0000bb00`, `cb000cbcb`,
  `cb0000cbc`, `dcb000dcb`, `dcb0000dc`, `edcb000ed`, `edcb0000e`, `fedcb000f`. An off-by-one
  in that table silently corrupts roughly half of the blocks.
- `bitTransferSigned` puts the **base** into the second argument: the base is
  `(v0 >> 1) | (v1 & 0x80)` and the offset is `signExtend6(v1 >> 1)`. Swapping the two values of
  the pair breaks CEM 5/9/13 blocks only.
- Trit/quint integer sequences are one continuous bit stream per sequence: reset the stream once
  per sequence, not once per 5/3-value block.
- Partition patterns double the texel coordinates only when `blockWidth*blockHeight < 31`.
- UASTC weight/endpoint bit streams are LSB-first over the 128-bit block; the weight stream is
  read backwards from bit 127.
- ETC pixel index bits are always at `x*4 + y` / `16 + x*4 + y`; the `unscramble = {2,3,1,0}`
  permutation applies only to ETC1/differential blocks.
- ETC2 + EAC blocks are **alpha first, colour second** (8 + 8 bytes); the opposite order decodes
  to stripes. EAC alpha has no multiplier: byte 0 is the base, the low nibble of byte 1 is the
  table codeword, the rest is unused, then 48 selector bits in raster order, MSB first.
- In ETC2 planar mode the low 32-bit word is used **without** restuffing: its fields stay at
  `31..25`, `24..19`, `18..13`, `12..6`, `5..0`. Using the packed 57-bit offsets shifts blue by a
  bit and turns a gradient into a steep blue ramp.
- Punch-through ETC2 (`0x9276`): bit 33 is the *opaque* bit, not the differential bit. Mode
  selection (T/H/planar/differential) is the same as plain ETC2; table 149 drops the middle two
  modifiers, and an index of (msb=1, lsb=0) decodes to transparent black when the block is not
  opaque.

## Version and metadata

`version = "0.1.0"` in `build.gradle.kts` is the **only** place with the version. Everything
else derives from it:

- `patchPluginXml` injects `<version>`, `<description>`, `<change-notes>`, vendor and
  `since-build` into the packaged `plugin.xml`; `src/main/resources/META-INF/plugin.xml` has no
  `<version>` element on purpose;
- the artifact name comes from the Gradle project version;
- `install-plugin.ps1` picks the newest `build/distributions/ktx-viewer-*.zip` when `-Zip` is
  not given;
- both READMEs use the `<version>` placeholder.

When releasing: bump the one line, update `changeNotes` in `build.gradle.kts` (Marketplace shows
it), and leave `plugin.xml` alone.

## Tests and visual artifacts

- Plain logic tests use JUnit 5; platform tests extend `BasePlatformTestCase`
  (JUnit 4 + `testFramework(TestFrameworkType.Platform)`), which means JUnit 3 style assertions:
  `assertTrue(message, condition)`, not `assertTrue(condition, message)`.
- Fixtures are generated on the fly (`TestTextures.kt`: KTX1 RGBA8 and ASTC void-extent blocks),
  so no game assets are committed. `src/test/resources/fixtures/etc/*.ktx` are real
  `EtcTool.exe` (etc2comp) output for `expected.png`, a small generated gradient; `EtcFixtureTest`
  gates the ETC decoders at 34/42/42 dB. Regenerate them with
  `EtcTool.exe expected.png -format ETC1|RGB8A1|RGBA8 -output <name>.ktx` if the decoders change.
- `SampleOracleTest` is opt-in (`-Dktx.samples=<dirs>`, `-Dktx.samples.limit`,
  `-Dktx.samples.minPsnr`) and compares decoded textures with sibling PNGs. Some game assets have
  PNGs that no longer match their KTX (alpha masks, re-exported decals), so the default pass mark
  is a loose 25 dB; it is a smoke test, not an exactness test.
- `DebugDumpTest` is a development helper: `-Dktx.dump=<file>` writes the decoded PNG to the temp
  dir, `-Dktx.file=<file> -Dktx.oracle=<prefix>` compares texels against a raw RGBA dump produced
  by an independent decoder. `AstcDecoder.diagnostics` fills `lastBlockDescription` per block.
- Comparison tests: `KtxCompareTest` (comparison tab: state round trip, sync default and
  restore, Single view closing the tab and opening the left texture, broken side error card,
  panel without the back button keeping sync and hiding Single view, offscreen render to
  `build/reports/render/compare.png`), `KtxCompareFilesActionTest` (two-KTX interception,
  anchor/lead order, delegation to the original action), `KtxDiffEditorStateTest` (editor
  state transfer/cache, canBeMergedWith, pending scale; no provider XML),
  `KtxSubtractCompareTest` (subtract mode/stages, overlay resampling/threshold/colour,
  fit on mode entry for both sync states and on return to NORMAL for both sides with live sync
  still working after return, late-splitter-expansion race tests for the entry and the return
  fit (event queue drained before layout; failed on a fit computed on the old bounds), one-shot
  sync on stage transitions, re-entry after a remembered AFTER stage keeping the entry fit
  (the stage reset arms no stage sync), broken-side fallbacks, coalescing, dispose, offscreen
  renders `build/reports/render/compare-subtract*.png`),
  `KtxOverlayTest` (JUnit 5 overlay math: threshold scaling, max-channel delta, SrcOver,
  nearest-neighbour).
  `KtxCompareTest.diffToolbarControls` finds the diff toolbar controls as two
  `KtxToggleButton`s (sync and subtract, picked by icon) and two `KtxToolbarButton`s (match
  colour swatch and Single view, picked by type/icon), and checks tooltip, accessible name,
  empty `text` and icon — not `text`.
- Toolbar tests: `KtxToolbarLayoutTest` (JUnit 5 geometry: one row with right-pinned actions,
  actions wrapping below the left group, multi-row wrap, preferred height growing as the width
  drops, no overlaps, hidden left-group components skipped), `KtxToolbarButtonTest` (flat flags,
  square and text preferred sizes, disabled icon, click action, hover/pressed/idle/disabled
  paints), `KtxToggleButtonTest` (icon slots and disabled variants, square size, flat flags,
  painted selected state, click-driven toggle), `KtxColorSwatchButtonTest` (flat square
  icon-only swatch, tooltip as accessible name, icon rebuild on colour change, click action,
  slider factory), `KtxToolbarTest` (editor toolbar built on
  `KtxToolbarLayout`; every toolbar button is a flat square icon-only `KtxToolbarButton` whose
  tooltip doubles as the accessible name and matches the expected `AllIcons` icon; error-card
  buttons keep visible captions with leading icons; the narrow toolbar wraps actions below the
  left group).
- Diff tool tests: `KtxDiffToolTest` (canShow matrix for local and revision pairs against
  mixed, empty and DocumentContent sides, three-content and no-project requests;
  BinaryDiffTool suppression in any tool order; pixel-exact decode of revision contents;
  sync and subtract toggles found by icon, match colour swatch hidden in NORMAL and hidden
  Single view button, default Sync views; dispose safety; EP registration and order
  before BinaryDiffTool; offscreen render to `build/reports/render/diff-tool.png`).
- After canvas changes, run `test` and inspect `build/reports/render/*.png` (including
  `compare.png`, `compare-subtract*.png` and `diff-tool.png`).

## Release checklist

Only when explicitly asked to release:

1. Bump `version`, write `changeNotes` in `build.gradle.kts`.
2. Release build against 2025.2 (the default command); tests must be green.
3. `verifyPlugin` against 2025.2, 2026.2 and 2026.3 (configured in `pluginVerification`).
   Requirements: **Compatible, 0 internal API usages, 0 deprecated API usages**.
4. `git tag -a v<version>` and
   `gh release create v<version> "build/distributions/ktx-viewer-<version>.zip" --title ... --notes-file ...`.
5. The first Marketplace upload is manual (the plugin page's "Upload" button); later versions can
   use `.\gradlew.bat publishPlugin -PintellijPlatformPublishingToken=...`. The token must never be
   committed.

## Pitfalls

- `buildSearchableOptions` is disabled on purpose; do not re-enable it.
- `kotlin.stdlib.default.dependency=false` — the Kotlin stdlib ships with the platform; never
  bundle a second copy. `buildPlugin` must keep aircompressor in `lib/` and nothing else.
- `idea-version since-build="252"` is set explicitly. Removing it would default to the major of
  the build IDE (263 when building against 2026.3) and silently drop every older IDE.
- Kotlin warns that language version 2.1 is deprecated; that warning is expected and can only be
  removed by raising the minimum IDE.
- The configuration cache is disabled for the platform plugin; do not enable it blindly.
- KTX2 supercompression values are `0 = none`, `1 = BasisLZ`, `2 = Zstandard`, `3 = ZLIB`
  (the KTX2 spec enum, not the order used by older notes in this project).
- `DecodedImage.toBufferedImage` copies through `DataBufferInt`; never use `setRGB` per pixel.
- Non-sRGB `interpolate` must use `(low << 8) | low`, sRGB `| 0x80`.
- Keep `TextureDecoder` creating one decoder per strip: the decoders hold scratch arrays and
  reusing an instance across threads corrupts output (`ArrayIndexOutOfBoundsException`).
- `ZstdDecompressor` is **stateful** (one frame decoder with literals/offset/FSE state). Never
  share an instance between threads: the diff view decodes both sides in parallel and a shared
  instance fails with `MalformedInputException: Bit stream is not fully consumed`. Create one per
  level; `ZstdTextureTest` guards this with a concurrent decode test.
- The `ktx-viewer` editor is registered for the `KTX Texture` file type and still checks the
  extension in `accept()`, so another plugin that wins the extension association does not hide the
  viewer. Never turn `KtxFileType` into a text type: that would index textures and offer the text
  editor as the default.
- Each compare side owns its own `KtxTexture` and its own 128 MiB LRU cache; never share a
  texture or a decompressor between sides (`ZstdDecompressor` is stateful, see above).
- `ImageCanvas.setUvView` is a silent apply: it notifies `onZoomChanged` and repaints, not
  `onViewChanged`. `onViewChanged` fires only for user/command view changes (pan, wheel, zoom
  buttons, fit, 1:1). The sync invariant is matching UV centre and `spanU`; the target scale is
  clamped into `[0.02, 32]`, so on a clamp the centre stays exact while the visible width may
  diverge. Because a mip/layer/face/slice change re-shows the image silently, the side reports
  it through `KtxDiffSidePanel.onImageShown` and `KtxDiffPanel` re-runs
  `syncFromLeft`/`syncFromRight` when Sync views is enabled, so both sides stay aligned
  without user interaction.
- `CompareTwoFiles` (Ctrl+D, "Compare File Paths") is replaced once per classloader by
  `KtxCompareFilesAction` through the public `ActionManager.replaceAction`, installed from
  `KtxCompareActionInstaller` (a `postStartupActivity`). It opens the comparison tab only for
  exactly two distinct `.ktx`/`.ktx2` files selected in the Project view tree; the selection
  anchor is the left side and the lead is the right side, falling back to `VIRTUAL_FILE_ARRAY`
  order when the tree paths cannot be resolved. `update()` always delegates to the original,
  and every other context (0/1/3+ files, non-KTX, directories, another component) delegates
  to the original action unchanged — do not add a separate plugin action on Ctrl+D, that
  conflicts with the keymap and ignores user remaps.
- The comparison tab is backed by `KtxDiffVirtualFile`: a `LightVirtualFile` +
  `VirtualFileWithoutContent` with the unregistered binary/read-only `KtxDiffFileType`, served
  by `ktx-diff-viewer` (`KtxDiffFileEditorProvider`, `HIDE_OTHER_EDITORS`).
  `KtxFileEditorProvider.accept` must reject `KtxDiffVirtualFile`: the synthetic file name
  ends with the right texture's extension, so the texture provider would otherwise claim the
  tab. The tab is ephemeral: it is not restored after an IDE restart, and every Ctrl+D opens
  a new tab (duplicates are not searched for).
- Do not add `FileEditorProvider.readState/writeState` to `KtxDiffFileEditorProvider`: the old
  `readState` overload is deprecated in 263 and there is no 252-compatible replacement; state
  transfer (split/opposite tab group) goes through `KtxDiffFileEditor.getState` caching into
  `KtxDiffVirtualFile.lastState`, read by the editor constructor (and kept fresh by the panel's
  `onStateChanged` callback for `openInRightSplit`/New Window). New comparisons default to
  `syncViews = true`; a restored/cached state keeps the stored value (false stays false). The
  tab is still ephemeral (`mock://` light file is not resolvable on restart).
- All three toolbars (`KtxEditorPanel`, `KtxDiffSidePanel`, `KtxDiffPanel`) are a single
  `JPanel(KtxToolbarLayout(leftCount = N))`: N is 10 for the editor and side panels (counting the
  hidden layer/face/slice pairs) and 5 for the diff panel (sync toggle, subtract toggle, stage
  slider, threshold slider, threshold value label). Do not replace the layout with
  `FlowLayout` (always reports one row, so the wrapped rows are clipped and the preferred height
  goes stale) or `BorderLayout` with WEST/EAST (the groups overlap instead of wrapping when the
  toolbar narrows). Toolbar controls come only from `KtxToolbar` (`iconButton`, `labeledButton`,
  `toggle`, `slider`, `colorSwatch`), which wires the icon, tooltip, accessible name, margin and
  listener the same way. Icon-only buttons carry no text — the caption is the tooltip (and the
  accessible name); only the error card uses `labeledButton` with a visible caption and a leading
  icon.
- `KtxToolbarButton` and `KtxToggleButton` are flat subclasses that paint their own hover and
  pressed tints (`JBUI.CurrentTheme.ActionButton`) and sync `disabledIcon` via
  `IconLoader.getDisabledIcon`: the platform UI paints no checked state for a flat toggle and no
  hover/pressed tint for a flat button. Both are ports of `XlsToolbarButton`/`XlsToggleButton`
  in xls-plugin. `KtxToggleButton` is icon-only with `normalIcon`/`selectedIcon` slots
  (`selectedIcon` defaults to `normalIcon`) and is always square. Do not replace them with plain
  `JButton`/`JToggleButton`. `KtxColorSwatchButton` extends `KtxToolbarButton` and repaints its
  icon (colour over a checkerboard) whenever `color` changes. It is the one exception to the
  "tooltip = accessible name" convention: in the comparison toolbar its `accessibleName` is
  `compare.matchColor` while the tooltip is `compare.matchColor.tooltip`; the panel exception is
  pinned by `KtxCompareTest.testPanelWithoutBackButtonKeepsSyncAndHidesExitButton`, the factory
  default (`accessibleName == tooltip`) by
  `KtxColorSwatchButtonTest.testTooltipDoublesAsAccessibleName`, and `KtxDiffToolTest` only pins
  the swatch being hidden in NORMAL. Do not "align" the swatch to the convention, that breaks the
  a11y name.
- `AllIcons.Diff.Compare` and `AllIcons.Actions.ShowDiff` do not exist in the 2025.2 (252)
  platform API, so the Sync views toggle uses `AllIcons.Diff.ArrowLeftRight` (Single view uses
  `AllIcons.Actions.Back`) and the Subtract comparison toggle uses `AllIcons.Actions.Diff`.
  Compiling against 252 catches any icon that ships only in newer IDEs.
- In SUBTRACT the hidden side stays in the `JBSplitter` and is toggled with `isVisible` plus
  `revalidate`/`repaint`: the visible child gets all the space and the splitter keeps its
  proportion, while both canvases stay alive with bounds. This is the supported SUBTRACT path;
  do not remove/re-add sides or replace the splitter.
- `com.intellij.ui.ColorChooser` is deprecated — the match colour dialog goes through
  `ColorChooserService.instance.showDialog(..., enableOpacity = true)`. `KtxDiffPanel.pickColor`
  is the seam tests replace to avoid the modal dialog; do not open the platform dialog directly
  from tests.
- Subtraction overlay: `OverlaySource` is built off the EDT and cached by image identity
  (`before === ... && after === ...`); a single-slot queue coalesces requests (the last one wins)
  and only `render` reruns for a new threshold or match colour. `overlayGeneration` is bumped
  only on invalidation (leaving SUBTRACT, a stage change, `dropOverlay`, dispose); image,
  threshold and colour changes enqueue with the current generation, and FIFO order plus the
  identity check keep the latest request effective. A side showing its error card is not
  overlay-eligible (`overlayEligible()`, `onErrorShown` -> `dropOverlay()`); returning to a valid
  level rebuilds the overlay, including a cached level, whose cache hit also restores the image
  card (`errorShown = false`, `showCard(CARD_IMAGE)`). The side display override
  (`setDisplayOverride`/`clearDisplayOverride`) changes only what the canvas paints: `current`,
  the LRU cache and the combos stay untouched.
- View continuity: entering SUBTRACT silently fits the visible (left) canvas into the
  full-width viewport, returning to NORMAL silently fits each side into its own half
  independently of Sync views, and the old exit carry-over sync is gone. Mode-change fits go
  through `KtxDiffPanel.fitOnModeChange`: an immediate `ImageCanvas.fitSilently()` on the
  current bounds plus a one-shot `componentResized` corrective listener (`modeFitListeners`)
  that refits on the final bounds and removes itself; `cancelModeFitListener` replaces the
  pending listener on the next mode change, is also called for the right canvas on SUBTRACT
  entry (a leftover listener from an earlier exit must not fire when the hidden side expands on
  a stage change), and `dispose` cancels every listener. The resize listener is the fix for the
  fit race: the splitter's expansion layout pass is not ordered against queued EDT tasks, so a
  fit queued with `invokeLater` (the old `applyViewAfterLayout` path) runs on the half-width
  bounds and is never recomputed; `validate()` is no substitute -- it is a no-op without a peer
  (headless panel), `validateTree()` recurses only into invalid children, and `JBSplitter`
  assigns bounds to the visible child without revalidating its inner layout, so a resize event
  is the only deterministic "bounds are final" signal. Until that resize event lands, the
  immediate fit still reflects the pre-layout bounds, so the view temporarily matches the stale
  width; a normal EDT cycle drains layout and resize events before painting, so no such frame
  is shown, but a deferred layout pass would paint a stale-width frame. Known limitation: if
  the canvas never resizes after a mode change (hidden or unlaid-out panel), the armed
  listener stays until the next mode change or `dispose`, and an unrelated resize in between
  refits and wipes any manual pan/zoom. Do not replace `fitSilently` with the public `fit()` on
  mode changes: `onViewChanged` feeds the live `UvViewSync`, so one side's fit would overwrite
  the other's. A canvas that has no image yet is skipped: the initial pending fit applies on
  the current bounds once the image is shown. Stage transitions inside SUBTRACT keep the
  one-shot sync (`syncFromLeft` into AFTER / `syncFromRight` out of AFTER) when sync is enabled,
  and it must wait until the target canvas has bounds (`applyViewAfterLayout`), because
  `ImageCanvas.setUvView` is a no-op while the canvas is not laid out. The stage reset on mode
  entry passes COMPARE as the previous stage, so it arms no stage-transition sync: a remembered
  AFTER (leaving SUBTRACT keeps the stage) must not queue `syncFromRight` over the entry fit
  when the bounds stay unchanged. Live pan/zoom sync is unchanged in NORMAL, including after
  returning from SUBTRACT. In SUBTRACT the comparison is always raw R,G,B,A, while the overlay is
  drawn through the left side's channel selector (`showCurrent` -> `ChannelRender`).
- `KtxEditorPanel`/`KtxEditorState` are single-view only: the in-editor Compare button, file
  chooser, `startCompare`/`exitCompare`/`isComparing` and the compare fields of
  `KtxEditorState` are gone; comparison state lives in `KtxDiffEditorState`. The Single view
  button closes the comparison tab and opens the left texture (`closeFile` +
  `OpenFileDescriptor(project, left).navigate(true)`, deferred with `invokeLater`). A side that
  fails to decode shows its error card on that side only and the panel stays alive; there is no
  silent fallback to single view.
- VCS diffs go through `KtxDiffTool`, registered in plugin.xml as
  `<diff.DiffTool implementation="org.cprime.ktxviewer.editor.KtxDiffTool"/>` in the
  `com.intellij.diff.DiffTool` extension point, so the tool class must stay `public`.
  `com.intellij.diff.impl.DiffToolSubstitutor` is `@ApiStatus.Internal` and is forbidden
  (`verifyPlugin` fails on internal API usages); use `SuppressiveDiffTool` instead.
- `KtxDiffTool.getSuppressedTools()` returns `[BinaryDiffTool]` on purpose: the saved tool
  order (`DiffSettingsHolder.DiffSettings.diffToolsOrder`) can put the built-in binary tool
  above the EP tool, and the platform applies suppression after the order pass
  (`DiffUtil.filterSuppressedTools` matches concrete tool classes), so the KTX tool still
  wins for KTX pairs in any order. Non-KTX requests are unaffected. Do not drop the
  interface.
- Version bytes come from `FileContent.getFile()`: the platform itself materializes Git
  objects and index blobs into binary `VirtualFile`s wrapped as `FileContent`. Do not try to
  read `DocumentContent`: Local History revisions arrive as decoded text documents whose
  original bytes are not publicly reachable, so they legitimately fall back to the native
  diff. `KtxDiffTool.canShow` must stay metadata-only (file type/extension, validity, not a
  directory) — no bytes, no disk reads; the side panels decode lazily.
- Diff viewer lifecycle: the platform calls `DiffViewer.dispose()` from
  `DiffRequestProcessor.DefaultState.destroy()` when the diff tab closes;
  `KtxDiffViewer.dispose()` is idempotent, detaches the panel's status callback and disposes
  the embedded `KtxDiffPanel`. `KtxDiffPanel` has two consumers — `KtxDiffFileEditor`
  (`showBackButton = true`: Single view button and `onStateChanged` caching) and
  `KtxDiffViewer` (`showBackButton = false`: no Single view button, viewer-owned status line)
  — so changing its contract means updating both consumers, `KtxCompareTest` and
  `KtxDiffToolTest`.
- Git normalizes line endings via `.gitattributes`; the working tree may show CRLF. Do not
  reformat files just to change line endings.
