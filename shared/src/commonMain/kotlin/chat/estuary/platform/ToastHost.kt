package chat.estuary.platform

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Toasts where the system has none (the desktop, the web): one at a time, each for a moment,
 * drawn by [ToastHost].
 */
class ToastQueue {
    /** A button on a toast: pressing it dismisses the toast and does [run]. */
    class Action(val label: String, val run: () -> Unit)

    /** A toast; [id] tells two toasts with the same text apart. */
    data class Toast(val id: Long, val text: String, val long: Boolean, val actions: List<Action> = emptyList())

    private val queue = MutableStateFlow<List<Toast>>(emptyList())
    private var nextId = 0L

    /** The toasts to show, the current one first. */
    val toasts: StateFlow<List<Toast>> = queue.asStateFlow()

    fun show(text: String, long: Boolean, actions: List<Action> = emptyList()) {
        queue.update { it + Toast(nextId++, text, long, actions) }
    }

    fun dismiss(toast: Toast) {
        queue.update { it - toast }
    }
}

/**
 * Draws [queue]'s toasts over [content], near the bottom of the window. Each goes by itself after
 * a moment (longer with buttons), not while the pointer is over it.
 */
@Composable
fun ToastHost(queue: ToastQueue, content: @Composable BoxScope.() -> Unit) {
    val toasts by queue.toasts.collectAsState()
    val current = toasts.firstOrNull()
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Box(Modifier.fillMaxSize()) {
        content()
        AnimatedVisibility(
            visible = current != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp, start = 24.dp, end = 24.dp),
        ) {
            val toast = current ?: return@AnimatedVisibility
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 6.dp,
                modifier = Modifier.widthIn(max = 560.dp).hoverable(hover),
            ) {
                if (toast.actions.isEmpty()) {
                    Text(toast.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)) {
                        Text(
                            toast.text,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp),
                        )
                        toast.actions.forEach { action ->
                            TextButton(
                                onClick = {
                                    queue.dismiss(toast)
                                    action.run()
                                },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inversePrimary),
                            ) { Text(action.label) }
                        }
                    }
                }
            }
        }
    }
    if (current != null && !hovered) {
        LaunchedEffect(current.id) {
            // Android's toast lengths; a few seconds more to reach a button.
            delay(
                when {
                    current.actions.isNotEmpty() -> 6000
                    current.long -> 3500
                    else -> 2000
                },
            )
            queue.dismiss(current)
        }
    }
}
