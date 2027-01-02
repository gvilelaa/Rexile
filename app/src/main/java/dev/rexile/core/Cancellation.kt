package dev.rexile.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** Whether the coroutine was told to stop, so this has to be thrown on. A timeout has the same type, but it's a failure like any other. */
internal val Throwable.stops: Boolean get() = this is CancellationException && this !is TimeoutCancellationException
