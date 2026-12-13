package chat.estuary.ui.common

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.TextLinkStyles

actual fun htmlToAnnotatedString(html: String, linkStyles: TextLinkStyles?, listener: LinkInteractionListener?): AnnotatedString =
    simpleHtmlToAnnotatedString(html, linkStyles, listener)
