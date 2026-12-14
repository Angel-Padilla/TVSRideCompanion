package dev.tvsopen.protocol

/**
 * The one thing an outbound sender needs from the link: put a frame on it.
 *
 * `ScooterBleService` is the real implementation. Senders such as
 * `NavigationBridge` depend on this instead of the concrete BLE service, so
 * what they send can be recorded by a fake in a JVM test with no Bluetooth
 * stack and no Android `Context`.
 *
 * The contract is the transport's own: never throws, and `false` means the
 * frame was not written (no link, no characteristic, or a GATT failure).
 */
fun interface FrameWriter {
    suspend fun write(bytes: ByteArray): Boolean
}
