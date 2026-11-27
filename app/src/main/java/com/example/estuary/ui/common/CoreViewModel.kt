package com.example.estuary.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.estuary.EstuaryApplication
import com.example.estuary.core.CoreHolder

/**
 * Creates (or returns) a ViewModel scoped to the current navigation entry, built with access to
 * the [CoreHolder]. ViewModels stay thin: state lives in the Rust core.
 */
@Composable
inline fun <reified VM : ViewModel> coreViewModel(
    key: String? = null,
    crossinline create: (CoreHolder) -> VM,
): VM {
    val holder = (LocalContext.current.applicationContext as EstuaryApplication).core
    return viewModel(key = key) { create(holder) }
}
