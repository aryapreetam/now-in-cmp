/*
 * Designed and developed by 2026 skydoves (Jaewoong Eum)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.skydoves.nowinandroid.ui.image

import com.skydoves.landscapist.core.LandscapistConfig
import com.skydoves.landscapist.core.decoder.DecodeResult
import com.skydoves.landscapist.core.decoder.ImageDecoder
import com.skydoves.landscapist.core.decoder.createPlatformDecoder

private const val SVG_MIME_TYPE: String = "image/svg+xml"
private const val SVG_PROLOGUE_LIMIT: Int = 1024
private const val DEFAULT_SVG_SIZE: Int = 512

private const val OPEN_ANGLE: Byte = '<'.code.toByte()
private val SVG_TAG: ByteArray = "<svg".encodeToByteArray()
private val COMMENT_OPEN: ByteArray = "<!--".encodeToByteArray()
private val COMMENT_CLOSE: ByteArray = "-->".encodeToByteArray()
private val BYTE_ORDER_MARK: ByteArray = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

private val SVG_WIDTH = svgAttributeRegex("width")
private val SVG_HEIGHT = svgAttributeRegex("height")
private val SVG_VIEW_BOX = svgAttributeRegex("viewBox")

/**
 * Local SVG decoder replacing `landscapist-svg` (which requires Kotlin 2.4 / 2.12.0+) for
 * compatibility with Landscapist 2.9.x on Kotlin 2.3.21.
 */
internal class SvgImageDecoder(private val delegate: ImageDecoder = createPlatformDecoder()) : ImageDecoder {

    override suspend fun decode(
        data: ByteArray,
        mimeType: String?,
        targetWidth: Int?,
        targetHeight: Int?,
        config: LandscapistConfig,
    ): DecodeResult = if (isSvg(data, mimeType)) {
        decodeSvg(data, targetWidth, targetHeight, config)
    } else {
        decodeRaster(delegate, data, mimeType, targetWidth, targetHeight, config)
    }

    internal fun decodeSvg(
        data: ByteArray,
        targetWidth: Int?,
        targetHeight: Int?,
        config: LandscapistConfig,
    ): DecodeResult {
        val intrinsic = readSvgDimensions(data)
        val size = svgRenderSize(
            intrinsicWidth = intrinsic?.width,
            intrinsicHeight = intrinsic?.height,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            maxSize = config.maxBitmapSize,
        )
        return rasterizeSvg(data, size.width, size.height)
    }
}

internal expect suspend fun decodeRaster(
    delegate: ImageDecoder,
    data: ByteArray,
    mimeType: String?,
    targetWidth: Int?,
    targetHeight: Int?,
    config: LandscapistConfig,
): DecodeResult

internal expect fun rasterizeSvg(data: ByteArray, width: Int, height: Int): DecodeResult

internal data class SvgSize(val width: Int, val height: Int)

internal fun svgRenderSize(
    intrinsicWidth: Int?,
    intrinsicHeight: Int?,
    targetWidth: Int?,
    targetHeight: Int?,
    maxSize: Int,
): SvgSize {
    val declaredWidth = intrinsicWidth?.takeIf { it > 0 }
    val declaredHeight = intrinsicHeight?.takeIf { it > 0 }
    val aspectRatio = if (declaredWidth != null && declaredHeight != null) {
        declaredWidth.toDouble() / declaredHeight.toDouble()
    } else {
        null
    }

    val width = targetWidth?.takeIf { it.isRealBound() }
    val height = targetHeight?.takeIf { it.isRealBound() }

    val resolvedWidth = width
        ?: height?.let { h -> aspectRatio?.let { (h * it).toInt() } }
        ?: declaredWidth
        ?: DEFAULT_SVG_SIZE
    val resolvedHeight = height
        ?: width?.let { w -> aspectRatio?.let { (w / it).toInt() } }
        ?: declaredHeight
        ?: DEFAULT_SVG_SIZE

    return SvgSize(
        width = resolvedWidth.coerceIn(1, maxSize),
        height = resolvedHeight.coerceIn(1, maxSize),
    )
}

private fun Int.isRealBound(): Boolean = this > 0 && this != Int.MAX_VALUE

internal fun isSvg(bytes: ByteArray, mimeType: String?): Boolean {
    if (mimeType != null && mimeType.substringBefore(';').trim().equals(SVG_MIME_TYPE, ignoreCase = true)) {
        return true
    }
    return bytes.indexOfSvgRootTag() != null
}

internal fun readSvgDimensions(bytes: ByteArray): SvgSize? {
    val tag = bytes.readSvgRootTag() ?: return null

    val width = SVG_WIDTH.attributeOf(tag)?.toSvgLengthOrNull()
    val height = SVG_HEIGHT.attributeOf(tag)?.toSvgLengthOrNull()
    svgSizeOrNull(width, height)?.let { return it }

    val viewBox = SVG_VIEW_BOX.attributeOf(tag)
        ?.split(' ', ',', '\t', '\n', '\r')
        ?.filter { it.isNotBlank() }
        ?: return null
    if (viewBox.size < 4) return null

    return svgSizeOrNull(viewBox[2].toSvgLengthOrNull(), viewBox[3].toSvgLengthOrNull())
}

private fun svgAttributeRegex(name: String) = Regex("""(?:^|\s)$name\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)

private fun Regex.attributeOf(tag: String): String? = find(tag)?.groupValues?.get(1)?.trim()

private fun ByteArray.indexOfSvgRootTag(): Int? {
    var index = if (startsWith(BYTE_ORDER_MARK, 0)) BYTE_ORDER_MARK.size else 0
    val limit = minOf(size, SVG_PROLOGUE_LIMIT)
    while (index < limit) {
        when {
            this[index].isAsciiWhitespace() -> index++
            this[index] != OPEN_ANGLE -> return null
            isPrologueAt(index) -> index = endOfPrologueAt(index, limit) ?: return null
            else -> return if (matchesSvgTagAt(index)) index else null
        }
    }
    return null
}

private fun ByteArray.isPrologueAt(index: Int): Boolean {
    val next = getOrNull(index + 1) ?: return false
    return next == '?'.code.toByte() || next == '!'.code.toByte()
}

private fun ByteArray.endOfPrologueAt(index: Int, limit: Int): Int? = if (startsWith(COMMENT_OPEN, index)) {
    indexOf(COMMENT_CLOSE, index + COMMENT_OPEN.size, limit)?.plus(COMMENT_CLOSE.size)
} else {
    indexOfByte('>'.code.toByte(), index + 1, limit)?.plus(1)
}

private fun ByteArray.matchesSvgTagAt(index: Int): Boolean {
    if (index + SVG_TAG.size > size) return false
    for (offset in SVG_TAG.indices) {
        if (this[index + offset].lowercaseAscii() != SVG_TAG[offset]) return false
    }
    val next = getOrNull(index + SVG_TAG.size) ?: return false
    return next.isAsciiWhitespace() || next == '>'.code.toByte() || next == '/'.code.toByte()
}

private fun ByteArray.readSvgRootTag(): String? {
    val start = indexOfSvgRootTag() ?: return null
    var quote: Byte = 0
    for (index in start until size) {
        val byte = this[index]
        when {
            quote != 0.toByte() -> if (byte == quote) quote = 0
            byte == '"'.code.toByte() || byte == '\''.code.toByte() -> quote = byte
            byte == '>'.code.toByte() -> return decodeToString(start, index + 1, false)
        }
    }
    return null
}

private fun String.toSvgLengthOrNull(): Float? {
    if (endsWith("%")) return null
    val number = takeWhile { it.isDigit() || it == '.' || it == '-' || it == '+' }
    return number.toFloatOrNull()
}

private fun svgSizeOrNull(width: Float?, height: Float?): SvgSize? {
    if (width == null || height == null || width <= 0f || height <= 0f) return null
    return SvgSize(width.toInt().coerceAtLeast(1), height.toInt().coerceAtLeast(1))
}

private fun ByteArray.startsWith(prefix: ByteArray, at: Int): Boolean {
    if (at + prefix.size > size) return false
    return prefix.indices.all { this[at + it] == prefix[it] }
}

private fun ByteArray.indexOf(target: ByteArray, from: Int, until: Int): Int? {
    for (index in from..minOf(until, size) - target.size) {
        if (startsWith(target, index)) return index
    }
    return null
}

private fun ByteArray.indexOfByte(target: Byte, from: Int, until: Int): Int? {
    for (index in from until minOf(until, size)) {
        if (this[index] == target) return index
    }
    return null
}

private fun Byte.isAsciiWhitespace(): Boolean = this == ' '.code.toByte() ||
    this == '\t'.code.toByte() ||
    this == '\n'.code.toByte() ||
    this == '\r'.code.toByte()

private fun Byte.lowercaseAscii(): Byte =
    if (this >= 'A'.code.toByte() && this <= 'Z'.code.toByte()) (this + 0x20).toByte() else this
