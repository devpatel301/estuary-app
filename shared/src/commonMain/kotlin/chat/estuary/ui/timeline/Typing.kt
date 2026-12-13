package chat.estuary.ui.timeline

import androidx.compose.runtime.Composable
import chat.estuary.resources.*
import org.jetbrains.compose.resources.stringResource

/** "Alice is typing…", "Alice and Bob are typing…", "Several people are typing…". */
@Composable
fun typingText(names: List<String>, isDirect: Boolean): String = when {
    isDirect || names.isEmpty() -> stringResource(Res.string.typing_direct)
    names.size == 1 -> stringResource(Res.string.typing_one, names[0])
    names.size == 2 -> stringResource(Res.string.typing_two, names[0], names[1])
    else -> stringResource(Res.string.typing_many)
}
