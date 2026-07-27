package com.polymath.musicplayer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

object AppScope {
    private val job = SupervisorJob()
    val scope = CoroutineScope(job + Dispatchers.IO)

    fun cancel() {
        job.cancel()
    }
}
