package io.github.eliotcougar.ambletwin

import android.content.SharedPreferences

/** Unlike KTX edit(commit = true), this requires a failure handler for critical playback state. */
internal inline fun SharedPreferences.Editor.commitOrElse(onFailure: () -> Unit) {
    if (!commit()) onFailure()
}
