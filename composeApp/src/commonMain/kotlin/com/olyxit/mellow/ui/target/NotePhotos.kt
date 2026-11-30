package com.olyxit.mellow.ui.target

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.olyxit.mellow.shared.model.Attachment
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.decodeToImageBitmap

private sealed interface PhotoLoad {
    data object Loading : PhotoLoad
    data object Missing : PhotoLoad
    class Ready(val image: ImageBitmap) : PhotoLoad
}

/**
 * The uploaded photo behind [attachment]: from this device when it is here, otherwise fetched
 * once. Tries again after each sync, so a photo another device is still sending appears when it lands.
 */
@OptIn(ExperimentalResourceApi::class)
@Composable
private fun rememberPhoto(attachment: Attachment): PhotoLoad {
    val app = LocalAppState.current
    var found by remember(attachment.url) { mutableStateOf<ImageBitmap?>(null) }
    val retryAt = if (found == null) app.revision else -1
    val load by produceState<PhotoLoad>(found?.let { PhotoLoad.Ready(it) } ?: PhotoLoad.Loading, attachment.url, retryAt) {
        found?.let {
            value = PhotoLoad.Ready(it)
            return@produceState
        }
        val image = runCatching {
            app.media.bytes(attachment.url)?.let { bytes -> withContext(Dispatchers.Default) { bytes.decodeToImageBitmap() } }
        }.getOrNull()
        found = image
        value = image?.let { PhotoLoad.Ready(it) } ?: PhotoLoad.Missing
    }
    return load
}

/** A square thumbnail of an uploaded photo. [note] sits under it ("Waiting to upload"). */
@Composable
fun NotePhotoThumb(attachment: Attachment, size: Dp = 96.dp, note: String? = null, onClick: (() -> Unit)? = null) {
    val load = rememberPhoto(attachment)
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.widthIn(max = size), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier
                .size(size)
                .clip(shape)
                .background(MellowColors.Muted.copy(alpha = 0.12f))
                .then(if (onClick != null && load is PhotoLoad.Ready) Modifier.clickable(role = Role.Image, onClick = onClick) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            when (load) {
                is PhotoLoad.Ready -> Image(
                    bitmap = load.image,
                    contentDescription = attachment.caption.ifBlank { "Photo" },
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                else -> Icon(MellowIcons.Photo, contentDescription = null, tint = MellowColors.Muted)
            }
        }
        val line = note ?: attachment.caption.ifBlank { null } ?: if (load is PhotoLoad.Missing) "Not here yet" else null
        if (line != null) {
            Text(line, style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Uploaded photos as a wrapping row of thumbnails; a tap opens one full screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotePhotoGrid(photos: List<Attachment>, modifier: Modifier = Modifier) {
    val app = LocalAppState.current
    var open by remember { mutableStateOf<Attachment?>(null) }
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        photos.forEach { a ->
            app.revision // the waiting note clears after the sync that sends it
            NotePhotoThumb(a, note = if (app.media.isWaitingToUpload(a)) "Waiting to upload" else null, onClick = { open = a })
        }
    }
    open?.let { NotePhotoViewer(it, onClose = { open = null }) }
}

/** One photo over the whole window; a tap anywhere closes it. */
@Composable
fun NotePhotoViewer(attachment: Attachment, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.92f)).clickable(onClickLabel = "Close", onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            when (val load = rememberPhoto(attachment)) {
                is PhotoLoad.Ready -> Image(
                    bitmap = load.image,
                    contentDescription = attachment.caption.ifBlank { "Photo" },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(12.dp)
                )
                else -> Icon(MellowIcons.Photo, contentDescription = null, tint = Color.White.copy(alpha = 0.6f))
            }
            if (attachment.caption.isNotBlank()) {
                Text(
                    attachment.caption,
                    style = MellowTheme.type.body.copy(color = Color.White, textAlign = TextAlign.Center),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp)
                )
            }
        }
    }
}
