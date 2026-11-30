package com.olyxit.mellow.ui.target

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import com.olyxit.mellow.PickedPhoto
import com.olyxit.mellow.photosAvailable
import com.olyxit.mellow.pickPhoto
import com.olyxit.mellow.shared.engine.AttachmentRules
import com.olyxit.mellow.shared.media.AddPhoto
import com.olyxit.mellow.shared.media.MediaLimits
import com.olyxit.mellow.shared.media.MediaLinks
import com.olyxit.mellow.shared.model.Attachment
import kotlinx.coroutines.launch
import com.olyxit.mellow.shared.model.AttachmentType
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.LinkRow
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowField
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.PrimaryButton
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.Well
import com.olyxit.mellow.ui.components.TwoPane
import com.olyxit.mellow.ui.components.wideMaxWidth
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

@Composable
fun TargetNotesScreen(targetId: String) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val uri = LocalUriHandler.current
    val evaluator = app.evaluator
    val target = evaluator.target(targetId) ?: return ProgressMissingTarget()
    val hasDetails = target.details.isNotBlank()

    SceneSheetScaffold(
        sceneFor(target, evaluator),
        miloTargetId = targetId,
        bottomBar = {
            PrimaryButton("Add a note, link or photo", onClick = { nav.push(Route.NoteEditor(targetId)) }, icon = MellowIcons.Plus)
            if (hasDetails) {
                LinkRow { TextLink("Edit notes", onClick = { nav.push(Route.NoteEditor(targetId)) }) }
            }
        }
    ) {
        SheetHeader(title = "Things to remember", kicker = progressKicker(target, evaluator, "notes"))

        if (!hasDetails && target.attachments.isEmpty()) {
            Text("Nothing here yet. Form cues, a link to a video, a photo of the machine settings: anything worth keeping.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        }
        val uploaded = target.attachments.filter(MediaLinks::isUploadedPhoto)
        val photos = target.attachments.filter { (it.type == AttachmentType.IMAGE || it.type == AttachmentType.GIF) && it !in uploaded }
        val videos = target.attachments.filter { it.type == AttachmentType.VIDEO }
        val links = target.attachments.filter { it.type == AttachmentType.LINK }
        // On a wide panel the notes read on the left and the photos and links sit beside them.
        val split = hasDetails && target.attachments.isNotEmpty()
        TwoPane(
            minWidth = if (split) 560.dp else Dp.Infinity,
            startWeight = 1.2f,
            endWeight = 0.8f,
            start = {
                if (hasDetails) {
                    Well(Modifier.wideMaxWidth(680.dp)) { NotesMarkdown(target.details) }
                }
            },
            end = {
                if (uploaded.isNotEmpty()) {
                    SectionLabel("Photos")
                    NotePhotoGrid(uploaded)
                }
                listOf((if (uploaded.isEmpty()) "Photos" else "Photo links") to photos, "Videos" to videos, "Links" to links).forEach { (label, items) ->
                    if (items.isNotEmpty()) {
                        SectionLabel(label)
                        Column {
                            items.forEach { a ->
                                NotesAttachmentRow(a, onClick = { runCatching { uri.openUri(a.url) } })
                            }
                        }
                    }
                }
            }
        )
    }
}

@Composable
fun NoteEditorScreen(targetId: String) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val evaluator = app.evaluator
    val target = evaluator.target(targetId) ?: return ProgressMissingTarget()

    var details by remember(targetId) { mutableStateOf(target.details) }
    val attachments = remember(targetId) { mutableStateListOf<Attachment>().apply { addAll(target.attachments) } }
    var url by remember(targetId) { mutableStateOf("") }
    var caption by remember(targetId) { mutableStateOf("") }
    var isPhoto by remember(targetId) { mutableStateOf(false) }
    var armedRemoval by remember(targetId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var picking by remember(targetId) { mutableStateOf(false) }
    var photoNote by remember(targetId) { mutableStateOf<String?>(null) }
    // Photos picked on this visit. Until Save they are on no task, so leaving without saving drops them.
    val pickedHere = remember(targetId) { mutableStateListOf<Attachment>() }
    var saved by remember(targetId) { mutableStateOf(false) }
    val full = attachments.size >= AttachmentRules.MAX_PER_ROW
    val signedIn = app.account?.isGuest == false

    DisposableEffect(targetId) {
        onDispose {
            val dropped = if (saved) emptyList() else pickedHere.toList()
            if (dropped.isNotEmpty()) app.scope.launch { dropped.forEach { app.media.remove(it) } }
        }
    }

    fun addPhoto() {
        if (picking || full) return
        picking = true
        photoNote = null
        scope.launch {
            try {
                when (val picked = pickPhoto()) {
                    PickedPhoto.Cancelled -> {}
                    is PickedPhoto.Failed -> photoNote = picked.message
                    is PickedPhoto.Picked -> when (val added = app.media.add(picked.jpeg, caption, app.store.targets(), app.store.logs())) {
                        is AddPhoto.Added -> {
                            attachments += added.attachment
                            pickedHere += added.attachment
                            caption = ""
                        }
                        AddPhoto.SignInNeeded -> photoNote = "Sign in to add photos."
                        AddPhoto.NotAPhoto -> photoNote = "That photo could not be read."
                        AddPhoto.TooLarge -> photoNote = "That photo is too large, even after making it smaller."
                        is AddPhoto.StorageFull -> photoNote =
                            "Your photo storage is full (${MediaLimits.QUOTA_BYTES / (1024 * 1024)} MB). Remove a photo to add another."
                    }
                }
            } finally {
                picking = false
            }
        }
    }

    fun pending(): Attachment? {
        if (full) return null
        val clean = notesCleanUrl(url) ?: return null
        return Attachment(
            id = LogIds.random(),
            type = if (isPhoto) AttachmentType.IMAGE else AttachmentType.LINK,
            url = clean,
            caption = caption.trim()
        )
    }

    fun addPending() {
        val a = pending() ?: return
        attachments += a
        url = ""
        caption = ""
        isPhoto = false
    }

    SceneSheetScaffold(
        sceneFor(target, evaluator),
        miloTargetId = targetId,
        // Pulling the sheet down would throw away what has been typed.
        dismissible = false,
        bottomBar = {
            PrimaryButton("Save", onClick = {
                val all = attachments.toList() + listOfNotNull(pending())
                app.saveTarget(target.copy(details = details.trimEnd(), attachments = all))
                saved = true
                // Photos taken off the task leave storage too (ones picked and removed on this visit already did).
                val kept = all.map { it.id }.toSet()
                val removed = target.attachments.filter { it.id !in kept && MediaLinks.isUploadedPhoto(it) }
                if (removed.isNotEmpty()) app.scope.launch { removed.forEach { app.media.remove(it) } }
                nav.pop()
            })
        }
    ) {
        SheetHeader(title = "Notes", kicker = progressKicker(target, evaluator))
        // On a wide panel the note is written on the left and links are added on the right.
        TwoPane(
            start = {
                MellowField(
                    value = details,
                    onValueChange = { details = it },
                    placeholder = "Cues, reminders, anything worth keeping",
                    singleLine = false,
                    minLines = 6,
                    textStyle = MellowTheme.type.bodyLarge
                )
                Text(
                    "Use # for a heading, - for a list and **two stars** for bold.",
                    style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)
                )
            },
            end = {
                SectionLabel("Add a link")
                MellowField(
                    value = url,
                    onValueChange = { url = it },
                    placeholder = if (isPhoto) "Paste a link to a photo" else "Paste a link",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
                MellowField(value = caption, onValueChange = { caption = it }, placeholder = "What it is (optional)")
                ChoiceChip("The link is a photo", selected = isPhoto, onClick = { isPhoto = !isPhoto })
                val canAdd = !full && notesCleanUrl(url) != null
                SmallPillButton(
                    "Add link",
                    onClick = { addPending() },
                    icon = MellowIcons.Plus,
                    modifier = Modifier.alpha(if (canAdd) 1f else 0.45f)
                )

                if (photosAvailable()) {
                    SectionLabel("Add a photo")
                    if (signedIn) {
                        SmallPillButton(
                            if (picking) "Opening photos" else "Add a photo",
                            onClick = { addPhoto() },
                            icon = MellowIcons.Photo,
                            modifier = Modifier.alpha(if (picking || full) 0.45f else 1f)
                        )
                    }
                    Text(
                        photoNote ?: when {
                            !signedIn -> "Sign in to add photos. A link to a photo works without signing in."
                            full -> "A task can keep at most ${AttachmentRules.MAX_PER_ROW} links and photos."
                            else -> "Photos are made smaller, kept with your account and shown only to you."
                        },
                        style = MellowTheme.type.bodySmall.copy(color = if (photoNote != null) MellowColors.AmberText else MellowColors.Muted)
                    )
                }

                if (attachments.isNotEmpty()) {
                    SectionLabel("Saved with this task")
                    Column {
                        attachments.toList().forEach { a ->
                            val armed = armedRemoval == a.id
                            ListRow(
                                title = notesTitle(a),
                                subtitle = if (armed) "Tap remove again to take it off" else notesSubtitle(a).ifBlank { null },
                                leading = if (MediaLinks.isUploadedPhoto(a)) ({ NotePhotoThumb(a.copy(caption = ""), size = 44.dp) }) else null,
                                trailing = {
                                    if (armed) {
                                        TextLink("Remove", onClick = {
                                            attachments.removeAll { it.id == a.id }
                                            // Picked on this visit and never saved: nothing else refers to it.
                                            if (pickedHere.removeAll { it.id == a.id }) app.scope.launch { app.media.remove(a) }
                                            armedRemoval = null
                                        }, color = MellowColors.AmberText)
                                    } else {
                                        CircleAction(
                                            icon = MellowIcons.Trash,
                                            style = CircleStyle.Plain,
                                            contentDescription = "Remove",
                                            onClick = { armedRemoval = a.id }
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun NotesAttachmentRow(a: Attachment, onClick: () -> Unit) {
    ListRow(
        title = notesTitle(a),
        subtitle = notesSubtitle(a).ifBlank { null },
        onClick = onClick,
        trailing = {
            CircleAction(
                icon = if (a.type == AttachmentType.LINK) MellowIcons.Link else MellowIcons.Photo,
                style = CircleStyle.Plain,
                contentDescription = "Open"
            )
        }
    )
}

private fun notesHost(url: String): String =
    url.substringAfter("://", url).substringBefore('/').substringBefore('?').removePrefix("www.")

private fun notesTitle(a: Attachment): String =
    a.caption.ifBlank { if (MediaLinks.isUploadedPhoto(a)) "Photo" else notesHost(a.url).ifBlank { a.url } }

private fun notesSubtitle(a: Attachment): String {
    val kind = when (a.type) {
        AttachmentType.IMAGE -> "Photo"
        AttachmentType.GIF -> "GIF"
        AttachmentType.VIDEO -> "Video"
        AttachmentType.LINK -> null
    }
    if (MediaLinks.isUploadedPhoto(a)) return if (a.caption.isBlank()) "" else "Photo"
    return listOfNotNull(kind, notesHost(a.url).ifBlank { null }).joinToString(" · ")
}

/** Trims the pasted text and adds https:// when there is no scheme. Null when it cannot be a link. */
private fun notesCleanUrl(raw: String): String? {
    val t = raw.trim()
    if (t.isEmpty() || t.any { it.isWhitespace() }) return null
    val withScheme = if ("://" in t) t else "https://$t"
    val host = notesHost(withScheme)
    // Only web links are kept: the same rule the validator and the sync server apply.
    return if (('.' in host || host.startsWith("localhost")) && AttachmentRules.isWebLink(withScheme)) withScheme else null
}
