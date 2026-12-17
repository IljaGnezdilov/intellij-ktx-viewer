package org.cprime.ktxviewer.editor

/** Cache key of one decoded view: mip level, layer, face and array slice. */
internal data class DecodeKey(val level: Int, val layer: Int, val face: Int, val slice: Int)
