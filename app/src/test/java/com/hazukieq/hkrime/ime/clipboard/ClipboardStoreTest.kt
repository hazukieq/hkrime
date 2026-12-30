package com.hazukieq.hkrime.ime.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClipboardStoreTest {

    @Test
    fun recordsDeduplicatesPinsAndRespectsUnpinnedCap() {
        val store = ClipboardStore(storageFile = null, maxUnpinned = 3)
        assertTrue(store.record("hello", now = 100L))
        assertTrue(store.record("world", now = 200L))
        assertFalse(store.record("   ", now = 250L))
        assertEquals(listOf("world", "hello"), store.entries().map { it.text })

        // Re-copying promotes to top without duplicating
        assertTrue(store.record("hello", now = 300L))
        assertEquals(listOf("hello", "world"), store.entries().map { it.text })

        // Pin "world" -> stays at top even when newer unpinned entries arrive
        val worldId = store.entries().first { it.text == "world" }.id
        assertTrue(store.togglePin(worldId))
        assertEquals(listOf("world", "hello"), store.entries().map { it.text })

        // Add 3 more unpinned entries -> cap of 3 unpinned evicts oldest unpinned ("hello"), keeps pinned "world"
        store.record("a", now = 400L)
        store.record("b", now = 500L)
        store.record("c", now = 600L)
        assertEquals(listOf("world", "c", "b", "a"), store.entries().map { it.text })

        // Clear unpinned keeps pinned entries intact
        assertTrue(store.clearUnpinned())
        assertEquals(listOf("world"), store.entries().map { it.text })
        assertFalse(store.hasUnpinned())
    }

    @Test
    fun persistsAndReloadsFromJsonFile() {
        val tmp = File.createTempFile("clip_store_test", ".json")
        try {
            tmp.delete()
            val s1 = ClipboardStore(storageFile = tmp, maxUnpinned = 10)
            s1.record("first", now = 10L)
            s1.record("second", now = 20L)
            val firstId = s1.entries().first { it.text == "first" }.id
            s1.togglePin(firstId)

            val s2 = ClipboardStore(storageFile = tmp, maxUnpinned = 10)
            val loaded = s2.entries()
            assertEquals(listOf("first", "second"), loaded.map { it.text })
            assertTrue(loaded[0].pinned)
            assertFalse(loaded[1].pinned)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun stressGiantPayloadsPreviewAndPersistenceWithinBudget() {
        // 1) Simulate a 200KB copied log/JSON entry + emoji surrogate boundary at char 239..240
        val prefix239 = "a".repeat(239)
        val giantWithEmoji = "   \n$prefix239\uD83D\uDE00" + "x".repeat(200_000)

        val preview = ClipboardPanelController.buildCardPreview(giantWithEmoji)
        assertTrue("preview must be bounded <= 241 chars", preview.length <= ClipboardPanelController.MAX_PREVIEW_CHARS + 1)
        assertTrue("preview must end with ellipsis", preview.endsWith("…"))
        assertFalse(
            "preview must never split UTF-16 surrogate pair",
            Character.isHighSurrogate(preview[preview.length - 2]),
        )

        val singleLine = ClipboardPanelController.buildCardPreview("line1\nline2\r\n" + "z".repeat(50_000), collapseNewlines = true)
        assertFalse(singleLine.contains('\n'))
        assertFalse(singleLine.contains('\r'))
        assertTrue(singleLine.length <= ClipboardPanelController.MAX_PREVIEW_CHARS + 1)

        // 2) Rapid fling-scroll stress: 2,000 consecutive preview binds on 200KB payload must stay < 50ms total
        val t0 = System.nanoTime()
        var acc = 0
        for (i in 0 until 2_000) {
            acc += ClipboardPanelController.buildCardPreview(giantWithEmoji).length
        }
        val bindElapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        assertTrue("acc=$acc", acc > 0)
        assertTrue(
            "2000 giant-card preview binds took ${bindElapsedMs}ms (budget 50ms)",
            bindElapsedMs < 50.0,
        )

        // 3) Full store stress: 80 entries including 150KB entry + escaped chars, verify eviction & lossless round-trip
        val tmp = File.createTempFile("clip_stress_test", ".tsv")
        try {
            tmp.delete()
            val store = ClipboardStore(storageFile = tmp, maxUnpinned = 60, asyncSave = false)
            val hugePayload = "HEAD\tLINE\n" + "漢語客語日本語0123456789".repeat(10_000)
            assertTrue(store.record(hugePayload, now = 1000L))
            val hugeId = store.entries().first().id
            assertTrue(store.togglePin(hugeId))

            for (i in 1..80) {
                assertTrue(store.record("entry-$i\twith\\slash\nnewline", now = 1000L + i))
            }
            val entries = store.entries()
            // 1 pinned + 60 unpinned cap = 61 entries
            assertEquals(61, entries.size)
            assertEquals(hugePayload, entries[0].text)
            assertTrue(entries[0].pinned)

            // Reload from disk and verify exact lossless recovery of the 150KB entry
            val tReload = System.nanoTime()
            val reloaded = ClipboardStore(storageFile = tmp, maxUnpinned = 60, asyncSave = false)
            val reloadMs = (System.nanoTime() - tReload) / 1_000_000.0
            assertEquals(61, reloaded.entries().size)
            assertEquals(hugePayload, reloaded.entries()[0].text)
            assertTrue("reload of 61 entries incl. 150KB payload took ${reloadMs}ms (budget 300ms)", reloadMs < 300.0)
        } finally {
            tmp.delete()
        }
    }
}
