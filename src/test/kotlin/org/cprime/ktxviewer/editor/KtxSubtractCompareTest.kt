package org.cprime.ktxviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.JBSplitter
import com.intellij.util.ui.JBUI
import org.cprime.ktxviewer.KtxViewerBundle
import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.decode.DecodedImage
import org.cprime.ktxviewer.ui.ChannelRender
import org.cprime.ktxviewer.ui.ChannelView
import org.cprime.ktxviewer.ui.ImageCanvas
import org.cprime.ktxviewer.ui.KtxRadioButton
import org.cprime.ktxviewer.ui.KtxToggleButton
import org.cprime.ktxviewer.ui.KtxToolbarLayout
import org.cprime.ktxviewer.ui.UvView
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import kotlin.math.abs

/**
 * Tests for the subtraction comparison of [KtxDiffPanel]: the mode/stage state machine, the
 * overlay computation (coalescing, generation checks, resampling, threshold, match colour), the
 * silent mode-change fits, the one-shot view sync on stage transitions, the toolbar controls and
 * dispose safety.
 *
 * The tests drive the modes/stages both through the programmatic API and through the toolbar
 * controls and inspect visibility, overlay pixels, canvas views and offscreen-rendered canvas
 * colours.
 */
class KtxSubtractCompareTest : BasePlatformTestCase() {

    private lateinit var tempDir: File
    private val tracked = mutableListOf<Disposable>()

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-viewer-subtract-test").toFile()
    }

    override fun tearDown() {
        try {
            tracked.forEach { it.dispose() }
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    // ---------------------------------------------------------------- mode and stages

    fun testFreshComparisonStartsInNormalMode() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel

        assertEquals("a fresh panel must start in NORMAL mode", DiffViewMode.NORMAL, panel.diffMode())
        assertTrue("the left side must be visible in NORMAL", panel.leftSidePanel().isVisible)
        assertTrue("the right side must be visible in NORMAL", panel.rightSidePanel().isVisible)
        assertNull("a fresh panel must have no overlay", panel.overlayPixelsOrNull())
        assertEquals("in NORMAL the left canvas must show the left texture", fixture.leftColor, centerColor(panel.leftCanvas()))
    }

    fun testEnteringSubtractResetsStageToCompareAndBuildsOverlay() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)

        assertEquals("entering SUBTRACT must select the COMPARE stage", SubtractStage.COMPARE, panel.subtractStage())
        assertTrue("COMPARE must show the left side", panel.leftSidePanel().isVisible)
        assertFalse("COMPARE must hide the right side", panel.rightSidePanel().isVisible)

        awaitCondition("the subtract overlay must be computed") { panel.overlayPixelsOrNull() != null }
        val overlay = panel.overlayPixelsOrNull()!!
        val expected = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(0), OverlayMath.DEFAULT_MATCH_COLOR_ARGB)
        assertTrue("the overlay must match render at threshold 0 and the default colour",
            overlay.contentEquals(expected))
        // Equal texels are composited with the match colour, differing texels keep the after pixel.
        assertEquals(
            "an equal texel must be composited with the default match colour",
            OverlayMath.compositeSourceOver(OverlayMath.DEFAULT_MATCH_COLOR_ARGB, fixture.leftColor),
            overlay[0],
        )
        assertEquals("a differing texel must keep the after pixel", fixture.rightDiffColor, overlay[10])
    }

    fun testStageBeforeShowsLeftTextureAndHidesRight() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }

        panel.setSubtractStage(SubtractStage.BEFORE)
        assertEquals(SubtractStage.BEFORE, panel.subtractStage())
        assertTrue("BEFORE must show the left side", panel.leftSidePanel().isVisible)
        assertFalse("BEFORE must hide the right side", panel.rightSidePanel().isVisible)
        assertNull("BEFORE must not report overlay pixels", panel.overlayPixelsOrNull())
        assertEquals("BEFORE must show the left texture, not the overlay",
            fixture.leftColor, centerColor(panel.leftCanvas()))
    }

    fun testStageAfterShowsRightAndHidesLeft() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        panel.setSubtractStage(SubtractStage.AFTER)
        layoutPanel(panel)

        assertEquals(SubtractStage.AFTER, panel.subtractStage())
        assertFalse("AFTER must hide the left side", panel.leftSidePanel().isVisible)
        assertTrue("AFTER must show the right side", panel.rightSidePanel().isVisible)
        assertNull("AFTER must not report overlay pixels", panel.overlayPixelsOrNull())
        assertEquals("AFTER must show the right texture", fixture.rightDiffColor, centerColor(panel.rightCanvas()))
    }

    fun testStageCompareShowsOverlay() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }
        panel.setSubtractStage(SubtractStage.BEFORE)
        panel.setSubtractStage(SubtractStage.COMPARE)
        awaitCondition("the overlay must be rebuilt on re-entering COMPARE") { panel.overlayPixelsOrNull() != null }

        assertEquals(SubtractStage.COMPARE, panel.subtractStage())
        assertTrue("COMPARE must show the left side", panel.leftSidePanel().isVisible)
        assertFalse("COMPARE must hide the right side", panel.rightSidePanel().isVisible)
        assertEquals("COMPARE must show the overlay on the left canvas",
            fixture.rightDiffColor, centerColor(panel.leftCanvas()))
    }

    fun testStageSliderlessApiDrivesStages() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)

        panel.setSubtractStage(SubtractStage.BEFORE)
        assertEquals(SubtractStage.BEFORE, panel.subtractStage())
        assertTrue(panel.leftSidePanel().isVisible)
        assertFalse(panel.rightSidePanel().isVisible)

        panel.setSubtractStage(SubtractStage.COMPARE)
        assertEquals(SubtractStage.COMPARE, panel.subtractStage())
        assertTrue(panel.leftSidePanel().isVisible)
        assertFalse(panel.rightSidePanel().isVisible)

        panel.setSubtractStage(SubtractStage.AFTER)
        assertEquals(SubtractStage.AFTER, panel.subtractStage())
        assertFalse(panel.leftSidePanel().isVisible)
        assertTrue(panel.rightSidePanel().isVisible)

        // In NORMAL only the stage is remembered; visibility stays side-by-side.
        panel.setDiffMode(DiffViewMode.NORMAL)
        assertTrue(panel.leftSidePanel().isVisible)
        assertTrue(panel.rightSidePanel().isVisible)
        panel.setSubtractStage(SubtractStage.BEFORE)
        assertEquals("NORMAL must only store the stage", SubtractStage.BEFORE, panel.subtractStage())
        assertTrue("NORMAL must keep both sides visible", panel.leftSidePanel().isVisible)
        assertTrue("NORMAL must keep both sides visible", panel.rightSidePanel().isVisible)

        // Every entry into SUBTRACT resets the stage to COMPARE.
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        assertEquals("entering SUBTRACT must reset the stage to COMPARE", SubtractStage.COMPARE, panel.subtractStage())

        panel.setSubtractStage(SubtractStage.AFTER)
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        assertEquals("re-entering SUBTRACT must reset AFTER to COMPARE", SubtractStage.COMPARE, panel.subtractStage())
        assertTrue(panel.leftSidePanel().isVisible)
        assertFalse(panel.rightSidePanel().isVisible)
    }

    // ---------------------------------------------------------------- overlay math and triggers

    fun testOverlayResamplesRightTextureToLeftResolution() {
        val black = DecodedImage.argb(255, 0, 0, 0)
        val leftPixels = IntArray(8 * 8) { black }
        val rightPixels = IntArray(4 * 2) { i ->
            val x = i % 4
            val y = i / 4
            DecodedImage.argb(255, x * 60 + 10, y * 100 + 20, 40)
        }
        val panel = openPanel(
            addFile("resample-left.ktx", TestTextures.rgba8(8, 8, leftPixels)),
            addFile("resample-right.ktx2", TestTextures.zstdKtx2(4, 2, rightPixels)),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }

        val overlay = panel.overlayPixelsOrNull()!!
        assertEquals("the overlay must have 8x8 pixels", 64, overlay.size)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val sx = OverlayMath.nearestSourceIndex(x, 8, 4)
                val sy = OverlayMath.nearestSourceIndex(y, 8, 2)
                assertEquals(
                    "the overlay texel ($x, $y) must come from right ($sx, $sy)",
                    rightPixels[sy * 4 + sx],
                    overlay[y * 8 + x],
                )
            }
        }
    }

    fun testThresholdZeroIsStrictEqualityAndTenCoversSmallDeltas() {
        val p = DecodedImage.argb(255, 10, 20, 30)
        val q = DecodedImage.argb(255, 10, 20, 31)
        val leftPixels = intArrayOf(p, p)
        val rightPixels = intArrayOf(p, q)
        val panel = openPanel(
            addFile("threshold-left.ktx", TestTextures.rgba8(2, 1, leftPixels)),
            addFile("threshold-right.ktx", TestTextures.rgba8(2, 1, rightPixels)),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }

        val match = OverlayMath.DEFAULT_MATCH_COLOR_ARGB
        val initial = panel.overlayPixelsOrNull()!!
        assertEquals("delta 0 must be covered at 0%", OverlayMath.compositeSourceOver(match, p), initial[0])
        assertEquals("delta 1 must not be covered at 0%", q, initial[1])

        // Out-of-scale values are coerced to the 10 % UI maximum (threshold 26).
        panel.setThresholdPercent(100)
        assertEquals("100 must be coerced to the 10 % maximum", 10, panel.thresholdPercent())
        val expected = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(10), match)
        awaitCondition("10% must cover the delta-1 texel") {
            panel.overlayPixelsOrNull()?.contentEquals(expected) == true
        }
        val full = panel.overlayPixelsOrNull()!!
        assertEquals(OverlayMath.compositeSourceOver(match, p), full[0])
        assertEquals(OverlayMath.compositeSourceOver(match, q), full[1])
    }

    fun testTenPercentThresholdCoversDeltasUpTo26Only() {
        val p = DecodedImage.argb(255, 0, 0, 0)
        val within = DecodedImage.argb(255, 26, 0, 0) // delta 26, within 10 %
        val above = DecodedImage.argb(255, 27, 0, 0) // delta 27, above 10 %
        val panel = openPanel(
            addFile("ten-left.ktx", TestTextures.rgba8(3, 1, intArrayOf(p, p, p))),
            addFile("ten-right.ktx", TestTextures.rgba8(3, 1, intArrayOf(p, within, above))),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }

        panel.setThresholdPercent(10)
        assertEquals("10 % must map to threshold 26", 26, OverlayMath.thresholdFromPercent(10))
        val match = OverlayMath.DEFAULT_MATCH_COLOR_ARGB
        val expected = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(26, match)
        awaitCondition("10% must cover delta 26 and keep delta 27") {
            panel.overlayPixelsOrNull()?.contentEquals(expected) == true
        }
        val overlay = panel.overlayPixelsOrNull()!!
        assertEquals("delta 0 must be covered at 10%", OverlayMath.compositeSourceOver(match, p), overlay[0])
        assertEquals("delta 26 must be covered at 10%", OverlayMath.compositeSourceOver(match, within), overlay[1])
        assertEquals("delta 27 must stay the after pixel at 10%", above, overlay[2])
    }

    fun testThresholdBoundaryIsInclusive() {
        val p = DecodedImage.argb(255, 0, 0, 0)
        val q = DecodedImage.argb(245, 0, 0, 0) // alpha delta 10
        val panel = openPanel(
            addFile("boundary-left.ktx", TestTextures.rgba8(2, 1, intArrayOf(p, p))),
            addFile("boundary-right.ktx", TestTextures.rgba8(2, 1, intArrayOf(p, q))),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }

        val match = OverlayMath.DEFAULT_MATCH_COLOR_ARGB
        // thresholdFromPercent(4) == 10, exactly the delta: inclusive.
        assertEquals(10, OverlayMath.thresholdFromPercent(4))
        panel.setThresholdPercent(4)
        awaitCondition("the delta-10 texel must match at threshold 10") {
            panel.overlayPixelsOrNull()?.get(1) == OverlayMath.compositeSourceOver(match, q)
        }

        // thresholdFromPercent(3) == 8 < 10: the texel must stay uncovered.
        assertEquals(8, OverlayMath.thresholdFromPercent(3))
        panel.setThresholdPercent(3)
        awaitCondition("the delta-10 texel must not match at threshold 8") {
            panel.overlayPixelsOrNull()?.get(1) == q
        }
    }

    fun testMatchColorChangeRerendersOverlay() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }

        val other = DecodedImage.argb(64, 255, 0, 0)
        panel.setMatchColor(other)
        assertEquals("matchColorArgb must return the new colour", other, panel.matchColorArgb())

        val expected = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(0), other)
        awaitCondition("the overlay must be rerendered with the new colour") {
            panel.overlayPixelsOrNull()?.contentEquals(expected) == true
        }
        val overlay = panel.overlayPixelsOrNull()!!
        assertEquals(
            "the equal texel must be composited with the new colour",
            OverlayMath.compositeSourceOver(other, fixture.leftColor),
            overlay[0],
        )
        assertEquals("the composite keeps an opaque result over an opaque destination", 255, (overlay[0] ushr 24) and 0xFF)
        assertEquals("the differing texel must stay the after pixel", fixture.rightDiffColor, overlay[10])
    }

    fun testHiddenRightDecodeUpdatesOverlayWhenCompare() {
        val leftPixels = IntArray(8 * 8) { DecodedImage.argb(255, 1, 2, 3) }
        val rightPixels = gradient(8, 8)
        val panel = openPanel(
            addFile("hidden-left.ktx", TestTextures.rgba8(8, 8, leftPixels)),
            addFile("hidden-right.ktx2", TestTextures.zstdKtx2(8, 8, rightPixels, levels = 3)),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the initial overlay must be computed") { panel.overlayPixelsOrNull() != null }
        val initial = panel.overlayPixelsOrNull()!!.copyOf()
        assertTrue("the right side must be hidden in COMPARE", !panel.rightSidePanel().isVisible)

        val rightSide = panel.rightSidePanel()
        rightSide.applySelection(SideSelection(level = 1))
        awaitCondition("the hidden right side must decode mip level 1") {
            panel.rightImageOrNull()?.width == 4 && panel.rightImageOrNull()?.height == 4
        }
        val expected = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(0), OverlayMath.DEFAULT_MATCH_COLOR_ARGB)
        awaitCondition("the overlay must be rebuilt from the new right image") {
            panel.overlayPixelsOrNull()?.contentEquals(expected) == true
        }
        assertFalse("the overlay must actually change after the right mip change",
            panel.overlayPixelsOrNull()!!.contentEquals(initial))
    }

    fun testPerLevelLeftErrorDropsOverlayAndSelfHeals() {
        val leftColor = DecodedImage.argb(255, 40, 80, 120)
        val rightColor = DecodedImage.argb(255, 200, 100, 50)
        val leftFile = addFile(
            "broken-level-left.ktx2",
            brokenLevelKtx2(8, 8, IntArray(64) { leftColor }, levels = 3, brokenLevel = 1),
        )
        val rightFile = addFile("broken-level-right.ktx", TestTextures.rgba8(8, 8, IntArray(64) { rightColor }))
        val panel = openPanel(leftFile, rightFile)
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the initial overlay must be computed") { panel.overlayPixelsOrNull() != null }
        val leftSide = panel.leftSidePanel()
        assertFalse("the left side must not show an error initially", isErrorCardShown(leftSide))

        leftSide.applySelection(SideSelection(level = 1))
        awaitCondition("the broken level must show the left error card") { isErrorCardShown(leftSide) }
        spinEventQueue(10)
        assertNull("a per-level decode error must drop the overlay", panel.overlayPixelsOrNull())
        assertEquals("a per-level decode error must keep the stage in COMPARE",
            SubtractStage.COMPARE, panel.subtractStage())
        assertEquals("the panel must stay alive in SUBTRACT", DiffViewMode.SUBTRACT, panel.diffMode())
        assertTrue("the left error card must stay visible in COMPARE", isErrorCardShown(leftSide))
        assertNull("the overlay must not be republished while the side is in error",
            panel.overlayPixelsOrNull())

        // A cached valid level heals the side even though no decode runs.
        leftSide.applySelection(SideSelection(level = 0))
        awaitCondition("the cached level 0 must heal the overlay") { panel.overlayPixelsOrNull()?.size == 64 }
        assertFalse("the error card must be gone after returning to a valid level", isErrorCardShown(leftSide))

        // A freshly decoded valid level rebuilds the overlay from its pixels too.
        leftSide.applySelection(SideSelection(level = 1))
        awaitCondition("the broken level must show the left error card again") { isErrorCardShown(leftSide) }
        spinEventQueue(10)
        assertNull("the error must drop the overlay again", panel.overlayPixelsOrNull())
        leftSide.applySelection(SideSelection(level = 2))
        awaitCondition("the valid level 2 must decode") { panel.leftImageOrNull()?.width == 2 }
        assertFalse("the error card must be gone after decoding level 2", isErrorCardShown(leftSide))
        awaitCondition("the overlay must be rebuilt from the valid level 2") {
            panel.overlayPixelsOrNull()?.size == 4
        }
        val expected = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(0), OverlayMath.DEFAULT_MATCH_COLOR_ARGB)
        assertTrue("the rebuilt overlay must match the level 2 render",
            panel.overlayPixelsOrNull()!!.contentEquals(expected))
    }

    fun testBrokenRightInCompareFallsBackToLeftTexture() {
        val leftColor = DecodedImage.argb(255, 40, 80, 120)
        val leftFile = addFile("broken-left.ktx", TestTextures.rgba8(4, 4, IntArray(16) { leftColor }))
        val broken = addFile("broken-right.ktx", ByteArray(16))
        val panel = KtxDiffPanel(project, leftFile, broken)
        tracked += panel
        awaitCondition("the working left side must decode") { panel.leftImageOrNull() != null }
        val rightSide = panel.rightSidePanel()
        awaitCondition("the broken side must show its error card") { isErrorCardShown(rightSide) }
        layoutPanel(panel)

        panel.setDiffMode(DiffViewMode.SUBTRACT)
        spinEventQueue(10)
        assertEquals(SubtractStage.COMPARE, panel.subtractStage())
        assertNull("no overlay must be built without a right image", panel.overlayPixelsOrNull())
        assertTrue("COMPARE must show the left side", panel.leftSidePanel().isVisible)
        assertFalse("COMPARE must hide the right side", panel.rightSidePanel().isVisible)
        assertEquals("the left canvas must fall back to the left texture",
            leftColor, centerColor(panel.leftCanvas()))
        assertTrue("the broken right side must still own its error card", isErrorCardShown(rightSide))
        assertNull("the broken right side has no image", panel.rightImageOrNull())

        panel.setSubtractStage(SubtractStage.AFTER)
        spinEventQueue(5)
        assertFalse("AFTER must hide the left side", panel.leftSidePanel().isVisible)
        assertTrue("AFTER must show the right side", panel.rightSidePanel().isVisible)
        assertTrue("the right error card must be visible in AFTER", isErrorCardShown(rightSide))
        assertEquals("the panel must stay alive", DiffViewMode.SUBTRACT, panel.diffMode())
    }

    fun testBrokenLeftInCompareShowsErrorCardAndAfterShowsRight() {
        val rightColor = DecodedImage.argb(255, 200, 100, 50)
        val broken = addFile("broken-sub-left.ktx", ByteArray(16))
        val rightFile = addFile("broken-sub-right.ktx", TestTextures.rgba8(4, 4, IntArray(16) { rightColor }))
        val panel = KtxDiffPanel(project, broken, rightFile)
        tracked += panel
        awaitCondition("the working right side must decode") { panel.rightImageOrNull() != null }
        val leftSide = panel.leftSidePanel()
        awaitCondition("the broken left side must show its error card") { isErrorCardShown(leftSide) }
        layoutPanel(panel)

        panel.setDiffMode(DiffViewMode.SUBTRACT)
        spinEventQueue(10)
        assertEquals(SubtractStage.COMPARE, panel.subtractStage())
        assertNull("no overlay must be built without a left image", panel.overlayPixelsOrNull())
        assertTrue("COMPARE must show the left side", leftSide.isVisible)
        assertFalse("COMPARE must hide the right side", panel.rightSidePanel().isVisible)
        assertTrue("the left error card must be visible in COMPARE", isErrorCardShown(leftSide))
        assertNull("the broken left side has no image", panel.leftImageOrNull())

        panel.setSubtractStage(SubtractStage.AFTER)
        spinEventQueue(5)
        assertFalse("AFTER must hide the left side", leftSide.isVisible)
        assertTrue("AFTER must show the right side", panel.rightSidePanel().isVisible)
        assertNull("AFTER must not publish an overlay", panel.overlayPixelsOrNull())
        assertEquals("AFTER must show the right texture", rightColor, centerColor(panel.rightCanvas()))
        assertEquals("the panel must stay alive", DiffViewMode.SUBTRACT, panel.diffMode())
    }

    fun testVisibleSideFillsSplitterWidthInEveryStage() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }
        val splitter = panel.leftSidePanel().parent as JBSplitter
        for (stage in listOf(SubtractStage.BEFORE, SubtractStage.COMPARE, SubtractStage.AFTER)) {
            panel.setSubtractStage(stage)
            layoutPanel(panel)
            val visible = if (stage == SubtractStage.AFTER) panel.rightSidePanel() else panel.leftSidePanel()
            assertEquals("the visible side must fill the splitter width in $stage",
                splitter.width, visible.width)
        }
    }

    fun testChannelChangeRerendersOverlayInCompare() {
        val color = DecodedImage.argb(255, 40, 80, 120)
        val panel = openPanel(
            addFile("channel-left.ktx", TestTextures.rgba8(4, 4, IntArray(16) { color })),
            addFile("channel-right.ktx", TestTextures.rgba8(4, 4, IntArray(16) { color })),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }
        val overlayPixel = panel.overlayPixelsOrNull()!![0]
        assertEquals("RGB compare must show the overlay pixel", overlayPixel, centerColor(panel.leftCanvas()))

        @Suppress("UNCHECKED_CAST")
        val channel = descendants(panel.leftSidePanel())
            .filterIsInstance<JComboBox<*>>()
            .first { it.itemCount > 0 && it.getItemAt(0) is ChannelView } as JComboBox<ChannelView>
        channel.selectedItem = ChannelView.RED
        spinEventQueue(5)

        val expectedImage = ChannelRender.render(intArrayOf(overlayPixel), 1, 1, ChannelView.RED)
        val expected = expectedImage.getRGB(0, 0)
        assertEquals("a channel switch must re-render the overlay through ChannelRender",
            expected, centerColor(panel.leftCanvas()))
        assertFalse("the RED channel view must differ from the RGB overlay", expected == overlayPixel)
    }

    fun testSubtractModeStageThresholdAndColourAreEphemeral() {
        val leftColor = DecodedImage.argb(255, 40, 80, 120)
        val rightColor = DecodedImage.argb(255, 200, 100, 50)
        val leftFile = addFile("ephemeral-left.ktx", TestTextures.rgba8(4, 4, IntArray(16) { leftColor }))
        val rightFile = addFile("ephemeral-right.ktx", TestTextures.rgba8(4, 4, IntArray(16) { rightColor }))
        val panel = openPanel(leftFile, rightFile)
        panel.setSyncEnabled(false)
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }
        panel.setSubtractStage(SubtractStage.AFTER)
        panel.setThresholdPercent(7)
        panel.setMatchColor(DecodedImage.argb(255, 10, 20, 30))
        val captured = panel.captureState()
        assertFalse("syncViews=false must be captured", captured.syncViews)

        val restored = openPanel(leftFile, rightFile)
        restored.restoreState(captured)
        spinEventQueue(5)
        assertEquals("the subtraction mode is ephemeral", DiffViewMode.NORMAL, restored.diffMode())
        assertEquals("the subtraction stage is ephemeral", SubtractStage.COMPARE, restored.subtractStage())
        assertEquals("the threshold is ephemeral",
            OverlayMath.DEFAULT_THRESHOLD_PERCENT, restored.thresholdPercent())
        assertEquals("the match colour is ephemeral",
            OverlayMath.DEFAULT_MATCH_COLOR_ARGB, restored.matchColorArgb())
        assertFalse("syncViews must be restored like before", restored.isSyncEnabled())

        restored.setDiffMode(DiffViewMode.SUBTRACT)
        assertEquals("entering SUBTRACT must still start at COMPARE", SubtractStage.COMPARE, restored.subtractStage())
        assertEquals("entering SUBTRACT must keep the default threshold",
            OverlayMath.DEFAULT_THRESHOLD_PERCENT, restored.thresholdPercent())
        assertEquals("entering SUBTRACT must keep the default match colour",
            OverlayMath.DEFAULT_MATCH_COLOR_ARGB, restored.matchColorArgb())
    }

    fun testReturnToNormalCancelsPendingOverlayAndRestoresSplitter() {
        val p = DecodedImage.argb(255, 40, 80, 120)
        val q = DecodedImage.argb(255, 200, 100, 50)
        val panel = openPanel(
            addFile("cancel-left.ktx", TestTextures.rgba8(256, 256, IntArray(256 * 256) { p })),
            addFile("cancel-right.ktx", TestTextures.rgba8(256, 256, IntArray(256 * 256) { q })),
        )

        panel.setDiffMode(DiffViewMode.SUBTRACT)
        panel.setDiffMode(DiffViewMode.NORMAL)
        spinEventQueue(30)

        assertEquals("the panel must be back in NORMAL", DiffViewMode.NORMAL, panel.diffMode())
        assertNull("a canceled overlay must never be published", panel.overlayPixelsOrNull())
        assertTrue("the left side must be visible again", panel.leftSidePanel().isVisible)
        assertTrue("the right side must be visible again", panel.rightSidePanel().isVisible)
        assertSame("both sides must stay in the splitter", panel.leftSidePanel().parent, panel.rightSidePanel().parent)
        assertTrue("the sides' parent must be the splitter", panel.leftSidePanel().parent is JBSplitter)
        assertEquals("the left canvas must show the left texture", p, centerColor(panel.leftCanvas()))
    }

    fun testLeavingSubtractClearsOverrideSoonAfterEnter() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be applied") { panel.overlayPixelsOrNull() != null }
        assertEquals("COMPARE must show the overlay", fixture.rightDiffColor, centerColor(panel.leftCanvas()))

        panel.setDiffMode(DiffViewMode.NORMAL)
        spinEventQueue(10)
        assertNull("leaving SUBTRACT must drop the overlay", panel.overlayPixelsOrNull())
        assertEquals("the left canvas must show its own texture again",
            fixture.leftColor, centerColor(panel.leftCanvas()))
    }

    fun testRapidThresholdChangesApplyLatestValue() {
        val base = DecodedImage.argb(255, 0, 0, 0)
        val leftPixels = IntArray(4) { base }
        val rightPixels = intArrayOf(
            base,
            DecodedImage.argb(255, 10, 0, 0),
            DecodedImage.argb(255, 18, 0, 0),
            DecodedImage.argb(255, 26, 0, 0),
        )
        val panel = openPanel(
            addFile("rapid-left.ktx", TestTextures.rgba8(2, 2, leftPixels)),
            addFile("rapid-right.ktx", TestTextures.rgba8(2, 2, rightPixels)),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the initial overlay must be computed") { panel.overlayPixelsOrNull() != null }

        val match = OverlayMath.DEFAULT_MATCH_COLOR_ARGB
        // thresholdFromPercent(4, 7, 10) == 10, 18, 26.
        val expected4 = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(4), match)
        val expected7 = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(7), match)
        val expected10 = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(10), match)
        assertFalse("the fixture must render differently per threshold", expected4.contentEquals(expected10))
        assertFalse("the fixture must render differently at 7% too", expected7.contentEquals(expected10))

        panel.setThresholdPercent(4)
        panel.setThresholdPercent(7)
        panel.setThresholdPercent(10)
        assertEquals("thresholdPercent must store the coerced value", 10, panel.thresholdPercent())
        awaitCondition("the latest threshold must win") {
            panel.overlayPixelsOrNull()?.contentEquals(expected10) == true
        }
        spinEventQueue(5)
        assertTrue("the latest threshold overlay must stay applied",
            panel.overlayPixelsOrNull()!!.contentEquals(expected10))
    }

    fun testDisposeWhileOverlayComputesIsSafe() {
        val p = DecodedImage.argb(255, 40, 80, 120)
        val q = DecodedImage.argb(255, 200, 100, 50)
        val panel = openPanel(
            addFile("dispose-left.ktx", TestTextures.rgba8(256, 256, IntArray(256 * 256) { p })),
            addFile("dispose-right.ktx", TestTextures.rgba8(256, 256, IntArray(256 * 256) { q })),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        panel.setThresholdPercent(4)
        panel.setThresholdPercent(7)
        panel.setThresholdPercent(10)

        panel.dispose()
        panel.dispose()
        spinEventQueue(50)
        // Tear-down disposes again; the whole point is that nothing throws or hangs.
        assertNull("a disposed panel must not publish overlay pixels", panel.overlayPixelsOrNull())
    }

    fun testPreferredFocusFollowsModeAndStage() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel

        assertSame("NORMAL must prefer the left canvas", panel.leftCanvas(), panel.preferredFocus)
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        assertSame("COMPARE must prefer the left canvas", panel.leftCanvas(), panel.preferredFocus)
        panel.setSubtractStage(SubtractStage.BEFORE)
        assertSame("BEFORE must prefer the left canvas", panel.leftCanvas(), panel.preferredFocus)
        panel.setSubtractStage(SubtractStage.AFTER)
        assertSame("AFTER must prefer the right canvas", panel.rightCanvas(), panel.preferredFocus)
        panel.setSubtractStage(SubtractStage.COMPARE)
        assertSame("returning to COMPARE must prefer the left canvas", panel.leftCanvas(), panel.preferredFocus)
        panel.setSubtractStage(SubtractStage.AFTER)
        panel.setDiffMode(DiffViewMode.NORMAL)
        assertSame("NORMAL must prefer the left canvas even after AFTER", panel.leftCanvas(), panel.preferredFocus)
    }

    // ---------------------------------------------------------------- view continuity

    fun testSubtractStageChangeCarriesUvViewWhenSyncOn() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        assertTrue("sync must be on by default", panel.isSyncEnabled())
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)

        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()
        leftCanvas.zoomIn()
        leftCanvas.zoomIn()
        val leftView = leftCanvas.uvView()!!

        // COMPARE -> AFTER: the right canvas takes the left (visible) view.
        panel.setSubtractStage(SubtractStage.AFTER)
        layoutPanel(panel)
        awaitCondition("the right canvas must receive the left view on entering AFTER") {
            sameView(rightCanvas.uvView(), leftView)
        }

        // AFTER: give the right canvas a distinct silent view.
        rightCanvas.setUvView(UvView(0.25, 0.75, 20.0))
        val rightApplied = rightCanvas.uvView()!!
        assertTrue("the right view must differ from the old left view",
            !sameView(rightApplied, leftView))

        // AFTER -> COMPARE: the left canvas takes the right (visible) view.
        panel.setSubtractStage(SubtractStage.COMPARE)
        layoutPanel(panel)
        awaitCondition("the left canvas must receive the right view when leaving AFTER") {
            sameView(leftCanvas.uvView(), rightApplied)
        }
    }

    fun testSubtractStageChangeKeepsOwnViewWhenSyncOff() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setSyncEnabled(false)
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)

        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()
        leftCanvas.zoomIn()
        leftCanvas.zoomIn()
        val leftView = leftCanvas.uvView()!!
        rightCanvas.setUvView(UvView(0.25, 0.75, 20.0))

        panel.setSubtractStage(SubtractStage.AFTER)
        layoutPanel(panel)
        // Back to COMPARE: the left canvas must still show its own view.
        panel.setSubtractStage(SubtractStage.COMPARE)
        layoutPanel(panel)
        awaitCondition("the left view must stay unchanged with sync off") {
            sameView(leftCanvas.uvView(), leftView)
        }
    }

    fun testStageRadioClicksCarryUvViewWhenSyncOn() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        assertTrue("sync must be on by default", panel.isSyncEnabled())
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)

        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()
        leftCanvas.zoomIn()
        leftCanvas.zoomIn()
        val leftView = leftCanvas.uvView()!!

        // Overlay -> Right click: the right canvas takes the left (visible) view.
        panel.stageRadioButton(SubtractStage.AFTER).doClick()
        layoutPanel(panel)
        awaitCondition("clicking Right must sync the left view into the right canvas") {
            sameView(rightCanvas.uvView(), leftView)
        }

        // AFTER: give the right canvas a distinct silent view.
        rightCanvas.setUvView(UvView(0.25, 0.75, 20.0))
        val rightApplied = rightCanvas.uvView()!!
        assertTrue(
            "the right view must differ from the old left view",
            !sameView(rightApplied, leftView),
        )

        // Right -> Overlay click: the left canvas takes the right (visible) view.
        panel.stageRadioButton(SubtractStage.COMPARE).doClick()
        layoutPanel(panel)
        awaitCondition("clicking Overlay must sync the right view into the left canvas") {
            sameView(leftCanvas.uvView(), rightApplied)
        }
    }

    fun testStageRadioClicksKeepOwnViewWhenSyncOff() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setSyncEnabled(false)
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)

        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()
        leftCanvas.zoomIn()
        leftCanvas.zoomIn()
        val leftView = leftCanvas.uvView()!!

        panel.stageRadioButton(SubtractStage.AFTER).doClick()
        layoutPanel(panel)
        rightCanvas.setUvView(UvView(0.25, 0.75, 20.0))
        val rightView = rightCanvas.uvView() ?: error("the right canvas must have a view in AFTER")
        assertTrue("the two sides must start on different views", !sameView(leftView, rightView))

        panel.stageRadioButton(SubtractStage.COMPARE).doClick()
        layoutPanel(panel)
        awaitCondition("the left view must stay unchanged with sync off after radio clicks") {
            sameView(leftCanvas.uvView(), leftView)
        }
        assertTrue(
            "the right view must stay unchanged with sync off after radio clicks",
            sameView(rightCanvas.uvView(), rightView),
        )
    }

    fun testEnteringSubtractFitsLeftImageToPanel() {
        for (syncOn in listOf(true, false)) {
            val fixture = openEqualDifferFixture()
            val panel = fixture.panel
            panel.setSyncEnabled(syncOn)
            val leftCanvas = panel.leftCanvas()
            // The half-width fit the side already has; the full-width fit must be wider.
            val halfFitSpanU = leftCanvas.uvView()!!.spanU
            // An off-centre, zoomed-in view set before the mode change must be replaced by the fit.
            leftCanvas.setUvView(UvView(0.2, 0.8, 20.0))
            assertFalse("the pre-fit view must not be a centred fit", isFitView(leftCanvas))

            panel.setDiffMode(DiffViewMode.SUBTRACT)
            layoutPanel(panel)
            awaitCondition("entering SUBTRACT must fit the left canvas into the full-width viewport") {
                isFitView(leftCanvas)
            }
            assertTrue(
                "the full-width fit must show more of the texture than the half-width fit (sync=$syncOn)",
                leftCanvas.uvView()!!.spanU > halfFitSpanU,
            )
        }
    }

    fun testReturnToNormalFitsBothSidesInOwnHalves() {
        // Unequal fixture sizes: each side's fit view must differ, proving per-side fits.
        val leftPixels = IntArray(64) { DecodedImage.argb(255, 40, 80, 120) }
        val rightPixels = IntArray(64) { i -> DecodedImage.argb(255, (i % 16) * 16, (i / 16) * 64, 90) }
        val panel = openPanel(
            addFile("fit-normal-left.ktx", TestTextures.rgba8(8, 8, leftPixels)),
            addFile("fit-normal-right.ktx", TestTextures.rgba8(16, 4, rightPixels)),
        )
        panel.setSyncEnabled(false)
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)

        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()
        // Distinct non-centred views in SUBTRACT prove the return-to-NORMAL fit resets them.
        leftCanvas.setUvView(UvView(0.2, 0.7, 15.0))
        rightCanvas.setUvView(UvView(0.8, 0.3, 25.0))

        panel.setDiffMode(DiffViewMode.NORMAL)
        layoutPanel(panel)
        awaitCondition("returning to NORMAL must fit the left canvas into its half") {
            isFitView(leftCanvas)
        }
        awaitCondition("returning to NORMAL must fit the right canvas into its half") {
            isFitView(rightCanvas)
        }
        val leftView = leftCanvas.uvView()!!
        val rightView = rightCanvas.uvView()!!
        assertTrue("each side must fit its own image, not a copy of the other",
            abs(leftView.spanU - rightView.spanU) > 0.5)

        // The sync toggle stays off: a live zoom must not propagate to the other side.
        val rightBefore = rightCanvas.uvView()
        leftCanvas.zoomIn()
        spinEventQueue(5)
        assertTrue("with sync off the right view must stay untouched",
            sameView(rightBefore, rightCanvas.uvView()))
    }

    fun testReturnToNormalFitsEvenWhenSyncEnabled() {
        // Unequal fixture sizes (as in the sync-off return test): with equal 4x4 textures both
        // halves fit identically, so the carry-over-vs-fit distinction is unobservable.
        val leftPixels = IntArray(64) { DecodedImage.argb(255, 40, 80, 120) }
        val rightPixels = IntArray(64) { i -> DecodedImage.argb(255, (i % 16) * 16, (i / 16) * 64, 90) }
        val panel = openPanel(
            addFile("sync-on-return-left.ktx", TestTextures.rgba8(8, 8, leftPixels)),
            addFile("sync-on-return-right.ktx", TestTextures.rgba8(16, 4, rightPixels)),
        )
        assertTrue("sync must be on by default", panel.isSyncEnabled())
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)

        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()
        // Distinct non-centred views in SUBTRACT: the one-shot carry-over must not beat the fit.
        leftCanvas.setUvView(UvView(0.2, 0.8, 20.0))
        rightCanvas.setUvView(UvView(0.75, 0.25, 30.0))

        panel.setDiffMode(DiffViewMode.NORMAL)
        layoutPanel(panel)
        awaitCondition("the sync-enabled return must still fit the left canvas") {
            isFitView(leftCanvas)
        }
        awaitCondition("the sync-enabled return must still fit the right canvas") {
            isFitView(rightCanvas)
        }
        // Both fits clamp the scale at the 8.0 cap ((canvasWidth-32)/imageWidth is ~83 for the
        // 8x8 and ~42 for the 16x4 side at the ~699px half), so spanU = canvasWidth/(imageWidth*8):
        // ~699/64 ~= 10.9 on the left, ~699/128 ~= 5.5 on the right -- a ~5.4 difference proves
        // each side fitted its own image; the 0.5 threshold keeps a wide margin for layout jitter.
        val leftView = leftCanvas.uvView()!!
        val rightView = rightCanvas.uvView()!!
        assertTrue("each side must fit its own image, not a copy of the other",
            abs(leftView.spanU - rightView.spanU) > 0.5)

        // The live sync must keep working after the mode change: zooming the left side reaches
        // the right one, overwriting the distinct view set above.
        val rightBefore = rightCanvas.uvView()
        leftCanvas.zoomIn()
        awaitCondition("a programmatic zoom must still propagate through the live sync") {
            sameView(rightCanvas.uvView(), leftCanvas.uvView())
        }
        assertFalse("the propagated view must differ from the pre-zoom right view",
            sameView(rightBefore, rightCanvas.uvView()))
    }

    // ---------------------------------------------------------------- mode-change fit races

    /**
     * Characterisation of the SUBTRACT-entry fit race: the mode-change fit must end up computed
     * on the canvas bounds the splitter settles on after the expansion, whatever the relative
     * order of the layout pass and the event queue. Here the queue is drained right after the
     * mode switch, before any layout pass: a fit computed on the pre-expansion bounds and never
     * recomputed fails the expectation.
     */
    fun testEnteringSubtractFitSurvivesLateSplitterExpansion() {
        for (syncOn in listOf(true, false)) {
            val fixture = openEqualDifferFixture()
            val panel = fixture.panel
            panel.setSyncEnabled(syncOn)
            val leftCanvas = panel.leftCanvas()
            // An off-centre, zoomed-in view must be replaced by the full-width fit.
            leftCanvas.setUvView(UvView(0.2, 0.8, 20.0))

            panel.setDiffMode(DiffViewMode.SUBTRACT)
            // Drain the queue before any layout pass, so any queued fit runs on the bounds
            // the splitter had before the expansion (sync=$syncOn).
            spinEventQueue(10)

            // Only now the splitter expands the visible side to the full width.
            layoutPanel(panel)
            val leftSide = panel.leftSidePanel()
            val splitter = leftSide.parent as JBSplitter
            assertEquals("the visible side must fill the splitter width after the expansion",
                splitter.width, leftSide.width)
            assertTrue("the left canvas must have real bounds after the expansion",
                leftCanvas.width > 0 && leftCanvas.height > 0)

            awaitCondition("the canvas view must be centred after the expansion (sync=$syncOn)") {
                sameView(leftCanvas.uvView(), centredAtCurrentSpan(leftCanvas))
            }
            // The stale-fit case is caught by the centring check above: a fit kept on the
            // pre-expansion bounds holds that origin, and on the expanded width it centres the
            // viewport far outside the image (centerU ~= 11.4 != 0.5). The expansion itself is
            // pinned by the splitter and canvas-bounds asserts above; spanU is derived from the
            // live viewport width, so on this 4x4 fixture -- whose fit scale always clamps at
            // the 8.0 cap -- stale and corrected fits share it, and there is no span check.
        }
    }

    /**
     * Mirror of [testEnteringSubtractFitSurvivesLateSplitterExpansion] for the return to NORMAL:
     * the queue is drained while both sides still carry their SUBTRACT views, before the splitter
     * lays them out back in the halves; both mode-change fits must end up computed on the final
     * half-width bounds.
     */
    fun testReturnToNormalFitSurvivesLateSplitterExpansion() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }
        layoutPanel(panel)
        // Distinct non-centred views prove the late queued mode-change fits replace them.
        leftCanvas.setUvView(UvView(0.2, 0.8, 20.0))
        rightCanvas.setUvView(UvView(0.8, 0.3, 25.0))

        panel.setDiffMode(DiffViewMode.NORMAL)
        // Drain the queue before the splitter lays both sides back out.
        spinEventQueue(10)

        layoutPanel(panel)
        val splitter = panel.leftSidePanel().parent as JBSplitter
        val half = splitter.width / 2.0
        assertEquals("the left side must be back in its half after the expansion",
            half, panel.leftSidePanel().width.toDouble(), 1.0)
        assertEquals("the right side must be back in its half after the expansion",
            half, panel.rightSidePanel().width.toDouble(), 1.0)
        assertTrue("the left canvas must have real bounds after the expansion",
            leftCanvas.width > 0 && leftCanvas.height > 0)
        assertTrue("the right canvas must have real bounds after the expansion",
            rightCanvas.width > 0 && rightCanvas.height > 0)

        awaitCondition("the late-expanded left view must be centred") {
            sameView(leftCanvas.uvView(), centredAtCurrentSpan(leftCanvas))
        }
        awaitCondition("the late-expanded right view must be centred") {
            sameView(rightCanvas.uvView(), centredAtCurrentSpan(rightCanvas))
        }
        // Mirrors the entry race: the stale left fit is caught by the centring check above -- a
        // fit computed on the pre-relayout SUBTRACT full width holds that origin and centres the
        // viewport far outside the image (centerU ~= -10.5 != 0.5). The halved widths are pinned
        // by the splitter-side asserts above; spanU is derived from the live viewport width, so
        // stale and corrected fits share it under the 8.0 clamp, and there is no span check.
    }

    /**
     * Regression for the re-entry sync arming: leaving SUBTRACT remembers the stage, so
     * re-entering after the AFTER stage was remembered must not treat the reset to COMPARE as
     * an AFTER -> COMPARE transition. The old entry armed a one-shot syncFromRight; with
     * unchanged bounds (no layout between NORMAL and the re-entry) it ran on the event queue
     * spin and copied the right side's distinct view over the entry fit, breaking the
     * "fitted and centred on entry" requirement.
     */
    fun testReenteringSubtractFromRememberedAfterStageKeepsEntryFit() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        assertTrue("sync must be on by default", panel.isSyncEnabled())
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)

        val leftCanvas = panel.leftCanvas()
        val rightCanvas = panel.rightCanvas()

        // Remember the AFTER stage through the sliderless API and let the into-AFTER syncFromLeft
        // land, then give the right side a distinct view.
        panel.setSubtractStage(SubtractStage.AFTER)
        layoutPanel(panel)
        awaitCondition("the right canvas must receive the left view on entering AFTER") {
            sameView(rightCanvas.uvView(), leftCanvas.uvView())
        }
        rightCanvas.setUvView(UvView(0.75, 0.25, 30.0))

        // Leaving to NORMAL keeps the AFTER stage in memory; the return fits normalise both
        // sides, so the distinct view is set again after the return for the re-entry to copy.
        panel.setDiffMode(DiffViewMode.NORMAL)
        layoutPanel(panel)
        rightCanvas.setUvView(UvView(0.75, 0.25, 30.0))

        // Re-entering SUBTRACT resets the stage to COMPARE; the entry fit applies immediately
        // on the current bounds -- no layout runs between NORMAL and this re-entry, so the left
        // canvas bounds equal the previous step's.
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        val entrySpan = leftCanvas.uvView()!!.spanU

        // Drain the queue: a stale stage-transition syncFromRight would overwrite the entry fit
        // here; the fixed entry arms no stage sync on the reset.
        spinEventQueue(10)

        val after = leftCanvas.uvView()!!
        assertTrue("re-entering SUBTRACT must keep the left canvas centred",
            abs(after.centerU - 0.5) <= 1e-6 && abs(after.centerV - 0.5) <= 1e-6)
        assertEquals("re-entering SUBTRACT must keep the entry-fit span", entrySpan, after.spanU, 1e-6)
    }

    // ---------------------------------------------------------------- toolbar

    fun testSubtractToggleSwitchesModeAndShowsControls() {
        val panel = openEqualDifferFixture().panel
        val syncToggle = panel.syncToggle()
        val subtractToggle = panel.subtractToggle()
        val stageRadios = SubtractStage.entries.map { panel.stageRadioButton(it) }
        val thresholdSlider = panel.thresholdSlider()
        val thresholdLabel = panel.thresholdValueLabel()
        val swatch = panel.swatchButton()

        val top = topToolbar(panel)
        val rightToolbar = sideToolbar(panel.rightSidePanel())
        assertTrue(
            "the subtract controls must be hosted by the top toolbar",
            listOf(subtractToggle, thresholdSlider, thresholdLabel, swatch).all { control ->
                descendants(top).any { it === control }
            } && stageRadios.all { radio -> descendants(top).any { it === radio } },
        )
        assertTrue(
            "the sync toggle must be hosted by the right side toolbar",
            descendants(rightToolbar).any { it === syncToggle },
        )

        assertEquals("a fresh panel must start in NORMAL mode", DiffViewMode.NORMAL, panel.diffMode())
        assertTrue("NORMAL must show the sync toggle", syncToggle.isVisible)
        assertTrue("NORMAL must show the subtract toggle", subtractToggle.isVisible)
        assertFalse("NORMAL must keep the subtract toggle unselected", subtractToggle.isSelected)
        assertTrue("NORMAL must hide the stage radios", stageRadios.none { it.isVisible })
        assertFalse("NORMAL must hide the threshold slider", thresholdSlider.isVisible)
        assertFalse("NORMAL must hide the threshold label", thresholdLabel.isVisible)
        assertFalse("NORMAL must hide the swatch", swatch.isVisible)

        subtractToggle.doClick()
        assertEquals("clicking the subtract toggle must enter SUBTRACT", DiffViewMode.SUBTRACT, panel.diffMode())
        assertTrue("SUBTRACT must select the subtract toggle", subtractToggle.isSelected)
        assertFalse("SUBTRACT must hide the sync toggle", syncToggle.isVisible)
        assertTrue("SUBTRACT must show the subtract toggle", subtractToggle.isVisible)
        assertTrue("SUBTRACT must show the stage radios", stageRadios.all { it.isVisible })
        assertTrue("SUBTRACT must show the threshold slider", thresholdSlider.isVisible)
        assertTrue("SUBTRACT must show the threshold label", thresholdLabel.isVisible)
        assertTrue("SUBTRACT must show the swatch", swatch.isVisible)

        subtractToggle.doClick()
        assertEquals("a second click must return to NORMAL", DiffViewMode.NORMAL, panel.diffMode())
        assertFalse("NORMAL must clear the subtract selection", subtractToggle.isSelected)
        assertTrue("NORMAL must show the subtract toggle again", subtractToggle.isVisible)
        assertTrue("NORMAL must show the sync toggle again", syncToggle.isVisible)
        assertTrue("NORMAL must hide the stage radios again", stageRadios.none { it.isVisible })
        assertFalse("NORMAL must hide the threshold slider again", thresholdSlider.isVisible)
        assertFalse("NORMAL must hide the threshold label again", thresholdLabel.isVisible)
        assertFalse("NORMAL must hide the swatch again", swatch.isVisible)
    }

    /**
     * Regression for the user-reported defect: the mode controls used to live in the left side's
     * toolbar, so the AFTER stage (which hides the whole left side) removed them from the screen
     * and left no way to switch stage or leave SUBTRACT. They now live in the always-present top
     * toolbar, so every stage keeps all seven controls visible and the subtract toggle can still
     * leave SUBTRACT from AFTER.
     */
    fun testModeControlsStayInTopToolbarOnAfterStage() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)
        val top = topToolbar(panel)
        val controls = listOf(
            panel.subtractToggle(),
            panel.stageRadioButton(SubtractStage.BEFORE),
            panel.stageRadioButton(SubtractStage.COMPARE),
            panel.stageRadioButton(SubtractStage.AFTER),
            panel.thresholdSlider(),
            panel.thresholdValueLabel(),
            panel.swatchButton(),
        )
        assertTrue("SUBTRACT must show all seven mode controls", controls.all { it.isVisible })

        panel.stageRadioButton(SubtractStage.AFTER).doClick()
        layoutPanel(panel)
        assertEquals("clicking Right must select AFTER", SubtractStage.AFTER, panel.subtractStage())
        assertFalse("AFTER must hide the left side", panel.leftSidePanel().isVisible)
        assertTrue("AFTER must show the right side", panel.rightSidePanel().isVisible)
        assertTrue("the top toolbar must stay visible on AFTER", top.isVisible)
        assertTrue(
            "the mode controls must stay visible in the top toolbar on AFTER",
            controls.all { it.isVisible },
        )
        assertTrue(
            "the mode controls must stay hosted by the top toolbar on AFTER",
            controls.all { control -> descendants(top).any { it === control } },
        )
        assertEquals(
            "the top toolbar must still show the seven mode controls and the back button on AFTER",
            8,
            top.components.count { it.isVisible },
        )
        for (control in controls) {
            assertTrue(
                "mode control ${control.javaClass.simpleName} must have real bounds on AFTER: ${control.bounds}",
                control.width > 0 && control.height > 0,
            )
            assertFalse(
                "mode control ${control.javaClass.simpleName} must not be inside the hidden left side",
                SwingUtilities.isDescendingFrom(control, panel.leftSidePanel()),
            )
        }

        panel.subtractToggle().doClick()
        assertEquals(
            "the subtract toggle must still leave SUBTRACT from the AFTER stage",
            DiffViewMode.NORMAL,
            panel.diffMode(),
        )
    }

    fun testStageRadiosAreFlatIconOnlyRadios() {
        val panel = openEqualDifferFixture().panel
        val expectations = listOf(
            Triple(SubtractStage.BEFORE, AllIcons.General.ArrowLeft, "left"),
            Triple(SubtractStage.COMPARE, AllIcons.Actions.Diff, "overlay"),
            Triple(SubtractStage.AFTER, AllIcons.General.ArrowRight, "right"),
        )
        for ((stage, icon, key) in expectations) {
            val radio = panel.stageRadioButton(stage)
            assertEquals("the $stage stage must be a KtxRadioButton", KtxRadioButton::class.java, radio.javaClass)
            assertSame("the $stage radio must show its icon", icon, radio.icon)
            assertTrue("the $stage radio must be icon-only", radio.text.isEmpty())
            assertEquals(
                "the $stage radio tooltip must carry the compare.stage.$key.tooltip label",
                KtxViewerBundle.message("compare.stage.$key.tooltip"),
                radio.toolTipText,
            )
            assertEquals(
                "the $stage radio accessible name must carry the compare.stage.$key label",
                KtxViewerBundle.message("compare.stage.$key"),
                radio.accessibleContext.accessibleName,
            )
            assertFalse(
                "the $stage radio tooltip must differ from its accessible name label",
                radio.toolTipText == radio.accessibleContext.accessibleName,
            )
            assertFalse("a flat radio must not paint a border", radio.isBorderPainted)
            assertFalse("a flat radio must not fill its content area", radio.isContentAreaFilled)
            assertFalse("a flat radio must not take focus", radio.isFocusable)
            assertFalse("a flat radio must not be opaque", radio.isOpaque)
            assertFalse("a flat radio must not paint a focus ring", radio.isFocusPainted)
            assertTrue("a flat radio must track hover", radio.isRolloverEnabled)
            val preferred = radio.preferredSize
            assertTrue(
                "the $stage radio must be square: $preferred",
                preferred.height > 0 && preferred.width == preferred.height,
            )
        }
    }

    fun testTopToolbarHoldsModeControlsAndBackButton() {
        val panel = openEqualDifferFixture().panel
        val top = topToolbar(panel)
        assertEquals(
            "the top toolbar must hold the 7 mode controls and the back button",
            8,
            top.componentCount,
        )
        assertEquals(
            "the top toolbar left group must list the mode controls in reading order",
            listOf<Component>(
                panel.subtractToggle(),
                panel.stageRadioButton(SubtractStage.BEFORE),
                panel.stageRadioButton(SubtractStage.COMPARE),
                panel.stageRadioButton(SubtractStage.AFTER),
                panel.thresholdSlider(),
                panel.thresholdValueLabel(),
                panel.swatchButton(),
            ),
            top.components.take(7).toList(),
        )
        val back = top.components.last()
        assertTrue("the last top toolbar control must be a back button", back is JButton)
        back as JButton
        assertSame("the top toolbar button must show the back icon", AllIcons.Actions.Back, back.icon)
        assertTrue("the back button must be icon-only", back.text.isEmpty())
        assertEquals(
            "the back button tooltip must carry the compare.back label",
            KtxViewerBundle.message("compare.back"),
            back.toolTipText,
        )
        assertEquals(
            "the back button accessible name must carry the compare.back label",
            KtxViewerBundle.message("compare.back"),
            back.accessibleContext.accessibleName,
        )

        val color = DecodedImage.argb(255, 40, 80, 120)
        val left = addFile("no-top-left.ktx", TestTextures.rgba8(4, 4, IntArray(16) { color }))
        val right = addFile("no-top-right.ktx", TestTextures.rgba8(4, 4, IntArray(16) { color }))
        val noBack = KtxDiffPanel(project, left, right, KtxDiffEditorState(), showBackButton = false)
        tracked += noBack
        val noBackTop = topToolbar(noBack)
        assertEquals(
            "a panel without the back button must still host the 7 mode controls in its top toolbar",
            7,
            noBackTop.componentCount,
        )
        assertSame(
            "the no-back top toolbar must start with the subtract toggle",
            noBack.subtractToggle(),
            noBackTop.components.first(),
        )
        assertTrue(
            "a panel without the back button must start with its top toolbar",
            noBack.components.firstOrNull() === noBackTop,
        )
        assertTrue(
            "a panel without the back button must have no back button anywhere",
            descendants(noBack).none { it is JButton && it.icon === AllIcons.Actions.Back },
        )
    }

    fun testSubtractToggleIsFlatIconOnlyToggle() {
        val toggle = openEqualDifferFixture().panel.subtractToggle()
        assertEquals("the subtract toggle must be a KtxToggleButton", KtxToggleButton::class.java, toggle.javaClass)
        assertSame("the subtract toggle must show the Diff icon", AllIcons.Actions.Diff, toggle.icon)
        assertTrue("the subtract toggle must be icon-only", toggle.text.isEmpty())
        assertEquals(
            "the subtract toggle tooltip must carry the compare.subtract.tooltip label",
            KtxViewerBundle.message("compare.subtract.tooltip"),
            toggle.toolTipText,
        )
        assertEquals(
            "the subtract toggle accessible name must carry the compare.subtract label",
            KtxViewerBundle.message("compare.subtract"),
            toggle.accessibleContext.accessibleName,
        )
        assertFalse("a flat toggle must not paint a border", toggle.isBorderPainted)
        assertFalse("a flat toggle must not fill its content area", toggle.isContentAreaFilled)
        assertFalse("a flat toggle must not take focus", toggle.isFocusable)
        assertFalse("a flat toggle must not be opaque", toggle.isOpaque)
        assertFalse("a flat toggle must not paint a focus ring", toggle.isFocusPainted)
        assertTrue("a flat toggle must track hover", toggle.isRolloverEnabled)
        val preferred = toggle.preferredSize
        assertTrue(
            "the subtract toggle must be square: $preferred",
            preferred.height > 0 && preferred.width == preferred.height,
        )
    }

    fun testStageRadiosDriveSubtractStageAndReflectOnPanel() {
        val panel = openEqualDifferFixture().panel
        val before = panel.stageRadioButton(SubtractStage.BEFORE)
        val overlay = panel.stageRadioButton(SubtractStage.COMPARE)
        val after = panel.stageRadioButton(SubtractStage.AFTER)

        panel.setDiffMode(DiffViewMode.SUBTRACT)
        assertEquals(SubtractStage.COMPARE, panel.subtractStage())
        assertTrue("entering SUBTRACT must select the Overlay radio", overlay.isSelected)
        assertFalse("only the Overlay radio may be selected", before.isSelected || after.isSelected)

        before.doClick()
        assertEquals("clicking Left must select BEFORE", SubtractStage.BEFORE, panel.subtractStage())
        assertTrue("the Left radio must reflect BEFORE", before.isSelected)
        assertFalse("the Overlay radio must be deselected", overlay.isSelected)
        assertFalse("the Right radio must be deselected", after.isSelected)
        assertTrue("BEFORE must show the left side", panel.leftSidePanel().isVisible)
        assertFalse("BEFORE must hide the right side", panel.rightSidePanel().isVisible)

        after.doClick()
        assertEquals("clicking Right must select AFTER", SubtractStage.AFTER, panel.subtractStage())
        assertTrue("the Right radio must reflect AFTER", after.isSelected)
        assertFalse("the Left radio must be deselected", before.isSelected)
        assertFalse("the Overlay radio must be deselected", overlay.isSelected)
        assertFalse("AFTER must hide the left side", panel.leftSidePanel().isVisible)
        assertTrue("AFTER must show the right side", panel.rightSidePanel().isVisible)

        overlay.doClick()
        assertEquals("clicking Overlay must select COMPARE", SubtractStage.COMPARE, panel.subtractStage())
        assertTrue("the Overlay radio must reflect COMPARE", overlay.isSelected)
        assertFalse("the Left radio must be deselected", before.isSelected)
        assertFalse("the Right radio must be deselected", after.isSelected)
        assertTrue("COMPARE must show the left side", panel.leftSidePanel().isVisible)
        assertFalse("COMPARE must hide the right side", panel.rightSidePanel().isVisible)

        panel.setSubtractStage(SubtractStage.BEFORE)
        assertTrue("programmatic BEFORE must select the Left radio", before.isSelected)
        assertFalse("programmatic BEFORE must deselect the Overlay radio", overlay.isSelected)
        panel.setSubtractStage(SubtractStage.AFTER)
        assertTrue("programmatic AFTER must select the Right radio", after.isSelected)
        assertFalse("programmatic AFTER must deselect the Left radio", before.isSelected)
        panel.setSubtractStage(SubtractStage.COMPARE)
        assertTrue("programmatic COMPARE must select the Overlay radio", overlay.isSelected)
        assertFalse("programmatic COMPARE must deselect the Right radio", after.isSelected)
    }

    fun testClickingActiveStageRadioIsNoOp() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }
        val overlay = panel.stageRadioButton(SubtractStage.COMPARE)
        assertTrue("entering SUBTRACT must select the Overlay radio", overlay.isSelected)
        val overlayPixels = panel.overlayPixelsOrNull()!!
        val leftCanvas = panel.leftCanvas()
        leftCanvas.setUvView(UvView(0.2, 0.8, 20.0))
        val viewBefore = leftCanvas.uvView()
        assertFalse("the pre-click view must not be a centred fit", isFitView(leftCanvas))

        overlay.doClick()
        spinEventQueue(10)

        assertEquals("an active radio click must not change the stage", SubtractStage.COMPARE, panel.subtractStage())
        assertTrue("an active radio click must keep the Overlay radio selected", overlay.isSelected)
        assertSame(
            "an active radio click must not invalidate the overlay",
            overlayPixels,
            panel.overlayPixelsOrNull(),
        )
        assertTrue(
            "an active radio click must not refit the canvas",
            sameView(viewBefore, leftCanvas.uvView()),
        )

        // The same no-op contract for an active non-COMPARE stage.
        val before = panel.stageRadioButton(SubtractStage.BEFORE)
        before.doClick()
        assertEquals(SubtractStage.BEFORE, panel.subtractStage())
        leftCanvas.setUvView(UvView(0.25, 0.75, 18.0))
        val beforeView = leftCanvas.uvView()
        before.doClick()
        spinEventQueue(5)
        assertEquals("an active BEFORE click must keep the stage", SubtractStage.BEFORE, panel.subtractStage())
        assertTrue("an active BEFORE click must keep the Left radio selected", before.isSelected)
        assertTrue(
            "an active BEFORE click must not refit the canvas",
            sameView(beforeView, leftCanvas.uvView()),
        )
    }

    fun testEnteringSubtractAlwaysStartsAtCompareStage() {
        val panel = openEqualDifferFixture().panel
        val toggle = panel.subtractToggle()
        val overlay = panel.stageRadioButton(SubtractStage.COMPARE)
        val after = panel.stageRadioButton(SubtractStage.AFTER)

        toggle.doClick()
        assertEquals(DiffViewMode.SUBTRACT, panel.diffMode())
        assertEquals("entering SUBTRACT must select COMPARE", SubtractStage.COMPARE, panel.subtractStage())
        assertTrue("the Overlay radio must show COMPARE on entry", overlay.isSelected)
        assertFalse("the Right radio must not be selected on entry", after.isSelected)

        after.doClick()
        assertEquals(SubtractStage.AFTER, panel.subtractStage())

        toggle.doClick()
        assertEquals(DiffViewMode.NORMAL, panel.diffMode())
        assertEquals("NORMAL remembers the last stage", SubtractStage.AFTER, panel.subtractStage())

        toggle.doClick()
        assertEquals(DiffViewMode.SUBTRACT, panel.diffMode())
        assertEquals("re-entering SUBTRACT must reset AFTER to COMPARE", SubtractStage.COMPARE, panel.subtractStage())
        assertTrue("the Overlay radio must reset to COMPARE", overlay.isSelected)
        assertFalse("the Right radio must be deselected", after.isSelected)
    }

    fun testThresholdSliderChangesMaskAndLabel() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the initial overlay must be computed") { panel.overlayPixelsOrNull() != null }
        val slider = panel.thresholdSlider()
        val label = panel.thresholdValueLabel()
        assertEquals(0, slider.minimum)
        assertEquals(10, slider.maximum)
        assertEquals(OverlayMath.MAX_THRESHOLD_PERCENT, slider.maximum)
        assertEquals(OverlayMath.DEFAULT_THRESHOLD_PERCENT, slider.value)
        assertEquals(KtxViewerBundle.message("compare.threshold.value", 0), label.text)
        assertEquals(
            "the threshold slider tooltip must carry the compare.threshold.tooltip label",
            KtxViewerBundle.message("compare.threshold.tooltip"),
            slider.toolTipText,
        )

        slider.value = 10
        assertEquals("the threshold slider must drive the threshold", 10, panel.thresholdPercent())
        assertEquals(
            "the threshold label must follow the slider",
            KtxViewerBundle.message("compare.threshold.value", 10),
            label.text,
        )
        val match = panel.matchColorArgb()
        val expectedTen = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(10), match)
        awaitCondition("10% must render the expected mask") {
            panel.overlayPixelsOrNull()?.contentEquals(expectedTen) == true
        }
        val ten = panel.overlayPixelsOrNull()!!
        for (i in ten.indices) {
            val afterPixel = if (i % 4 == 0) fixture.leftColor else fixture.rightDiffColor
            val expectedPixel = if (i % 4 == 0) {
                OverlayMath.compositeSourceOver(match, afterPixel)
            } else {
                afterPixel
            }
            assertEquals(
                "10% must cover equal texels and keep far-differing texel $i",
                expectedPixel,
                ten[i],
            )
        }

        slider.value = 0
        assertEquals("the threshold slider must drive the threshold back to 0", 0, panel.thresholdPercent())
        assertEquals(
            "the threshold label must follow the slider back to 0",
            KtxViewerBundle.message("compare.threshold.value", 0),
            label.text,
        )
        val expectedStrict = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(0), match)
        awaitCondition("0% must keep strict equality") {
            panel.overlayPixelsOrNull()?.contentEquals(expectedStrict) == true
        }

        panel.setThresholdPercent(7)
        assertEquals("programmatic threshold must move the slider", 7, slider.value)
        assertEquals(
            "programmatic threshold must update the label",
            KtxViewerBundle.message("compare.threshold.value", 7),
            label.text,
        )

        panel.setThresholdPercent(11)
        assertEquals("11 must be coerced to the 10 % maximum", 10, panel.thresholdPercent())
        assertEquals("coerced threshold must move the slider", 10, slider.value)
        assertEquals(
            "coerced threshold must update the label",
            KtxViewerBundle.message("compare.threshold.value", 10),
            label.text,
        )
        panel.setThresholdPercent(100)
        assertEquals("100 must be coerced to the 10 % maximum", 10, panel.thresholdPercent())
    }

    fun testSwatchOpensColorChooserSeamWithLivePreview() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the initial overlay must be computed") { panel.overlayPixelsOrNull() != null }
        val swatch = panel.swatchButton()
        val initial = panel.matchColorArgb()
        assertEquals("the match colour must default to the contract constant",
            OverlayMath.DEFAULT_MATCH_COLOR_ARGB, initial)
        assertEquals("the swatch must start with the default match colour", Color(initial, true), swatch.color)

        var anchorSeen: Component? = null
        var currentSeen: Color? = null
        var onChangeSeen: ((Int) -> Unit)? = null
        var opens = 0
        panel.openColorChooser = { anchor, current, onChange ->
            opens++
            anchorSeen = anchor
            currentSeen = current
            onChangeSeen = onChange
        }

        swatch.doClick()
        assertEquals("the swatch click must open the colour chooser seam", 1, opens)
        assertSame("the colour chooser must be anchored at the swatch", swatch, anchorSeen)
        assertEquals(
            "the colour chooser must receive the current match colour with alpha",
            Color(initial, true),
            currentSeen,
        )
        assertNotNull("the colour chooser must receive the live-change callback", onChangeSeen)

        val first = (0x40 shl 24) or (17 shl 16) or (34 shl 8) or 51
        val second = (0x40 shl 24) or (200 shl 16) or (10 shl 8) or 30
        onChangeSeen!!(first)
        assertEquals("the first live change must update the match colour", first, panel.matchColorArgb())
        assertEquals("the swatch must follow the live colour", Color(first, true), swatch.color)
        onChangeSeen!!(second)
        assertEquals("the last live change must win", second, panel.matchColorArgb())
        assertEquals("the swatch must show the last live colour", Color(second, true), swatch.color)

        val expected = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(panel.thresholdPercent()), second)
        awaitCondition("the overlay must rerender with the live colour") {
            panel.overlayPixelsOrNull()?.contentEquals(expected) == true
        }
        for (i in expected.indices) {
            val expectedPixel = if (i % 4 == 0) {
                OverlayMath.compositeSourceOver(second, fixture.leftColor)
            } else {
                fixture.rightDiffColor
            }
            assertEquals(
                "texel $i must reflect the live match colour",
                expectedPixel,
                panel.overlayPixelsOrNull()!![i],
            )
        }

        val direct = (0x40 shl 24) or 0x112233
        panel.setMatchColor(direct)
        assertEquals("the programmatic setter must keep alpha", direct, panel.matchColorArgb())
        assertEquals("the swatch must show the programmatic colour", Color(direct, true), swatch.color)
        val expectedDirect = OverlaySource(panel.leftImageOrNull()!!, panel.rightImageOrNull()!!)
            .render(OverlayMath.thresholdFromPercent(panel.thresholdPercent()), direct)
        awaitCondition("the overlay must rerender for the programmatic colour") {
            panel.overlayPixelsOrNull()?.contentEquals(expectedDirect) == true
        }

        panel.dispose()
        assertNull("dispose must clear the colour chooser seam", panel.openColorChooser)
        assertEquals("dispose must keep the last match colour", direct, panel.matchColorArgb())
        onChangeSeen!!(0x7F010203)
        assertEquals("a disposed panel must ignore live colour changes", direct, panel.matchColorArgb())
    }

    fun testDefaultColorChooserPopupReplacedOnReclickAndCanceledOnDispose() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        val swatch = panel.swatchButton()

        val popups = mutableListOf<FakePopup>()
        panel.createColorPopup = { _, _, _ ->
            val fake = FakePopup()
            popups += fake
            fake.popup
        }

        swatch.doClick()
        assertEquals("the swatch click must create one popup", 1, popups.size)
        assertNotNull("the created popup must be stored as the active popup", panel.colorPopupOrNull())
        assertFalse("a fresh popup must not be canceled", popups[0].canceled)

        swatch.doClick()
        assertEquals("the second click must create a new popup", 2, popups.size)
        assertTrue("the previous popup must be canceled before opening the new one", popups[0].canceled)
        assertFalse("the new popup must stay open", popups[1].canceled)
        assertSame("the active popup must be the last created one", popups[1].popup, panel.colorPopupOrNull())

        panel.dispose()
        assertTrue("dispose must cancel the active popup", popups[1].canceled)
        assertNull("dispose must clear the active popup", panel.colorPopupOrNull())
        assertNull("dispose must clear the popup factory seam", panel.createColorPopup)
        assertNull("dispose must clear the colour chooser seam", panel.openColorChooser)

        swatch.doClick()
        assertEquals("a disposed panel must not create new popups", 2, popups.size)
    }

    fun testSwatchAndSyncVisibilityFollowMode() {
        val panel = openEqualDifferFixture().panel
        val sync = panel.syncToggle()
        val subtract = panel.subtractToggle()
        val swatch = panel.swatchButton()
        val stageRadios = SubtractStage.entries.map { panel.stageRadioButton(it) }

        assertTrue("NORMAL must show the sync toggle", sync.isVisible)
        assertTrue("NORMAL must show the subtract toggle", subtract.isVisible)
        assertFalse("NORMAL must hide the swatch", swatch.isVisible)
        assertTrue("NORMAL must hide the stage radios", stageRadios.none { it.isVisible })
        assertFalse("NORMAL must leave the subtract toggle unselected", subtract.isSelected)

        panel.setDiffMode(DiffViewMode.SUBTRACT)
        assertFalse("SUBTRACT must hide the sync toggle", sync.isVisible)
        assertTrue("SUBTRACT must keep the subtract toggle visible", subtract.isVisible)
        assertTrue("SUBTRACT must select the subtract toggle", subtract.isSelected)
        assertTrue("SUBTRACT must show the swatch", swatch.isVisible)
        assertTrue("SUBTRACT must show the stage radios", stageRadios.all { it.isVisible })

        panel.setDiffMode(DiffViewMode.NORMAL)
        assertTrue("NORMAL must show the sync toggle again", sync.isVisible)
        assertTrue("NORMAL must keep the subtract toggle visible", subtract.isVisible)
        assertFalse("NORMAL must clear the subtract selection", subtract.isSelected)
        assertFalse("NORMAL must hide the swatch again", swatch.isVisible)
        assertTrue("NORMAL must hide the stage radios again", stageRadios.none { it.isVisible })
    }

    fun testNarrowTopToolbarWrapsModeControls() {
        val fixture = openEqualDifferFixture()
        val panel = fixture.panel
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        layoutPanel(panel)
        val top = topToolbar(panel)
        val subtractToggle = panel.subtractToggle()
        val stageRadios = SubtractStage.entries.map { panel.stageRadioButton(it) }
        val thresholdSlider = panel.thresholdSlider()
        val thresholdLabel = panel.thresholdValueLabel()
        val swatch = panel.swatchButton()
        val sync = panel.syncToggle()
        val subtractControls = listOf(subtractToggle, thresholdSlider, thresholdLabel, swatch)
        assertFalse("SUBTRACT must hide the sync toggle", sync.isVisible)
        assertTrue(
            "SUBTRACT must show the subtract controls",
            subtractControls.all { it.isVisible } && stageRadios.all { it.isVisible },
        )
        assertTrue(
            "the subtract controls must be hosted by the top toolbar",
            (subtractControls + stageRadios).all { control -> descendants(top).any { it === control } },
        )
        assertEquals(
            "the top toolbar must hold the 7 mode controls and the back button",
            8,
            top.componentCount,
        )
        assertEquals(
            "the right side toolbar must hold the 15 base slots and the leading sync toggle",
            16,
            sideToolbar(panel.rightSidePanel()).componentCount,
        )

        panel.setSize(JBUI.scale(260), JBUI.scale(600))
        layoutRecursively(panel)
        spinEventQueue(5)

        val leftGroup = top.components.take(7).filter { it.isVisible }
        assertTrue(
            "the narrow top toolbar must keep the subtract controls in its left group",
            subtractControls.all { it in leftGroup } && stageRadios.all { it in leftGroup },
        )
        val rows = leftGroup.map { it.bounds.y }.distinct()
        assertTrue(
            "the narrow top toolbar left group must wrap over several rows: ${leftGroup.map { it.bounds }}",
            rows.size > 1,
        )
        val visibleToolbar = top.components.filter { it.isVisible }
        assertNoOverlaps(visibleToolbar, "narrow top toolbar")
        for (component in visibleToolbar) {
            assertTrue(
                "top toolbar control must stay inside the toolbar width: ${component.bounds} vs ${top.width}",
                component.bounds.x >= 0 && component.bounds.x + component.bounds.width <= top.width,
            )
            assertTrue(
                "top toolbar control must stay inside the toolbar height: ${component.bounds} vs ${top.height}",
                component.bounds.y + component.bounds.height <= top.height,
            )
        }
        assertEquals(
            "the hidden controls must not leave a hole at the start of the left group",
            top.insets.left,
            leftGroup.first().bounds.x,
        )
        val back = top.components.last()
        val leftBottom = leftGroup.maxOf { it.bounds.y + it.bounds.height }
        assertTrue(
            "the narrow toolbar must place the back button below the mode controls: " +
                "${back.bounds} vs left bottom $leftBottom",
            back.bounds.y > leftBottom,
        )
    }

    // ---------------------------------------------------------------- offscreen render

    fun testSubtractViewOffscreenRender() {
        val size = 64
        val equalBottom = size * 2 / 3
        val equalA = DecodedImage.argb(255, 60, 120, 180)
        val equalB = DecodedImage.argb(255, 90, 150, 210)
        val leftDiff = DecodedImage.argb(255, 30, 40, 50)
        val rightDiff = DecodedImage.argb(255, 220, 80, 60)
        fun checker(x: Int, y: Int) = if (((x / 4) + (y / 4)) % 2 == 0) equalA else equalB
        val leftPixels = IntArray(size * size) { i ->
            val x = i % size
            val y = i / size
            if (y < equalBottom) checker(x, y) else leftDiff
        }
        val rightPixels = IntArray(size * size) { i ->
            val x = i % size
            val y = i / size
            if (y < equalBottom) checker(x, y) else rightDiff
        }
        val panel = openPanel(
            addFile("render-subtract-left.ktx", TestTextures.rgba8(size, size, leftPixels)),
            addFile("render-subtract-right.ktx", TestTextures.rgba8(size, size, rightPixels)),
        )
        panel.setDiffMode(DiffViewMode.SUBTRACT)
        awaitCondition("the overlay must be computed") { panel.overlayPixelsOrNull() != null }
        assertEquals(SubtractStage.COMPARE, panel.subtractStage())

        val match = OverlayMath.DEFAULT_MATCH_COLOR_ARGB
        val expectedMatchA = OverlayMath.compositeSourceOver(match, equalA)
        val expectedMatchB = OverlayMath.compositeSourceOver(match, equalB)

        val compare = renderPanelToFile(panel, "compare-subtract.png")
        assertTrue("the subtract compare render is unexpectedly flat: ${sampledColors(compare).size} colours",
            sampledColors(compare).size > 8)
        val compareColors = canvasColors(panel, compare, panel.leftCanvas())
        assertTrue("the overlay must paint the match colour over equal texels",
            expectedMatchA in compareColors && expectedMatchB in compareColors)
        assertTrue("the overlay must keep the after colour on differing texels", rightDiff in compareColors)
        assertFalse("the overlay must not paint the before colour on differing texels", leftDiff in compareColors)

        panel.setSubtractStage(SubtractStage.BEFORE)
        val before = renderPanelToFile(panel, "compare-subtract-before.png")
        assertTrue("the subtract before render is unexpectedly flat: ${sampledColors(before).size} colours",
            sampledColors(before).size > 8)
        val beforeColors = canvasColors(panel, before, panel.leftCanvas())
        assertTrue("BEFORE must paint the left texture", equalA in beforeColors && leftDiff in beforeColors)
        assertFalse("BEFORE must not paint the overlay match colour", expectedMatchA in beforeColors)
        assertFalse("BEFORE must not paint the right texture", rightDiff in beforeColors)

        panel.setSubtractStage(SubtractStage.AFTER)
        val after = renderPanelToFile(panel, "compare-subtract-after.png")
        assertTrue("the subtract after render is unexpectedly flat: ${sampledColors(after).size} colours",
            sampledColors(after).size > 8)
        val afterColors = canvasColors(panel, after, panel.rightCanvas())
        assertTrue("AFTER must paint the right texture", equalA in afterColors && rightDiff in afterColors)
        assertFalse("AFTER must not paint the overlay match colour", expectedMatchA in afterColors)
    }

    // ---------------------------------------------------------------- helpers

    private fun renderPanelToFile(panel: KtxDiffPanel, name: String): BufferedImage {
        layoutPanel(panel)
        val snapshot = BufferedImage(1400, 800, BufferedImage.TYPE_INT_RGB)
        val graphics = snapshot.createGraphics()
        try {
            panel.paint(graphics)
        } finally {
            graphics.dispose()
        }
        val renderDir = File("build/reports/render").apply { mkdirs() }
        ImageIO.write(snapshot, "png", File(renderDir, name))
        return snapshot
    }

    private fun sampledColors(snapshot: BufferedImage): HashSet<Int> {
        val colors = HashSet<Int>()
        for (y in 0 until snapshot.height step 7) {
            for (x in 0 until snapshot.width step 7) colors.add(snapshot.getRGB(x, y))
        }
        return colors
    }

    /** The colours painted inside [canvas], mapped to [panel] coordinates. */
    private fun canvasColors(panel: KtxDiffPanel, snapshot: BufferedImage, canvas: ImageCanvas): HashSet<Int> {
        val origin = SwingUtilities.convertPoint(canvas, 0, 0, panel)
        val end = SwingUtilities.convertPoint(canvas, canvas.width, canvas.height, panel)
        val colors = HashSet<Int>()
        val y1 = end.y.coerceIn(0, snapshot.height)
        val x1 = end.x.coerceIn(0, snapshot.width)
        for (y in origin.y.coerceAtLeast(0) until y1 step 2) {
            for (x in origin.x.coerceAtLeast(0) until x1 step 2) colors.add(snapshot.getRGB(x, y))
        }
        return colors
    }

    /** Minimal [JBPopup] stand-in: records [JBPopup.cancel] and ignores every other call. */
    private class FakePopup {
        var canceled = false
        val popup: JBPopup = Proxy.newProxyInstance(
            JBPopup::class.java.classLoader,
            arrayOf(JBPopup::class.java),
        ) { proxy, method, _ ->
            when (method.name) {
                "cancel" -> {
                    canceled = true
                    null
                }
                "toString" -> "FakePopup"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> false
                else -> defaultValue(method.returnType)
            }
        } as JBPopup

        private fun defaultValue(type: Class<*>): Any? = when (type) {
            java.lang.Boolean.TYPE -> false
            java.lang.Byte.TYPE -> 0.toByte()
            java.lang.Short.TYPE -> 0.toShort()
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            java.lang.Character.TYPE -> '\u0000'
            else -> null
        }
    }

    private class EqualDifferFixture(
        val panel: KtxDiffPanel,
        val leftColor: Int,
        val rightDiffColor: Int,
    )

    /**
     * A 4x4 fixture where column 0 matches and the other columns differ: texel 0 is equal
     * (`leftColor` on both sides), texel (2,2) and the canvas centre carry `rightDiffColor`.
     */
    private fun openEqualDifferFixture(): EqualDifferFixture {
        val leftColor = DecodedImage.argb(255, 40, 80, 120)
        val rightDiffColor = DecodedImage.argb(255, 200, 100, 50)
        val leftPixels = IntArray(16) { leftColor }
        val rightPixels = IntArray(16) { i -> if (i % 4 == 0) leftColor else rightDiffColor }
        val panel = openPanel(
            addFile("equal-left.ktx", TestTextures.rgba8(4, 4, leftPixels)),
            addFile("equal-right.ktx", TestTextures.rgba8(4, 4, rightPixels)),
        )
        return EqualDifferFixture(panel, leftColor, rightDiffColor)
    }

    private fun openPanel(left: VirtualFile, right: VirtualFile): KtxDiffPanel {
        val panel = KtxDiffPanel(project, left, right)
        tracked += panel
        awaitBothSides(panel)
        layoutPanel(panel)
        return panel
    }

    private fun layoutPanel(panel: KtxDiffPanel) {
        panel.setSize(1400, 800)
        layoutRecursively(panel)
        spinEventQueue(5)
    }

    private fun awaitBothSides(panel: KtxDiffPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "compare decode timed out" },
            { panel.leftImageOrNull() != null && panel.rightImageOrNull() != null },
            20,
        )
    }

    private fun awaitCondition(message: String, condition: () -> Boolean) {
        PlatformTestUtil.waitWithEventsDispatching({ message }, { condition() }, 20)
    }

    private fun spinEventQueue(rounds: Int) {
        var seen = 0
        PlatformTestUtil.waitWithEventsDispatching(
            { "event queue spin timed out" },
            {
                seen += 1
                seen >= rounds
            },
            20,
        )
    }

    private fun gradient(width: Int, height: Int): IntArray =
        IntArray(width * height) { i -> DecodedImage.argb(0xFF, (i % width) * 32, (i / width) * 32, 64) }

    /**
     * A Zstandard KTX2 whose [brokenLevel] payload is zeroed out: the header still parses and the
     * other levels decode, but decoding the corrupted level fails.
     */
    private fun brokenLevelKtx2(width: Int, height: Int, pixels: IntArray, levels: Int, brokenLevel: Int): ByteArray {
        val bytes = TestTextures.zstdKtx2(width, height, pixels, levels = levels)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val entry = KTX2_HEADER_BYTES + KTX2_LEVEL_ENTRY_BYTES * brokenLevel
        val offset = buffer.getLong(entry).toInt()
        val length = buffer.getLong(entry + 8).toInt()
        require(length > 0) { "the broken level must have a non-empty payload" }
        for (i in offset until offset + length) bytes[i] = 0
        return bytes
    }

    private fun addFile(name: String, bytes: ByteArray): VirtualFile {
        val file = File(tempDir, name)
        file.writeBytes(bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
            ?: error("cannot create $name")
    }

    private fun layoutRecursively(component: Component) {
        component.doLayout()
        if (component is Container) {
            for (child in component.components) layoutRecursively(child)
        }
    }

    private fun sideToolbar(side: KtxDiffSidePanel): Container =
        side.components.firstOrNull() as? Container
            ?: error("the side panel must start with a toolbar container")

    private fun topToolbarOrNull(panel: KtxDiffPanel): Container? =
        (panel.components.firstOrNull() as? Container)?.takeIf { it.layout is KtxToolbarLayout }

    private fun topToolbar(panel: KtxDiffPanel): Container =
        topToolbarOrNull(panel) ?: error("the compare panel must have a top toolbar")

    private fun assertNoOverlaps(components: List<Component>, label: String) {
        for (i in components.indices) {
            for (j in i + 1 until components.size) {
                val a = components[i].bounds
                val b = components[j].bounds
                assertFalse(
                    "$label: components $i ($a) and $j ($b) overlap",
                    Rectangle(a).intersects(Rectangle(b)),
                )
            }
        }
    }

    private fun descendants(root: Component): Sequence<Component> = sequence {
        yield(root)
        if (root is Container) {
            for (child in root.components) yieldAll(descendants(child))
        }
    }

    /** The colour of the canvas centre after painting it offscreen. */
    private fun centerColor(canvas: ImageCanvas): Int {
        val width = canvas.width.coerceAtLeast(1)
        val height = canvas.height.coerceAtLeast(1)
        val snapshot = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = snapshot.createGraphics()
        try {
            canvas.paint(graphics)
        } finally {
            graphics.dispose()
        }
        return snapshot.getRGB(width / 2, height / 2)
    }

    private fun isErrorCardShown(side: KtxDiffSidePanel): Boolean {
        val canvas = side.canvas
        val cards = descendants(side)
            .filterIsInstance<JPanel>()
            .firstOrNull { it.layout is CardLayout && canvas.parent === it }
            ?: return false
        val visible = cards.components.firstOrNull { it.isVisible } ?: return false
        if (visible === canvas) return false
        return descendants(visible).filterIsInstance<JTextArea>().any { it.text.isNotEmpty() }
    }

    private fun sameView(a: UvView?, b: UvView?): Boolean =
        a != null && b != null &&
            abs(a.centerU - b.centerU) <= 1e-6 &&
            abs(a.centerV - b.centerV) <= 1e-6 &&
            abs(a.spanU - b.spanU) <= 1e-6

    /**
     * A view centred on (0.5, 0.5) that keeps the canvas's current spanU. [sameView] against it
     * checks centring only: the span half is copied from the current view, so it cannot differ.
     * The race tests use it to catch a stale fit by its origin: a stale origin on the re-expanded
     * bounds centres the viewport far outside the image (centerU ~= 11.4 on entry, ~= -10.5 on
     * the return), while spanU is derived from the live viewport width and stale and re-fitted
     * views share it on the 4x4 fixture -- whose fit scale always clamps at the 8.0 cap -- so
     * fit-scale recomputation is not checked there, nor by any other mode-change test: every
     * mode-change fixture clamps the fit scale at 8.0 on both half and full width. The centring
     * check is what catches a stale fit; the 8.0 cap itself is pinned by
     * [testEnteringSubtractFitsLeftImageToPanel]'s `spanU > halfFitSpanU` assert (an uncapped
     * fit would yield spanU ~= 1.0 < the half-width fit span).
     */
    private fun centredAtCurrentSpan(canvas: ImageCanvas): UvView {
        val view = canvas.uvView() ?: error("the canvas must have an image and bounds to build the centred view")
        return UvView(0.5, 0.5, view.spanU)
    }

    /**
     * True when the canvas view is a centred fit of the whole image: the viewport centre maps
     * to the image centre and the visible width covers at least the full image width (the fit
     * keeps a margin, so a fitted view is always wider than the image).
     */
    private fun isFitView(canvas: ImageCanvas): Boolean {
        val view = canvas.uvView() ?: return false
        return abs(view.centerU - 0.5) <= 1e-6 &&
            abs(view.centerV - 0.5) <= 1e-6 &&
            view.spanU >= 1.0
    }

    private companion object {
        const val KTX2_HEADER_BYTES = 80
        const val KTX2_LEVEL_ENTRY_BYTES = 24
    }
}
