package dev.tvsopen.ui.app

/**
 * An operation waiting on a runtime-permission answer.
 *
 * Stored as data (not a lambda) so it survives activity recreation: a
 * recreation while the system permission dialog is up used to drop the
 * pending operation silently.
 *
 * There is no "send a service action" case. Service actions are only sent
 * while a link is live (see [AppViewModel]), and a live link means Bluetooth
 * is already granted, so none of them can be waiting on a permission.
 */
internal sealed interface PendingOp {
    data object ConnectRemembered : PendingOp
    data class Connect(val address: String, val modelName: String) : PendingOp
    data object OpenScanner : PendingOp

    /** Encoding for `onSaveInstanceState`; pure so it is testable on the JVM. */
    companion object Codec {
        fun encode(op: PendingOp): String = when (op) {
            ConnectRemembered -> "remembered"
            OpenScanner -> "scanner"
            is Connect -> "connect:" + op.address + "|" + op.modelName
        }

        /** Null for anything unrecognised, including a pre-refactor `send:` entry. */
        fun decode(s: String): PendingOp? = when {
            s == "remembered" -> ConnectRemembered
            s == "scanner" -> OpenScanner
            s.startsWith("connect:") -> s.removePrefix("connect:")
                .split("|", limit = 2)
                .takeIf { it.size == 2 }
                ?.let { Connect(it[0], it[1]) }
            else -> null
        }
    }
}
