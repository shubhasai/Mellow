package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Attachment

/**
 * What a list of attachments must satisfy, on a task or a log. Shared by [TargetValidator], the
 * note editor and the sync server, so a link that one of them accepts is accepted by all.
 */
object AttachmentRules {
    const val MAX_PER_ROW = 20
    const val MAX_URL_LENGTH = 2048
    const val MAX_CAPTION_LENGTH = 200

    /** Only web links: anything else (file:, javascript:, an app scheme) is never opened. */
    fun isWebLink(url: String): Boolean =
        (url.startsWith("https://") || url.startsWith("http://")) && url.length <= MAX_URL_LENGTH && url.none { it.isWhitespace() }

    /** The first problem in [attachments] in plain words, or null when they are all fine. */
    fun problemWith(attachments: List<Attachment>): String? = when {
        attachments.size > MAX_PER_ROW -> "A task can keep at most $MAX_PER_ROW links and photos."
        attachments.any { !isWebLink(it.url) } -> "Attachments must be web links."
        attachments.any { it.caption.length > MAX_CAPTION_LENGTH } -> "A caption can be at most $MAX_CAPTION_LENGTH characters."
        attachments.any { it.bytes < 0 } -> "A photo's size cannot be negative."
        else -> null
    }
}
