package com.tpn.displaylauncher

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An app's launcher icon for the overlay list. The bitmap is read off the main thread. Until it
 * arrives, or when the app has no icon, a plain rounded square of [placeholder] holds the space,
 * so the rows do not shift.
 */
@Composable
internal fun AppIcon(
    packageName: String,
    load: (String) -> Bitmap?,
    placeholder: Color,
    size: Dp = 40.dp,
) {
    val image by produceState<ImageBitmap?>(initialValue = null, packageName) {
        value = withContext(Dispatchers.IO) { load(packageName)?.asImageBitmap() }
    }
    val shape = RoundedCornerShape(8.dp)
    val loaded = image
    if (loaded != null) {
        Image(bitmap = loaded, contentDescription = null, modifier = Modifier.size(size).clip(shape))
    } else {
        Box(modifier = Modifier.size(size).background(placeholder, shape))
    }
}
