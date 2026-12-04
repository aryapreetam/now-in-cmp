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

import com.skydoves.landscapist.core.ImageRequest
import com.skydoves.landscapist.core.Landscapist
import com.skydoves.landscapist.core.LandscapistConfig
import com.skydoves.landscapist.core.decoder.DecodeResult
import com.skydoves.landscapist.core.decoder.RawImageData
import com.skydoves.landscapist.core.model.DataSource
import com.skydoves.landscapist.core.model.ImageResult
import com.skydoves.landscapist.core.network.FetchResult
import com.skydoves.landscapist.core.network.ImageFetcher
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The app's decoder chain, exercised end to end.
 *
 * These run on the desktop JVM and the iOS simulator rather than in `commonTest`: rasterising needs
 * real graphics, and an Android *host* test has only stubbed `android.graphics` classes.
 */
class NiaImagePipelineTest {

    private val decoder = SvgImageDecoder()

    private val topicIcon = """
        <?xml version="1.0" encoding="UTF-8"?>
        <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 24">
          <rect width="48" height="24" fill="#3DDC84"/>
        </svg>
    """.trimIndent().encodeToByteArray()

    @Test
    fun `an svg served without a content type still decodes`() = runTest {
        // The topic icons come back from Firebase without a usable content type, so the decoder has
        // to recognise the markup from the bytes alone.
        val result = decoder.decode(topicIcon, null, 96, 48, LandscapistConfig())

        assertTrue(result is DecodeResult.Success, "expected a bitmap, got $result")
        assertEquals(96, result.width)
        assertEquals(48, result.height)
    }

    @Test
    fun `an svg renders at the size the layout asked for rather than its own`() = runTest {
        // A vector has no natural resolution: a 48x24 document placed in a 192px-wide slot must
        // rasterise at 192, otherwise the icons are blurry on the topic header.
        val result = decoder.decode(topicIcon, "image/svg+xml", 192, null, LandscapistConfig())

        assertTrue(result is DecodeResult.Success)
        assertEquals(192, result.width)
        // The unbounded axis follows the document's own 2:1 ratio rather than stretching.
        assertEquals(96, result.height)
    }

    @Test
    fun `a raster image goes to the platform decoder and comes back drawable`() = runTest {
        val result = decoder.decode(ONE_PIXEL_PNG, "image/png", null, null, LandscapistConfig())

        // Desktop decodes to a BufferedImage while iOS returns encoded bytes, so this pins that
        // both come back as something the painter can actually draw.
        assertTrue(result is DecodeResult.Success, "expected a bitmap, got $result")
        assertEquals(1, result.width)
        assertEquals(1, result.height)
    }

    @Test
    fun `markup that is not an svg at all fails rather than rendering blank`() = runTest {
        val result = decoder.decode(
            "<svg>this is not closed and not valid".encodeToByteArray(),
            "image/svg+xml",
            32,
            32,
            LandscapistConfig(),
        )

        assertTrue(result is DecodeResult.Error, "expected an error, got $result")
    }

    @Test
    fun `svg fetcher pre-decodes svg into Decoded result while leaving progressive default true`() = runTest {
        val fetcher = SvgImageFetcher(FakeImageFetcher(topicIcon, mimeType = null))
        val landscapist = Landscapist.builder()
            .fetcher(fetcher)
            .decoder(decoder)
            .build()
        val request = ImageRequest.builder()
            .model("https://example.com/topic.svg")
            .size(96, 48)
            .build()

        val results = landscapist.load(request).toList()
        val success = results.filterIsInstance<ImageResult.Success>().lastOrNull()

        assertTrue(request.progressiveEnabled)
        assertTrue(success != null, "expected ImageResult.Success, got $results")
        assertFalse(success.data is RawImageData, "SVG should be rasterized rather than raw bytes")
        assertEquals(96, success.originalWidth)
        assertEquals(48, success.originalHeight)
    }

    @Test
    fun `svg fetcher passes raster payloads through as FetchResult Success`() = runTest {
        val fetcher = SvgImageFetcher(FakeImageFetcher(ONE_PIXEL_PNG, mimeType = "image/png"))
        val fetched = fetcher.fetch(ImageRequest.builder().model("https://example.com/pixel.png").build())

        assertTrue(fetched is FetchResult.Success, "expected FetchResult.Success, got $fetched")
        assertEquals("image/png", fetched.mimeType)
    }

    @Test
    fun `svg fetcher turns invalid svg markup into FetchResult Error`() = runTest {
        val fetcher = SvgImageFetcher(
            FakeImageFetcher("<svg>broken".encodeToByteArray(), mimeType = "image/svg+xml"),
        )
        val fetched = fetcher.fetch(ImageRequest.builder().model("https://example.com/broken.svg").build())

        assertTrue(fetched is FetchResult.Error, "expected FetchResult.Error, got $fetched")
    }
}

private class FakeImageFetcher(private val payload: ByteArray, private val mimeType: String?) : ImageFetcher {
    override fun canHandle(model: Any?): Boolean = true

    override suspend fun fetch(request: ImageRequest): FetchResult = FetchResult.Success(
        data = payload,
        mimeType = mimeType,
        dataSource = DataSource.NETWORK,
    )
}

/** A 1x1 opaque PNG, small enough to inline and enough to prove the raster path end to end. */
private val ONE_PIXEL_PNG: ByteArray = byteArrayOf(
    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
    0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53,
    0xDE.toByte(), 0x00, 0x00, 0x00, 0x0C, 0x49, 0x44, 0x41,
    0x54, 0x08, 0xD7.toByte(), 0x63, 0xF8.toByte(), 0xCF.toByte(), 0xC0.toByte(), 0x00,
    0x00, 0x03, 0x01, 0x01, 0x00, 0x18.toByte(), 0xDD.toByte(), 0x8D.toByte(),
    0xB0.toByte(), 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E,
    0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
)
