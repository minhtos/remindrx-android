package com.minhtos.remindrx.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.minhtos.remindrx.ui.theme.Tokens
import java.io.File

/** The panorama at a fixed height, as wide as its aspect ratio needs, scrolling sideways when it is longer than the screen. */
@Composable
fun PanoramaStrip(bitmap: Bitmap, height: androidx.compose.ui.unit.Dp) {
    val scroll = rememberScrollState()
    // Follow the leading edge while it grows.
    LaunchedEffect(bitmap) { scroll.scrollTo(scroll.maxValue) }
    Box(modifier = Modifier.fillMaxWidth().horizontalScroll(scroll)) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "The label unrolled so far",
            contentScale = ContentScale.FillHeight,
            modifier = Modifier.height(height).aspectRatio(bitmap.width.toFloat() / bitmap.height),
        )
    }
}

/** Confirm-screen viewer for the flattened label the text was read from. */
@Composable
fun LabelScanViewer(path: String, onDismiss: () -> Unit) {
    val bitmap = remember(path) { BitmapFactory.decodeFile(File(path).path) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("The label scan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                Text("This is the flattened image the text was read from. Scroll sideways to see all of it.", style = MaterialTheme.typography.bodyMedium)
                if (bitmap != null) PanoramaStrip(bitmap, Tokens.PanoramaViewerHeight) else Text("The image is no longer available.", style = MaterialTheme.typography.bodyLarge)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = Tokens.MinTouchTarget)) { Text("Close") } },
    )
}
