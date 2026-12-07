package com.iproxy.app.ui.components

import androidx.compose.runtime.Composable
import com.iproxy.app.ui.edex.EdexBootScreen

/**
 * Cold start plays the silent boot log once per process.
 * A warm start (the process is still alive) does not replay it.
 */
internal object ColdOpenSplashGate {
    @Volatile
    var finished: Boolean = false
}

@Composable
internal fun ColdOpenSplash(onFinished: () -> Unit) {
    EdexBootScreen(onFinished = onFinished)
}
