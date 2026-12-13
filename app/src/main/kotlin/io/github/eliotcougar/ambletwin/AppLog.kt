package io.github.eliotcougar.ambletwin

import timber.log.Timber

// Keep the app's Logcat tag and levels without enabling logging for every library using Timber.
internal object AppLog : Timber.DebugTree() {
    const val TAG = "Ambletwin"

    override fun createStackElementTag(element: StackTraceElement) = TAG
}
