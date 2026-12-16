package com.hebi.quickcut.ui

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.hebi.quickcut.media.MediaReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// A strip and the selection list can enter composition together. Limit simultaneous decoders.
private val frameDispatcher = Dispatchers.IO.limitedParallelism(2)

@Composable
fun ClipThumbnail(uri: String, timeMs: Long, modifier: Modifier = Modifier, exact: Boolean = false) {
    val palette = LocalCutPalette.current
    val context = LocalContext.current
    val sampledTimeMs = if (exact) timeMs else timeMs / 2_000L * 2_000L
    var frame by remember(uri, sampledTimeMs, exact) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(uri, sampledTimeMs, exact) {
        val bitmap = withContext(frameDispatcher) {
            MediaReader.thumbnail(context.applicationContext, Uri.parse(uri), sampledTimeMs, exact)
        }
        frame = bitmap?.asImageBitmap()
    }
    Box(modifier = modifier.background(palette.panel), contentAlignment = Alignment.Center) {
        val image = frame
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().testTag("clip-thumbnail-frame"),
            )
        } else {
            Icon(CutIcons.Batch, contentDescription = null, tint = palette.mutedText)
        }
    }
}
