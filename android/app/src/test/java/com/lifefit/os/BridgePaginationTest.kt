package com.lifefit.os

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BridgePaginationTest {
    @Test fun nullAndEmptyTokenAreBothTerminal() = runBlocking {
        for (end in listOf(null, "")) {
            var calls = 0
            val records = collectBridgePages { token ->
                calls++
                assertNull(token)
                BridgePage(listOf("first", "final"), end)
            }
            assertEquals(1, calls)
            assertEquals(listOf("first", "final"), records)
        }
    }

    @Test fun emptyRecordSetReturnsEmptyNotFailure() = runBlocking {
        var calls = 0
        val records = collectBridgePages<String> { token ->
            calls++
            assertNull(token)
            BridgePage(emptyList(), "")
        }
        assertEquals(1, calls)
        assertTrue(records.isEmpty())
    }

    @Test fun retainsAllPagesAndDoesNotSendEmptyToken() = runBlocking {
        val requested = mutableListOf<String?>()
        val records = collectBridgePages { token ->
            requested.add(token)
            when(token) {
                null -> BridgePage(listOf(1, 2), "continuation")
                "continuation" -> BridgePage(listOf(3), "")
                else -> error("Unexpected token")
            }
        }
        assertEquals(listOf(null, "continuation"), requested)
        assertEquals(listOf(1, 2, 3), records)
    }

    @Test fun repeatedNonemptyTokenFailsClosed() = runBlocking {
        var calls=0
        try {
            collectBridgePages { _:String? -> calls++; BridgePage(listOf("record"), "same") }
            fail("Expected repeated-token guard")
        } catch (e: IllegalStateException) {
            assertEquals("Repeated Health Connect page", e.message)
            assertEquals(2, calls)
        }
    }
}
