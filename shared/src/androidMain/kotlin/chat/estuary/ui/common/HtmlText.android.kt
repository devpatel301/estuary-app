package chat.estuary.ui.common

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml

actual fun htmlToAnnotatedString(html: String, linkStyles: TextLinkStyles?, listener: LinkInteractionListener?): AnnotatedString =
    AnnotatedString.fromHtml(html, linkStyles = linkStyles, linkInteractionListener = listener)
