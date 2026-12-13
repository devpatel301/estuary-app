package chat.estuary.ui.timeline

import chat.estuary.app.AppServices
import chat.estuary.core.StickerSource

// Matrix stickers of the user's own: a picked picture, or one from a message ("Save as sticker"),
// goes to their image pack (account data), like Extera Next does. Pictures are made at most
// STICKER_SIDE pixels on their longer side, as PNG (keeps transparency; animations become their
// first frame).

/** The longer side of an added sticker, in pixels. */
private const val STICKER_SIDE = 512

/** The longer side of an added custom emoji, in pixels (shown at text size). */
private const val EMOJI_SIDE = 128

/**
 * Adds the picture at [uri] to a pack, the user's own ([roomId] `null`) or a room's, as a custom
 * emoji or a sticker. Returns its shortcode.
 */
suspend fun addPackImageFromUri(app: AppServices, accountId: String, roomId: String?, uri: String, emoji: Boolean): String {
    val name = app.mediaTools.displayName(uri)?.substringBeforeLast('.') ?: if (emoji) "emoji" else "sticker"
    val picture = app.mediaTools.scaledPng(uri, if (emoji) EMOJI_SIDE else STICKER_SIDE)
    try {
        return app.core.get().matrixImagePackAdd(
            accountId,
            roomId,
            StickerSource.File(picture.path, "image/png", picture.width.toUInt(), picture.height.toUInt()),
            name,
            emoji,
            !emoji,
        )
    } finally {
        app.mediaTools.discard(picture.path)
    }
}

/** Adds the picture at [uri] (another app's, from the photo picker) as a sticker. Returns its shortcode. */
suspend fun addStickerFromUri(app: AppServices, accountId: String, uri: String): String {
    val name = app.mediaTools.displayName(uri)?.substringBeforeLast('.') ?: "sticker"
    return addSticker(app, accountId, uri, name)
}

/** Adds the picture at [path] (a message's photo or sticker, downloaded) as a sticker. Returns its shortcode. */
suspend fun addStickerFromFile(app: AppServices, accountId: String, path: String, name: String?): String =
    addSticker(app, accountId, path, name?.substringBeforeLast('.') ?: "sticker")

private suspend fun addSticker(app: AppServices, accountId: String, source: String, name: String): String {
    val picture = app.mediaTools.scaledPng(source, STICKER_SIDE)
    try {
        return app.core.get().matrixAddSticker(
            accountId,
            StickerSource.File(picture.path, "image/png", picture.width.toUInt(), picture.height.toUInt()),
            name,
        )
    } finally {
        app.mediaTools.discard(picture.path)
    }
}
