package dev.tvsopen.ui

import dev.tvsopen.ui.app.Tab

/** What a system Back press should do, given where the rider is. */
internal enum class BackAction { CLOSE_SCAN, GO_HOME, ASK_EXIT }

/**
 * The Back decision, kept out of the composable so it can be tested on the JVM.
 *
 * Back never exits on its own: from Home it only opens the exit dialog, and the
 * dialog consumes the next Back to dismiss itself. Rapid presses therefore
 * cycle Home and dialog and cannot stop the ride service by accident.
 */
internal object BackNavigation {
    fun decide(scanning: Boolean, tab: Tab): BackAction = when {
        scanning -> BackAction.CLOSE_SCAN
        tab != Tab.HOME -> BackAction.GO_HOME
        else -> BackAction.ASK_EXIT
    }
}
