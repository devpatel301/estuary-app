package chat.estuary.platform

import kotlinx.coroutines.CoroutineDispatcher

/**
 * For work that blocks a thread (files, loading native code): Dispatchers.IO on Android and the
 * desktop. (A browser has no blocking calls; there it will be Dispatchers.Default.)
 */
expect val ioDispatcher: CoroutineDispatcher
