# KTX Viewer

**English** | [Русский](README.ru.md)

[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

Plugin for IntelliJ IDEA **2025.2+ (build 252)**: opens Khronos texture containers —
**KTX1** (`.ktx`) and **KTX2** (`.ktx2`) — decodes the compressed payload and shows it
as an image, with mip/layer/face navigation, channel isolation, pixel readout, metadata,
PNG export and side-by-side comparison of two textures with UV-synced pan and zoom.
ASTC, Basis Universal UASTC, ETC1/ETC2 and uncompressed formats are decoded by pure
Kotlin/Java code: no native libraries, no separate tool installation.

The plugin only reads textures and never modifies them.

`.ktx` and `.ktx2` are registered as a read-only **binary** file type: textures stay out of
indexing and out of the text editor, and a double click in the Project view opens the viewer
directly (no "register this file type" dialog).

![KTX Viewer](docs/viewer.png)

## Installation

**Manually** (archive from [Releases](https://github.com/IljaGnezdilov/intellij-ktx-viewer/releases)):

1. Download `ktx-viewer-<version>.zip`.
2. **Settings → Plugins → ⚙ → Install Plugin from Disk…** → select the archive.
3. Restart the IDE.

The same archive works on IntelliJ IDEA 2025.2 through 2026.3 and newer.

### If a texture does not open

`.ktx` and `.ktx2` are registered by the plugin as the **KTX Texture** file type. If a pattern was
once removed in **Settings → Editor → File Types**, the IDE records an *approved removal* and keeps
ignoring the plugin's mapping, so the extension ends up with no file type and the viewer is never
picked. Close the IDE, delete the `<removed_mapping ext="ktx" …/>` and
`<removed_mapping ext="ktx2" …/>` lines from `<IDE config>/options/filetypes.xml`, and start the
IDE again.

License — [MIT](LICENSE), third-party libraries — [THIRD-PARTY.md](THIRD-PARTY.md).

## What it shows

**Containers** — KTX1 (1.x) and KTX2: header, level index, data format descriptor,
key/value metadata, cubemaps, texture arrays and 3D textures.

**Decoders**

| Format | Notes |
| --- | --- |
| ASTC (LDR) | every footprint from 4×4 to 12×12, all partitions, dual plane, void-extent blocks, all integer sequence ranges |
| UASTC | Basis Universal UASTC 4×4 LDR (all 19 block modes) |
| ETC1 | RGB, differential and individual modes |
| ETC2 | RGB, RGBA (EAC alpha), punch-through alpha, T/H/planar modes |
| Uncompressed | RGBA8, RGB8, BGRA8, ABGR8, R8, RG8, RGBA16F, RGBA16, RGBA32F and friends, UNORM/SNORM/sRGB |

Supercompression: **none**, **ZLIB** and **Zstandard**. KTX2 files written by the
Basis Universal encoder default to Zstandard, so this covers real UASTC textures.

**Viewer**

- zoom with the mouse wheel (around the cursor), **Zoom in**/**Zoom out** buttons,
  **Fit** (`0`) and **1:1** (`1`), drag to pan; toolbar buttons are icon-only, with the
  caption in the tooltip;
- checkerboard behind transparent texels;
- channel view: RGB, or a single channel as greyscale (`R`, `G`, `B`, `A`) for normal,
  roughness and mask maps;
- mip level, layer, face and depth slice selection;
- pixel under the cursor: coordinates and R/G/B/A in the status bar;
- metadata panel: container and version, format, block layout, dimensions, levels,
  layers, faces, colour space, supercompression, file size, DFD details, key/value data;
- export the decoded level to PNG;
- decoded levels are cached (256 MiB LRU), decoding runs in the background with a
  progress bar;
- `Reload` re-reads the file after the asset is re-exported;
- **Compare** two textures: select exactly two `.ktx`/`.ktx2` files in the Project view and
  press **Ctrl+D** (the platform's Compare File Paths action). The first selected file becomes
  the left side, the second the right one; the comparison opens in its own tab titled
  `left ↔ right`. Any other selection keeps the platform's native Compare File Paths
  behaviour;
- in the comparison tab each side has its own mip/layer/face/slice/channel selection, zoom
  controls and background decoding; a side that cannot be decoded shows its error card on
  that side only;
- **Sync views** (toggle) is on by default for a new comparison and keeps pan and zoom of both
  sides aligned by normalized UV coordinates, so it also works for textures of different
  sizes; toggling it turns synchronization off and on;
- **Single view** closes the comparison tab and opens the left texture in the single-view
  editor;
- **Subtract comparison** (icon toggle in the comparison toolbar) shows both textures in one
  viewport: switch between the left texture, a subtraction overlay in UV coordinates and the
  right texture, adjust the match threshold and colour; see
  [Subtract comparison](#subtract-comparison);
- comparison tabs are ephemeral: they do not survive an IDE restart, and every Ctrl+D opens a
  new tab. The comparison state — both sides' mip/layer/face/slice/channel selection, zoom
  and the Sync views toggle — is carried over when the tab is split or moved to another tab
  group (through the editor state);
- texture versions in **VCS diffs** (Git Log, Local Changes) open in the same side-by-side view
  with Sync views on by default; see
  [Comparing textures in VCS diffs](#comparing-textures-in-vcs-diffs).

Decoding is done in strips on a small pool of daemon threads, so a 2048×2048 ASTC
texture opens in well under a second on a normal machine.

### Subtract comparison

The comparison tab has a second mode, **Subtract comparison**, toggled by the subtract icon
in its toolbar (tooltip "Overlay the textures by subtraction in UV coordinates"). The default
mode stays the side-by-side view described above. In Subtract comparison one viewport fills
the tab:

- the stage slider has three fixed positions: **Before** (the left texture full width),
  **Compare** (the subtraction overlay; only the left canvas is visible) and **After** (the
  right texture full width). Every entry into the mode starts at **Compare**;
- the left side's mip/layer/face/slice selectors are available in Before and Compare, the
  right side's only in After;
- the threshold slider (0–100%, default 0%) decides which pixels count as identical: a pixel
  matches when the largest difference across the R, G, B and A channels is within the chosen
  share of 255. 0% is strict equality and 100% matches everything;
- the colour swatch opens the platform colour chooser with opacity enabled and sets the
  colour that covers matching pixels; the default is a light translucent tint, RGB(255, 240,
  190) with alpha 128;
- the overlay is compared in UV [0, 1]: the right texture is resampled nearest-neighbour to
  the left resolution. Matching pixels are covered with the match colour composited over the
  right pixel; the match colour is translucent, so the checkerboard shows through transparent
  and semi-transparent pixels, while over opaque pixels the tint is opaque. Differing pixels
  keep the right texture's natural colours. The comparison always uses raw R, G, B and A; the
  overlay is displayed through the left side's channel selector, while the right side's channel
  selector applies to its own After view;
- **Sync views** is hidden in this mode. Switching between the normal mode and Subtract
  comparison always fits and centres the image, regardless of Sync views: on entry the left
  texture is fitted into the full-width viewport, and on return to the normal mode each side is
  fitted into its own half. Inside the mode, with sync on (the toggle keeps the value from the
  normal mode), switching Before ↔ Compare ↔ After still carries the shared pan and zoom
  across once; with sync off each view keeps its own zoom. Live pan/zoom sync in the normal
  mode is unchanged;
- if a side has not decoded or failed, no overlay is built: Compare shows the left texture or
  its error card, and the right error card is visible in After; the tab stays usable;
- the mode, stage, threshold and colour are ephemeral and are not part of the editor state: a
  split/move copy of the tab opens in the normal mode, while the Sync views value and both
  sides' selections are still carried over as before.

### Comparing textures in VCS diffs

The plugin registers a platform diff tool for KTX pairs, so a diff of two texture versions opens
the same side-by-side view as the Ctrl+D comparison tab instead of the built-in binary diff:

- **Git Log**: select two commits that contain the same `.ktx`/`.ktx2` file and choose
  **Show Diff** (or compare a commit with the working copy);
- **Local Changes** (Commit tool window): open the diff of a modified `.ktx`/`.ktx2` file.

The same comparison panel and toolbar are used, including the **Subtract comparison**
toggle. Each side keeps its own mip/layer/face/slice/channel selection, zoom controls and
background decoding; a side that cannot be decoded shows its error card on that side only.
The **Single view** button is not shown here: the diff window owns the tab, so closing the
diff tab is the way back. The platform's diff toolbar (titles, navigation and diff options)
stays native; the tool chooser no longer offers the binary view for KTX pairs, because the KTX
tool suppresses the binary tool.

Limitations — these stay on the native diff:

- **Local History** revisions: the platform stores them as already decoded text documents,
  with no public access to the original bytes;
- added or deleted files (one side is empty) and **3-way merge** conflicts;
- pairs where either side is not a KTX texture.

Non-KTX diffs are unaffected: the built-in binary diff stays available for them.

## Limitations

- **BasisLZ / ETC1S** KTX2 textures are not decoded yet: the viewer shows the metadata
  and a message suggesting to re-export with UASTC.
- **HDR** is not decoded: ASTC HDR blocks and UASTC HDR (4×4/6×6) are shown as the
  reference magenta "error" colour, with a message in the metadata panel. 8-bit HDR
  endpoints inside an LDR block are treated the same way.
- **BC1-BC7, PVRTC** are recognised and described in the metadata panel, but not decoded.
- Cubemaps are shown face by face (no cross layout), 3D textures slice by slice
  (no volume rendering).
- Read-only; no encoding.

## Build and installation

Requires IntelliJ IDEA **2025.2+ (build 252)**. The artifact is compiled against
2025.2, so one archive runs on 2025.2 through 2026.3 and newer. Compilation needs
JDK 25, but the bytecode is deliberately **Java 21**: 2025.2–2026.1 run on JBR 21 and
cannot load Java 25 classes.

The IntelliJ Platform Gradle Plugin downloads the 2025.2 IDE on the first build
(~1.3 GB), no manual IDE installation is needed.

```bash
# release build: compiles against 2025.2, the minimum supported version
gradlew clean build buildPlugin

# day-to-day development against the locally installed IDE instead
gradlew -PtargetIde=local "-PidePath=<path to IntelliJ IDEA>" runIde
```

The default `idePath` value points to the author's local installation, so with
`-PtargetIde=local` it must be passed explicitly on another machine.

Resulting archive: `build/distributions/ktx-viewer-<version>.zip`.

Local installation without a dialog (the IDE must be closed):

```powershell
.\install-plugin.ps1                                    # newest local IDE (2026.3)
.\install-plugin.ps1 -IdeConfigName IntelliJIdea2025.2  # 2025.2
.\install-plugin.ps1 -IdeConfigName IntelliJIdea2026.2  # 2026.2
```

After installation, `.ktx` and `.ktx2` files open in the KTX Viewer editor.

## Development

```bash
# sandbox IDE with a texture opened
gradlew runIde -Psample=path/to/texture.ktx2

# unit tests, decoder fixtures, offscreen canvas rendering
gradlew test

# opt-in check on real assets: every .ktx/.ktx2 with a sibling .png is decoded and
# compared with the PNG (PSNR, 25 dB by default)
gradlew test -Dktx.samples=E:/path/to/textures -Dktx.samples.limit=50
```

Offscreen renders land in `build/reports/render/` (`canvas-fit.png`,
`canvas-actual.png`), which is the fastest way to check the canvas without starting
the IDE.

The decoder is additionally cross-checked against an independent ASTC decoder during
development (`DebugDumpTest` with `-Dktx.file=... -Dktx.oracle=...`); the reference
outputs are not part of the repository.

## Architecture

```
parse/   KtxReader     KTX1/KTX2 header, level index, DFD, key/value data, lazy level
                       payloads with ZLIB/Zstandard inflation and an LRU cache
         TextureFormat Vulkan/OpenGL format -> codec, block geometry, channel layout
         Dfd, Kvd, VkFormatNames, GlFormatNames
decode/  TextureDecoder dispatch, parallel strip decoding
         AstcDecoder    LDR port of the Apache-2.0 Android reference decoder
         UastcDecoder   Basis Universal UASTC 4x4 LDR
         EtcDecoder     ETC1/ETC2/EAC, port of ETCPACK
         AstcCommon, AstcSequenceTables   BISE tables, partitions, interpolation
         UncompressedDecoder, DecodedImage
ui/      ImageCanvas    zoom/pan, checkerboard, pixel hover, offscreen renderable
         ChannelRender  RGB/R/G/B/A views
         KtxInfoPanel   metadata panel
         KtxToolbarButton  flat button with self-painted hover/pressed tints, square icon mode
         KtxToggleButton   flat square icon toggle with an explicitly painted checked state
         KtxColorSwatchButton  flat square colour swatch button
         KtxToolbarLayout  toolbar layout: left group, actions pinned right, wrap when narrow
         KtxToolbar     toolbar factory: icon button, labeled button, icon toggle, slider, swatch
editor/  KtxFileEditorProvider / KtxFileEditor / KtxEditorPanel / KtxEditorState
         KtxDiffFileEditorProvider / KtxDiffFileEditor / KtxDiffPanel / KtxDiffSidePanel
         KtxOverlay     subtraction comparison modes, threshold/colour math and overlay render
         KtxDiffVirtualFile / KtxDiffFileType / KtxDiffEditorState
         KtxCompareFilesAction / KtxCompareActionInstaller
         KtxDiffTool / KtxDiffViewer
                          platform diff tool for KTX pairs in VCS diffs
KtxViewerBundle (messages + _ru bundle)
```

Why Kotlin instead of a native decoder: a native library would need six platform
builds, macOS notarisation, and a segfault in it would take down the IDE. The pure
Kotlin decoders are roughly 1.5–3× slower than C++ per thread, which is hidden by
strip-parallel decoding and level caching.

## Dependencies

- [aircompressor](https://github.com/airlift/aircompressor) 2.0.3 — pure Java
  Zstandard decompression (Apache-2.0), packaged into the plugin's `lib/`;
- IntelliJ Platform `com.intellij.modules.platform` — works in both Community and
  Ultimate.

No native code, no downloaded tools.
