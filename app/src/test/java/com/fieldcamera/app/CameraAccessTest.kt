package com.fieldcamera.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Test

class CameraAccessTest {
    @Test
    fun cancelledSessionClosesBeforeTheNextCameraOpens() = runBlocking {
        val access = CameraAccess()
        val firstOpened = CompletableDeferred<Unit>()
        val closing = CompletableDeferred<Unit>()
        val deviceClosed = CompletableDeferred<Unit>()
        val secondOpened = CompletableDeferred<Unit>()
        val first = launch {
            access.use(open = { firstOpened.complete(Unit) }, close = {
                closing.complete(Unit)
                deviceClosed.await()
            })
        }
        try {
            withTimeout(5_000) {
                firstOpened.await()
                val second = launch(start = CoroutineStart.UNDISPATCHED) {
                    access.use(open = { secondOpened.complete(Unit) }, close = {})
                }
                first.cancel()
                closing.await()
                assertFalse(secondOpened.isCompleted)
                deviceClosed.complete(Unit)
                secondOpened.await()
                second.cancelAndJoin()
            }
        } finally {
            deviceClosed.complete(Unit)
            first.cancelAndJoin()
        }
    }
}
