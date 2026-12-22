package com.fieldcamera.app

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The JPEG and RAW backends share one rear camera. Wait for it to close before rebinding. */
internal class CameraAccess {
    private val camera = Mutex()

    suspend fun use(open: () -> Unit, close: suspend () -> Unit): Nothing = camera.withLock {
        try {
            open()
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { close() }
        }
    }
}
