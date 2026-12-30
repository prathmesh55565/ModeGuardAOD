package com.modeguard.aod.core

import android.content.Context

/** Backwards-compatible delegate forwarding to PocketGuard. */
object ProximityGuard {
    fun isCoveredAsync(context: Context, onResult: (Boolean) -> Unit) =
        PocketGuard.isCoveredAsync(context, onResult = onResult)
}
