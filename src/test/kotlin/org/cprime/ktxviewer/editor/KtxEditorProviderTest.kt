package org.cprime.ktxviewer.editor

import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.ktxviewer.KtxFileType
import org.cprime.ktxviewer.TestTextures
import org.cprime.ktxviewer.decode.DecodedImage
import java.io.File
import java.nio.file.Files

/**
 * Opens a hand written KTX1 file through the real editor pipeline: provider registration,
 * background decoding and the canvas state.
 */
class KtxEditorProviderTest : BasePlatformTestCase() {

    private lateinit var tempDir: File

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("ktx-viewer-test").toFile()
    }

    override fun tearDown() {
        try {
            tempDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun testProviderClaimsTextureExtensionsOnly() {
        val provider = KtxFileEditorProvider()
        assertTrue("ktx is accepted", provider.accept(project, addFile("a.ktx", TestTextures.rgba8(2, 2, IntArray(4) { -1 }))))
        assertTrue("KTX2 is accepted", provider.accept(project, addFile("b.KTX2", TestTextures.rgba8(2, 2, IntArray(4) { -1 }))))
        assertFalse("png is rejected", provider.accept(project, addFile("c.png", ByteArray(8))))
        assertFalse("backup file is rejected", provider.accept(project, addFile("d.ktx.bak", ByteArray(8))))
        assertEquals("ktx-viewer", provider.getEditorTypeId())
    }

    fun testFileTypeIsRegisteredForBothExtensions() {
        val ktx = addFile("one.ktx", TestTextures.rgba8(2, 2, IntArray(4) { -1 }))
        val ktx2 = addFile("two.ktx2", TestTextures.rgba8(2, 2, IntArray(4) { -1 }))

        // The platform's "Open" action resolves the file type before it looks for editors and shows
        // the "register a file type" dialog when this is UnknownFileType. This assertion is the
        // regression guard for that dialog.
        assertEquals(KtxFileType.INSTANCE, FileTypeManager.getInstance().getFileTypeByFile(ktx))
        assertEquals(KtxFileType.INSTANCE, FileTypeManager.getInstance().getFileTypeByFile(ktx2))
        assertTrue("textures must stay out of indexing", KtxFileType.INSTANCE.isBinary)
        assertFalse("the IDE must allow file type associations", KtxFileType.INSTANCE.isReadOnly)
        val icon = KtxFileType.INSTANCE.icon
        assertEquals(16, icon.iconWidth)
        assertEquals(16, icon.iconHeight)
    }

    fun testEditorDecodesTextureInBackground() {
        val pixels = IntArray(8 * 8) { i ->
            DecodedImage.argb(0xFF, (i % 8) * 32, (i / 8) * 32, 64)
        }
        val file = addFile("gradient.ktx", TestTextures.rgba8(8, 8, pixels))

        val providers = FileEditorProvider.EP_FILE_EDITOR_PROVIDER.extensionList
        assertTrue(
            "the plugin.xml must register KtxFileEditorProvider, found: $providers",
            providers.any { it is KtxFileEditorProvider },
        )

        val editor = KtxFileEditorProvider().createEditor(project, file) as KtxFileEditor
        val panel = editor.component as KtxEditorPanel
        PlatformTestUtil.waitWithEventsDispatching(
            { "background texture decode timed out" },
            { panel.currentImageOrNull() != null },
            20,
        )
        val decoded = panel.currentImageOrNull()!!
        assertEquals(8, decoded.width)
        assertEquals(8, decoded.height)
        assertTrue("decoded pixels differ from the source", decoded.pixels.contentEquals(pixels))

        // Paint the whole editor (toolbar, canvas, metadata panel) offscreen: this catches layout
        // and painting regressions in the UI that unit tests on the decoder cannot see.
        panel.setSize(900, 600)
        layoutRecursively(panel)
        val snapshot = java.awt.image.BufferedImage(900, 600, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val graphics = snapshot.createGraphics()
        try {
            panel.paint(graphics)
        } finally {
            graphics.dispose()
        }
        val renderDir = File("build/reports/render").apply { mkdirs() }
        javax.imageio.ImageIO.write(snapshot, "png", File(renderDir, "editor.png"))
        val colors = HashSet<Int>()
        for (y in 0 until 600 step 7) {
            for (x in 0 until 900 step 7) colors.add(snapshot.getRGB(x, y))
        }
        assertTrue("the editor render is unexpectedly flat: ${colors.size} colours", colors.size > 8)

        editor.dispose()
    }

    private fun layoutRecursively(component: java.awt.Component) {
        component.doLayout()
        if (component is java.awt.Container) {
            for (child in component.components) layoutRecursively(child)
        }
    }

    private fun addFile(name: String, bytes: ByteArray): VirtualFile {
        val file = File(tempDir, name)
        file.writeBytes(bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
            ?: error("cannot create $name")
    }
}
