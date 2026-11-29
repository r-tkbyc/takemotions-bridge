package com.takemotions.bridge.core

import java.net.InetAddress
import java.net.ServerSocket

object PortCheck {
    /**
     * Whether nothing is listening on 127.0.0.1:[port] right now — used before asking
     * the user for something one-shot (the captions consent), so it is not wasted on a
     * port the old single-feature bridge still holds.
     */
    fun isFree(port: Int): Boolean = try {
        ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).close()
        true
    } catch (_: Exception) {
        false
    }
}
