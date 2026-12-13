package chat.estuary.ui.common

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import chat.estuary.app.LocalApp
import chat.estuary.core.CoreHolder

/**
 * Creates (or returns) a ViewModel scoped to the current navigation entry, built with access to
 * the [CoreHolder]. ViewModels stay thin: state lives in the Rust core.
 */
@Composable
inline fun <reified VM : ViewModel> coreViewModel(
    key: String? = null,
    crossinline create: (CoreHolder) -> VM,
): VM {
    val holder = LocalApp.current.core
    return viewModel(key = key) { create(holder) }
}
