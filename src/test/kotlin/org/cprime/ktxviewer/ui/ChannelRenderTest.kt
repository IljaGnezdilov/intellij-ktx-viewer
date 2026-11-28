package org.cprime.ktxviewer.ui

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ChannelRenderTest {

    @Test
    fun `colour channel is shown as greyscale and keeps alpha`() {
        val pixels = intArrayOf(0x4080C0FF.toInt(), 0x00010203)
        val image = ChannelRender.render(pixels, 2, 1, ChannelView.GREEN)
        val output = (image.raster.dataBuffer as java.awt.image.DataBufferInt).data
        assertEquals(0x40C0C0C0, output[0])
        assertEquals(0x00020202, output[1])
    }

    @Test
    fun `alpha channel is shown opaque`() {
        val pixels = intArrayOf(0x10203040, 0xFF000000.toInt())
        val image = ChannelRender.render(pixels, 2, 1, ChannelView.ALPHA)
        val output = (image.raster.dataBuffer as java.awt.image.DataBufferInt).data
        assertEquals(0xFF101010.toInt(), output[0])
        assertEquals(0xFFFFFFFF.toInt(), output[1])
    }

    @Test
    fun `rgb keeps the decoded pixels`() {
        val pixels = intArrayOf(0x11223344, 0x55667788)
        val image = ChannelRender.render(pixels, 2, 1, ChannelView.RGB)
        val output = (image.raster.dataBuffer as java.awt.image.DataBufferInt).data
        assertEquals(pixels.toList(), output.take(2))
    }
}
