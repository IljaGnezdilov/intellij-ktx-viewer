# AGENTS.md

Working notes for AI coding agents. User-facing documentation lives in [README.md](README.md)
(English, canonical) and [README.ru.md](README.ru.md) (translation); this file covers how to
build, change and ship the plugin without breaking it.

## Project

IntelliJ IDEA plugin **KTX Viewer** (`org.cprime.ktxviewer`, group `org.cprime`): a read-only
viewer for Khronos texture containers — `.ktx` (KTX1) and `.ktx2` (KTX2) — that decodes ASTC,
Basis Universal UASTC, ETC1/ETC2 and uncompressed payloads to RGBA in pure Kotlin/Java. One
artifact serves IntelliJ IDEA 2025.1+ (`since-build=251`), i.e. 2025.1 through 2026.3 and newer.

## Non-negotiable constraints

- The plugin is **read-only**. Never add code that writes or modifies textures.
- **No internal platform API.** `verifyPlugin` fails on `INTERNAL_API_USAGES` and the
  Marketplace review rejects such builds.
- Do not rename the plugin id, the `org.cprime.ktxviewer` package or the vendor metadata.
- Releases must stay compatible with **build 251**: compile against the 2025.1 IDE.
- **Bytecode target is Java 21, never 25.** 2025.1–2026.1 run on JBR 21; Java 25 classes fail
  there with `UnsupportedClassVersionError` before any plugin code runs. JDK 25 is only the
  compiler (`jvmToolchain(25)` + `jvmTarget = JVM_21`). Do not drop 2025.1 or 2025.2 from the
  Verifier matrix.
- **Kotlin API level is pinned to 2.1** (`apiVersion`/`languageVersion`): 2025.1+ bundles
  stdlib 2.1.x (2.1.10 in 2025.1, 2.1.21 in 2025.2) and the stdlib is not packaged with the
  plugin.
- Decoders must keep **integer arithmetic end to end**. They are ports of reference decoders
  (see [THIRD-PARTY.md](THIRD-PARTY.md)); any "simplification" that changes rounding will break
  the pixel-exact comparison against the reference output.
- No native libraries and no downloaded tools. Zstandard is decoded by the bundled pure Java
  `aircompressor`; do not replace it with a JNI/CLI dependency.
- Keep `KtxFileType.isBinary()` true so the IDE treats textures as binary data. Keep
  `isReadOnly()` false so users can assign and save custom filename patterns in File Types.
  The viewer itself enforces read-only access to textures. Keep `.ktx` and `.ktx2` registered
  in `plugin.xml` so both open without a file type prompt.

## Environment

- Windows, PowerShell; invoke `.\gradlew.bat`.
- JDK 25 (`jvmToolchain(25)`) compiling to Java 21 bytecode; Gradle wrapper 9.4.1;
  IntelliJ Platform Gradle Plugin 2.20.1; Kotlin 2.4.21 (language/API 2.1);
  `io.airlift:aircompressor:2.0.3`.
- By default the build targets the **downloaded 2025.1** (build 251) distribution, so the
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
| Release build (2025.1, default) | `.\gradlew.bat clean build buildPlugin` |
| Dev build against the local IDE | `.\gradlew.bat -PtargetIde=local buildPlugin` |
| Plugin Verifier (2025.1, 2025.2, 2026.2, 2026.3) | `.\gradlew.bat verifyPlugin` |
| Metadata/structure checks | `.\gradlew.bat verifyPluginStructure verifyPluginProjectConfiguration` |
| Sandbox with a texture | `.\gradlew.bat runIde -Psample=path/to/texture.ktx2` |

Quote paths in PowerShell: `-Dktx.samples=...` and `-Dktx.file=...` must be quoted as a whole
argument, otherwise PowerShell splits the argument at `=`. The first build against 2025.1
downloads that distribution (~1.1 GB); the Verifier downloads 2025.2, 2026.2 and 2026.3 as well.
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
         KtxRadioButton   flat square icon radio on a JToggleButton base (same technique as
                          KtxToggleButton): exclusive through KtxRadioGroup (in the same file,
                          no ButtonGroup), self-painted selected/pressed/hover state; toggle
                          semantics (a click on the active radio deselects it, the panel
                          restores the stage radio); RADIO_BUTTON accessible role reported by
                          getAccessibleContext
         KtxColorSwatchButton flat square icon-only colour swatch button: rebuilds its icon
                          over a transparency checkerboard when the colour changes
         KtxMatchColorPopup internal match-colour popup: header row (title + close button
                          calling onClose), four 0..255 R/G/B/A sliders with value labels and
                          a colour preview over a checkerboard; every slider change calls
                          onChange with the full ARGB value; shown below the swatch via
                          show(RelativePoint)
         KtxToolbarLayout toolbar LayoutManager (port of XlsHeaderLayout): left group plus
                          actions pinned right; the left group also wraps when narrow and the
                          actions wrap below all of its rows (single-row fast path unchanged);
                          default hgap is JBUI.scale(2), groupGap JBUI.scale(12), vgap
                          JBUI.scale(4)
         KtxToolbar       toolbar factory: iconButton / labeledButton / toggle / radio / slider /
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
                          AFTER), OverlayMath (MAX_THRESHOLD_PERCENT = 10, threshold,
                          max-channel delta, SrcOver, nearest-neighbour), OverlaySource
                          (per-texel delta mask + render)
         KtxDiffPanel     comparison tab content: two sides in a JBSplitter, Sync views
                          toggle, UvViewSync wiring, captureState/restoreState; two modes
                          NORMAL/SUBTRACT; the panel owns every subtract control and hosts all
                          seven in its always-present top toolbar
                          (KtxToolbarLayout(leftCount = 7)): subtractToggle, the stage radio
                          group (Left | Overlay | Right, KtxRadioGroup of KtxRadioButton),
                          threshold slider (0..10 %) + value label and match colour swatch; the
                          Single view button (compare.back / onExit) is the right-pinned
                          action and exists only when showBackButton = true, so the VCS diff
                          (KtxDiffTool, showBackButton = false) still gets the top toolbar
                          with the mode controls and no back button. syncToggle is passed to
                          the right side as toolbarLeading (the first control of its left
                          group) and is hidden in SUBTRACT; in NORMAL only subtractToggle and
                          syncToggle are visible, everything else only in SUBTRACT. SUBTRACT
                          hides one side of the JBSplitter via isVisible and shows one
                          viewport. View continuity: silent fit on NORMAL <-> SUBTRACT
                          (fitOnModeChange: immediate fit + one-shot resize correction,
                          cancelModeFitListener), one-shot sync on stage transitions
                          (applyViewAfterLayout: source then target); match colour edited in
                          KtxMatchColorPopup through the openColorChooser seam, live
                          setMatchColor(argb) with alpha
         KtxDiffSidePanel one side: own combos/canvas/decode/LRU 128 MiB, own error card;
                          toolbar is KtxToolbarLayout(leftCount = 15 + toolbarLeading.size)
                          with the zoom block (ZoomIn, zoom label, ZoomOut, Fit, 1:1) in the
                          left group; the constructor seam toolbarLeading (default empty) is
                          placed at the start of the left group, ahead of the mip block (the
                          right comparison side passes the sync toggle, leftCount = 16; the
                          left side keeps 15); revalidateLeadingToolbar() re-lays out the side
                          toolbar after the panel's mode update changes the visibility of a
                          leading control (the sync toggle), so the left group closes the gap
                          instead of keeping an empty slot; it is the only side-toolbar
                          revalidation entry point; there are no right-pinned actions and no
                          subtract controls in a side toolbar;
                          setDisplayOverride/clearDisplayOverride swap the canvas pixels
                          without touching current, cache or combos
         KtxCompareFilesAction / KtxCompareActionInstaller
                          replaces CompareTwoFiles (Ctrl+D) via ActionManager.replaceAction
                          and opens a comparison tab for exactly two KTX files in the
                          Project view; delegates everything else to the original
         KtxDiffTool / KtxDiffViewer
                          EP com.intellij.diff.DiffTool (Git Log/Local Changes diffs);
                          FrameDiffTool + SuppressiveDiffTool(BinaryDiffTool); sides come from
                          FileContent.getFile(); embeds KtxDiffPanel(showBackButton = false):
                          top toolbar with the mode controls, no Single view button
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

`version = "1.1.0"` in `build.gradle.kts` is the **only** place with the version. Everything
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
  panel without the back button keeping sync and the top toolbar with only the seven mode
  controls and no exit button, toolbars: sync toggle as the first control of the right side
  toolbar leading the mip block (not right-pinned), the seven mode controls in the
  always-present top toolbar in reading order, top toolbar holding the Back button pinned
  right and keeping it in SUBTRACT, side-toolbar seam test (`toolbarLeading` placed ahead of
  the mip block and sharing one row with the zoom block), narrow side toolbar wrapping the
  15-slot left group, offscreen render to `build/reports/render/compare.png`),
  `KtxCompareFilesActionTest` (two-KTX interception, anchor/lead order, delegation to the
  original action), `KtxDiffEditorStateTest` (editor state transfer/cache, canBeMergedWith,
  pending scale; no provider XML), `KtxSubtractCompareTest` (subtract mode/stages: stage radio
  group (flat icon-only radios, exclusive through KtxRadioGroup, click on the active radio is
  a no-op, click-driven stage changes with sync on/off), mode controls staying in the top
  toolbar on the AFTER stage while the left side is hidden (regression test for the controls
  disappearing in SUBTRACT: all seven controls visible with non-zero bounds, not inside the
  hidden left side, subtract toggle still leaves SUBTRACT), top toolbar holding the seven
  mode controls and the Back button (8 components), narrow top toolbar wrapping the mode
  controls and Back, overlay resampling/threshold/colour, threshold slider 0..10 % (10 %
  covers deltas up to 26 only), swatch seam with live preview, fit on mode entry for both
  sync states and on return to NORMAL for both sides with live sync still working after
  return, late-splitter-expansion race tests for the entry and the return fit (event queue
  drained before layout; failed on a fit computed on the old bounds), one-shot sync on stage
  transitions, re-entry after a remembered AFTER stage keeping the entry fit (the stage reset
  arms no stage sync), broken-side fallbacks, coalescing, dispose, offscreen renders
  `build/reports/render/compare-subtract*.png`),
  `KtxOverlayTest` (JUnit 5 overlay math: threshold scaling, max-channel delta, SrcOver,
  nearest-neighbour).
  `KtxCompareTest.diffToolbarControls` reads the sync toggle from the right side toolbar and
  the Back button from the top toolbar (helpers `topToolbarOf`/`sideToolbarOf`), and checks
  tooltip, accessible name, empty `text` and icon — not `text`;
  `testDiffToolbarControlsLiveInTopToolbarAndPinEdges` pins the mode controls in the top
  toolbar, the sync toggle as the first control of the right side toolbar and that the edges
  stay pinned.
- Toolbar tests: `KtxToolbarLayoutTest` (JUnit 5 geometry: one row with right-pinned actions,
  left group wrapping at the left edge, actions sitting below every row of the wrapped left
  group, multi-row wrap, preferred height growing as the width drops or the left group wraps,
  no overlaps at any width, hidden left-group components skipped), `KtxToolbarButtonTest` (flat
  flags, square and text preferred sizes, disabled icon, click action, hover/pressed/idle/
  disabled paints), `KtxToggleButtonTest` (icon slots and disabled variants, square size, flat
  flags, painted selected state, click-driven toggle), `KtxRadioButtonTest` (flat flags and
  the RADIO_BUTTON accessible role kept on the toggle base, icon slots and disabled variants,
  default selected icon, square size, painted selected state, `KtxRadioGroup` exclusivity for
  clicks and programmatic selection, click selects and fires the action; the no-op contract
  for a click on the active radio is a panel-level contract covered by
  `KtxSubtractCompareTest`, toolbar factory wiring tooltip/accessible name/icon),
  `KtxMatchColorPopupTest` (initial values with no callback on construction, channel sliders
  drive ARGB and labels, channel messages, close button icon/tooltip/accessible name calling
  `onClose` once on click and never on construction, title label text, preview over the
  checkerboard follows the sliders), `KtxColorSwatchButtonTest` (flat square icon-only swatch,
  tooltip as accessible name, icon rebuild on colour change, click action, slider factory),
  `KtxToolbarTest` (editor toolbar built on `KtxToolbarLayout` with the zoom block in the
  left group (`+` before `−`) and Export/Reload pinned right; every toolbar button is a flat
  square icon-only `KtxToolbarButton` whose tooltip doubles as the accessible name and
  matches the expected `AllIcons` icon; compact density: button margin `JBUI.insets(2)`
  (30→26 px, a hit target of at least 20 px), default toolbar gap of 2 px, fixed 44 px zoom
  label that fits `3200%` and keeps its width when the text changes; error-card buttons keep
  visible captions with leading icons; the narrow toolbar wraps the left group and puts
  actions below it).
- Diff tool tests: `KtxDiffToolTest` (canShow matrix for local and revision pairs against
  mixed, empty and DocumentContent sides, three-content and no-project requests;
  BinaryDiffTool suppression in any tool order; pixel-exact decode of revision contents;
  sync and subtract toggles found by icon, match colour swatch hidden in NORMAL, hidden
  Single view button and default Sync views; the embedded panel without the back button
  still has its top toolbar holding only the seven mode controls (no back button, the sync
  toggle in the right side toolbar); dispose safety; EP registration and order before
  BinaryDiffTool; offscreen render to `build/reports/render/diff-tool.png`, which now
  includes the top row).
- After canvas changes, run `test` and inspect `build/reports/render/*.png` (including
  `compare.png`, `compare-subtract*.png` and `diff-tool.png`).

## Release checklist

Only when explicitly asked to release:

1. Bump `version`, write `changeNotes` in `build.gradle.kts`.
2. Release build against 2025.1 (the default command); tests must be green.
3. `verifyPlugin` against 2025.1, 2025.2, 2026.2 and 2026.3 (configured in `pluginVerification`).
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
- `idea-version since-build="251"` is set explicitly (minimum supported IDE: 2025.1). Removing
  it would default to the major of the build IDE (263 when building against 2026.3) and
  silently drop every older IDE.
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
- Use `KtxFileType.matches` for the viewer, Ctrl+D and VCS diffs. It recognises custom file
  associations and falls back to `.ktx`/`.ktx2` (case-insensitive) when another plugin owns
  those extensions.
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
  exactly two distinct KTX files selected in the Project view tree, including files with custom
  associations. The anchor is on the left and the lead on the right. If the tree paths cannot
  be resolved, use `VIRTUAL_FILE_ARRAY` order. `update()` always delegates to the original,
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
  `readState` overload is deprecated in 263, and there is no single replacement that compiles
  across the whole supported range (251 through 263+) — the same reason the navigation path uses
  `OpenFileDescriptor`; state transfer (split/opposite tab group) goes through
  `KtxDiffFileEditor.getState` caching into
  `KtxDiffVirtualFile.lastState`, read by the editor constructor (and kept fresh by the panel's
  `onStateChanged` callback for `openInRightSplit`/New Window). New comparisons default to
  `syncViews = true`; a restored/cached state keeps the stored value (false stays false). The
  tab is still ephemeral (`mock://` light file is not resolvable on restart).
- All toolbars (`KtxEditorPanel`, both `KtxDiffSidePanel`s and the `KtxDiffPanel` top bar) are a
  single `JPanel(KtxToolbarLayout(leftCount = N))`: N is 15 for the editor (ten base slots
  counting the hidden layer/face/slice pairs plus the five zoom slots), 15 + `toolbarLeading`
  for a comparison side (the left side keeps 15; the right side passes the sync toggle as
  `toolbarLeading`, so 16), and 7 for the diff panel's top toolbar (subtract toggle, three
  stage radios, threshold slider, threshold label, colour swatch), with the right-pinned Back
  button added as an eighth component only when `showBackButton = true`. The top toolbar is
  always created, including for the VCS diff tool (`showBackButton = false`), which gets the
  seven mode controls and no Back button. Do not replace the layout with `FlowLayout` (always
  reports one row, so the wrapped rows are clipped and the preferred height goes stale) or
  `BorderLayout` with WEST/EAST (the groups overlap instead of wrapping when the toolbar
  narrows): the layout wraps the left group too and puts the actions below all of its rows,
  while the single-row fast
  path keeps the old geometry. The default gaps are compact (`hgap = JBUI.scale(2)`,
  `groupGap = JBUI.scale(12)`, `vgap = JBUI.scale(4)`), and icon-only factory buttons use
  `JBUI.insets(2)` (a 26 px button, hit target still at least 20 px); the zoom label keeps a
  fixed `JBUI.scale(44)` width. Toolbar controls come only from `KtxToolbar` (`iconButton`,
  `labeledButton`, `toggle`, `radio`, `slider`, `colorSwatch`), which wires the icon, tooltip,
  accessible name, margin and listener the same way. Icon-only buttons carry no text — the
  caption is the tooltip (and the accessible name); only the error card uses `labeledButton`
  with a visible caption and a leading icon. `KtxToolbar.radio` takes separate tooltip and
  accessible name strings (radio captions do not read well as a name).
- `KtxToolbarButton`, `KtxToggleButton` and `KtxRadioButton` are flat subclasses that paint their
  own hover and pressed tints (`JBUI.CurrentTheme.ActionButton`) and sync `disabledIcon` via
  `IconLoader.getDisabledIcon`: the platform UI paints no checked state for a flat toggle or
  radio and no hover/pressed tint for a flat button. They are ports of
  `XlsToolbarButton`/`XlsToggleButton` in xls-plugin. `KtxToggleButton` and `KtxRadioButton` are
  icon-only with `normalIcon`/`selectedIcon` slots (`selectedIcon` defaults to `normalIcon`) and
  are always square. `KtxRadioButton` is based on `JToggleButton`, not `JRadioButton`: the
  platform `JRadioButton` UI paints its own round indicator and hides the icon slot, while the
  toggle UI picks the icon from the button model like `KtxToggleButton`. Its RADIO_BUTTON
  accessibility role is returned by an `AccessibleJToggleButton` subclass from
  `getAccessibleContext()` (the toggle accessible context hard-codes TOGGLE_BUTTON and the
  button classes have no `getAccessibleRole()` method). Exclusivity comes from `KtxRadioGroup`
  (same file): it listens to the button model and clears the neighbours (a reset fires the
  listener with `isSelected == false`, which is ignored, so no recursion); `ButtonGroup` is not
  used anywhere in src. Because the base is a toggle, a click on the active radio deselects it;
  the radio-style no-op contract is a panel-level one: the factory lambdas in
  `KtxDiffPanel` have an `else` branch calling `updateStageRadio()` (a programmatic
  `setSelected` fires no ActionEvent, so there is no recursion), and `setSubtractStage`
  early-returns on the same stage. Do not replace them with plain
  `JButton`/`JToggleButton`/`JRadioButton`. `KtxColorSwatchButton`
  extends `KtxToolbarButton` and repaints its icon (colour over a checkerboard) whenever `color`
  changes. The swatch and the stage radios are the exceptions to the "tooltip = accessible
  name" convention: in the comparison toolbar the swatch's `accessibleName` is
  `compare.matchColor` while its tooltip is `compare.matchColor.tooltip`, and each stage radio
  uses `compare.stage.<key>` as the name with `compare.stage.<key>.tooltip` as the tooltip. The
  panel swatch exception is pinned by
  `KtxCompareTest.testPanelWithoutBackButtonKeepsSyncAndHidesExitButton`, the factory default
  (`accessibleName == tooltip`) by
  `KtxColorSwatchButtonTest.testTooltipDoublesAsAccessibleName`, and `KtxDiffToolTest` only pins
  the swatch being hidden in NORMAL. Do not "align" the swatch or radios to the convention, that
  breaks the a11y names.
- `AllIcons.Diff.Compare` and `AllIcons.Actions.ShowDiff` do not exist in the 2025.1 (251)
  platform API, so the Sync views toggle uses `AllIcons.Diff.ArrowLeftRight` (Single view uses
  `AllIcons.Actions.Back`) and the Subtract comparison toggle uses `AllIcons.Actions.Diff`; the
  stage radio group uses `AllIcons.General.ArrowLeft`, `AllIcons.Actions.Diff` and
  `AllIcons.General.ArrowRight` (all present in 251 and 252, verified with javap against
  app-client.jar). Compiling against 251 catches any icon that ships only in newer IDEs.
- In SUBTRACT the hidden side stays in the `JBSplitter` and is toggled with `isVisible` plus
  `revalidate`/`repaint`: the visible child gets all the space and the splitter keeps its
  proportion, while both canvases stay alive with bounds. This is the supported SUBTRACT path;
  do not remove/re-add sides or replace the splitter.
- The subtract controls are owned by `KtxDiffPanel` and live in its always-present top toolbar
  (`KtxToolbarLayout(leftCount = 7)`), not in the side toolbars: `subtractToggle` (always
  visible), the three stage radios (exclusive through `KtxRadioGroup`), the threshold
  slider/value label and the swatch are the toolbar's left group, so they stay visible on
  every stage — hiding the left side in the AFTER stage cannot hide them (this is the user
  regression that moved the controls out of `leftToolbarExtras`). The Single view button
  (`compare.back` / `onExit`) is the toolbar's right-pinned action and exists only when
  `showBackButton = true`; the VCS diff tool (`showBackButton = false`) still gets the top
  toolbar with the seven mode controls and no Back button — the top toolbar is always created,
  do not "restore" its absence for the no-back panel. `syncToggle` is passed to the right side
  as `toolbarLeading` (the first control of its left group, ahead of the mip block) and is
  hidden in SUBTRACT (the toggle itself is unavailable in the one-viewport mode); the live
  `onViewChanged` binding stays attached, while stage transitions additionally perform the
  one-shot source→target sync. In NORMAL only `subtractToggle` and `syncToggle` are visible;
  everything else is shown only in SUBTRACT. Entering SUBTRACT always resets the stage to
  COMPARE and arms no stage-transition sync; leaving keeps the remembered stage.
  `updateToolbarForMode()` toggles visibility, revalidates and repaints the top toolbar, and
  calls `rightSide.revalidateLeadingToolbar()`: the sync toggle is the leading control of the
  right side toolbar, not a top toolbar member, so hiding or showing it must re-lay out that
  side toolbar; no per-side `revalidateToolbar()` method is needed — `revalidateLeadingToolbar()`
  is the single side-toolbar revalidation point. The sides host none of the subtract
  controls; `toolbarLeading` (used for the sync toggle) is the only side-toolbar seam.
- The match colour popup is the plugin's own `KtxMatchColorPopup` (a header row with the title
  and a close button, four 0..255 R/G/B/A sliders with value labels and a preview over a
  transparency checkerboard, built with the public
  `JBPopupFactory.createComponentPopupBuilder`), not `ColorChooserService` (used by the earlier
  implementation) and not the deprecated `com.intellij.ui.ColorChooser`. The header lives in the
  popup content (`BorderLayout.NORTH`, title WEST, close button EAST — `AllIcons.General.Close`,
  with tooltip and accessible name `compare.matchColor.close`); `AllIcons.General.Cross` does
  not exist in 252, and the general rule applies: an API may be used only once its presence in
  the minimum supported build (251) is confirmed (e.g. with `javap` against its
  `app-client.jar`); the builder's `setTitle` is not used, so there is no second
  platform title strip. The close button calls `onClose` (wired to `JBPopup.cancel()`), while
  Escape and an outside click still close the popup as well. `createPopup` shows the popup with
  `show(RelativePoint(anchor, Point(0, anchor.height)))`, anchored below the swatch at its
  bottom-left corner (the platform clamps X to the screen); `show(Component)` was the cause of
  the popup landing in a screen corner (sentinel -1,-1 coordinates); `JBPopup` in 252 has
  neither `show(Point)` nor `showInBestPositionFor(Component)`, and these methods cannot be used
  until their presence in the minimum supported build (251) is confirmed (e.g. with `javap`
  against its `app-client.jar`). Every slider change calls
  `setMatchColor(argb)` with the full ARGB packed explicitly as `(a << 24) | (r << 16) | (g << 8) | b`
  and passes it through without relying on implicit conversions; alpha is mandatory for the
  swatch and the overlay. The swatch and overlay preview live through the coalescing overlay
  queue; there are no Apply/Cancel buttons. `KtxDiffPanel.openColorChooser` is the seam tests
  replace to avoid showing the popup; do not open the popup directly from tests. The default
  colour stays `0x80FFF0BE` (RGB(255, 240, 190), alpha 128).
- Threshold: `OverlayMath.MAX_THRESHOLD_PERCENT = 10` is the UI scale limit; the slider runs
  0..10 with step 1 and default 0, and `setThresholdPercent` coerces 0..10. `thresholdFromPercent`
  stays general (`(percent.coerceIn(0, 100) * 255 + 50) / 100`), so 10 % = 26/255; do not
  "rescale" it to the 0..10 UI range.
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
  the current bounds once the image is shown. Stage transitions inside SUBTRACT (a click on a
  stage radio, or `setSubtractStage`) keep the one-shot sync (`syncFromLeft` into AFTER /
  `syncFromRight` out of AFTER) when sync is enabled, and it must wait until both the source and
  the target canvas have final bounds (nested `applyViewAfterLayout`, source then target):
  a stage change makes the splitter re-lay out the newly shown (previously hidden) side, and
  its UV view is stale until its own layout/fit correction runs, so copying the intermediate
  view gives a wrong transform. The stage reset on mode entry passes
  COMPARE as the previous stage, so it arms no stage-transition sync: a remembered AFTER
  (leaving SUBTRACT keeps the stage) must not queue `syncFromRight` over the entry fit when the
  bounds stay unchanged. Live pan/zoom sync is unchanged in NORMAL, including after returning
  from SUBTRACT; the sync toggle is the first control of the right side toolbar
  (`toolbarLeading`) and is hidden in SUBTRACT. In
  SUBTRACT the comparison is always raw R,G,B,A, while the overlay is drawn through the left
  side's channel selector (`showCurrent` -> `ChannelRender`).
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
  (`showBackButton = true`: top toolbar with the seven mode controls and the right-pinned
  Single view button, plus `onStateChanged` caching) and `KtxDiffViewer`
  (`showBackButton = false`: top toolbar with the same seven mode controls and no Single view
  button, viewer-owned status line) — so changing its contract means updating both consumers,
  `KtxCompareTest` and `KtxDiffToolTest`. The top toolbar is always present in both.
- Git normalizes line endings via `.gitattributes`; the working tree may show CRLF. Do not
  reformat files just to change line endings.
