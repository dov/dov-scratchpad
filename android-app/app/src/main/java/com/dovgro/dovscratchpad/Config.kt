package com.dovgro.dovscratchpad

object Config {
    /** Default server; can be overridden in the app's settings. */
    const val DEFAULT_SERVER = "https://dovgro.duckdns.org/scratchpad"

    /** Mirrors the server's limit (SP_MAX_MB). */
    const val MAX_FILE_BYTES = 100L * 1024 * 1024
}
