package com.fieldcamera.raw

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorPreviewSizeTest {
    @Test
    fun usesMeasuredPhotoPixelsInBothOrientations() {
        assertEquals(1280, editorPreviewEdge(960, 1280))
        assertEquals(1696, editorPreviewEdge(1280, 1696))
        assertEquals(1696, editorPreviewEdge(1696, 1280))
    }

    @Test
    fun adjustmentsSettleAtFullSizeAndDiscardSupersededRedraws() = runBlocking {
        val initial = Recipe()
        val mid = initial.copy(editingEv = 0.3f)
        val last = mid.copy(editingEv = 0.6f)
        val edits = flowOf(initial, mid, last)
        assertEquals(
            listOf(PreviewRequest(initial), PreviewRequest(mid, true), PreviewRequest(last, true), PreviewRequest(last)),
            editorRequests(edits, 1696).toList(),
        )
        assertEquals(listOf(initial, mid, last).map { PreviewRequest(it) }, editorRequests(edits, 960).toList())
        val compare = listOf(initial, initial.base(), initial, Recipe(Look.Warm))
        assertEquals(compare.map { PreviewRequest(it) }, editorRequests(flowOf(*compare.toTypedArray()), 1696).toList())
    }

    @Test
    fun waitsForLayoutAndBoundsMemoryOnLargeDisplays() {
        assertEquals(0, editorPreviewEdge(0, 1600))
        assertEquals(0, editorPreviewEdge(960, 0))
        assertEquals(960, editorPreviewEdge(500, 720))
        assertEquals(1728, editorPreviewEdge(3840, 2160))
    }
}
