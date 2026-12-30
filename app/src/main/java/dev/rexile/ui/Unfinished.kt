package dev.rexile.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job

/**
 * What someone has unfinished in one window. Android can make an activity again at any moment, as some phones do when
 * they fold, so this belongs to the window and not to its activity. It's in memory only, and goes when the window closes.
 */
class Unfinished(parent: CoroutineScope) {
    /** Sends messages and files. What's under way must neither stop halfway nor start over. */
    internal val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
    internal val drafts = mutableStateMapOf<Pair<String, String>, ComposerDraft>()
    internal val snackbar = SnackbarHostState()
    internal var transfer by mutableStateOf<Pair<String, Float>?>(null)
    internal var transferJob: Job? = null

    /** Photos that wait for someone to choose their size. */
    internal var photoAsk by mutableStateOf<PhotoAsk?>(null)
}
