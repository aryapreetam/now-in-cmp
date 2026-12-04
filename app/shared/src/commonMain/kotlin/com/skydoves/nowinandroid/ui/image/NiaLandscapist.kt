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

import androidx.compose.runtime.Composable
import com.skydoves.landscapist.core.ImageRequest
import com.skydoves.landscapist.core.Landscapist
import com.skydoves.landscapist.core.LandscapistConfig
import com.skydoves.landscapist.core.NetworkConfig
import com.skydoves.landscapist.core.cache.DiskCache
import com.skydoves.landscapist.core.decoder.DecodeResult
import com.skydoves.landscapist.core.network.FetchResult
import com.skydoves.landscapist.core.network.ImageFetcher
import com.skydoves.landscapist.core.network.KtorImageFetcher
import io.ktor.client.HttpClient

/**
 * Builds the app's [Landscapist] instance.
 *
 * Provided through `LocalLandscapist`, which every `LandscapistImage` resolves before it falls back
 * to a default instance. That composition local is the override mechanism on every platform.
 *
 * Two things are deliberate here: the fetcher is handed the app's own Ktor client rather than
 * letting Landscapist start a second HTTP stack, and [SvgImageFetcher] + [SvgImageDecoder] handle
 * SVG topic icons via `FetchResult.Decoded` so Landscapist 2.9.x's default progressive decoder does
 * not bypass SVG rasterization (keeping raster progressive decoding and UI code untouched).
 */
@Composable
internal fun rememberNiaLandscapist(httpClient: HttpClient): Landscapist = rememberLandscapist(httpClient)

internal fun buildNiaLandscapist(httpClient: HttpClient, diskCache: DiskCache?): Landscapist {
    val svgDecoder = SvgImageDecoder()
    val config = LandscapistConfig()
    return Landscapist.builder()
        .config(config)
        .fetcher(SvgImageFetcher(KtorImageFetcher(httpClient, NetworkConfig()), svgDecoder, config))
        .decoder(svgDecoder)
        .apply { diskCache?.let { diskCache(it) } }
        .build()
}

/**
 * Wraps [delegate] to pre-decode SVG responses into [FetchResult.Decoded], short-circuiting
 * Landscapist 2.9.x's progressive decoder (which otherwise claims all non-animated payloads before
 * invoking [ImageDecoder]) while forwarding raster responses unchanged.
 */
internal class SvgImageFetcher(
    private val delegate: ImageFetcher,
    private val svgDecoder: SvgImageDecoder = SvgImageDecoder(),
    private val config: LandscapistConfig = LandscapistConfig(),
) : ImageFetcher {

    override fun canHandle(model: Any?): Boolean = delegate.canHandle(model)

    override suspend fun fetch(request: ImageRequest): FetchResult {
        val result = delegate.fetch(request)
        if (result !is FetchResult.Success || !isSvg(result.data, result.mimeType)) {
            return result
        }
        return when (
            val decoded = svgDecoder.decodeSvg(
                data = result.data,
                targetWidth = request.targetWidth,
                targetHeight = request.targetHeight,
                config = config,
            )
        ) {
            is DecodeResult.Success -> FetchResult.Decoded(
                image = decoded.bitmap,
                width = decoded.width,
                height = decoded.height,
                dataSource = result.dataSource,
            )
            is DecodeResult.Error -> FetchResult.Error(decoded.throwable)
        }
    }
}

/**
 * The disk cache differs by platform: Android needs a `Context` to find its cache directory, and
 * Landscapist's own default returns null there for exactly that reason, while iOS and desktop can
 * resolve one without help.
 */
@Composable
internal expect fun rememberLandscapist(httpClient: HttpClient): Landscapist
