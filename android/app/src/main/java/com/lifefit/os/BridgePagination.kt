package com.lifefit.os

internal data class BridgePage<T>(val items: List<T>, val nextToken: String?)

// Older Health Connect APK versions (Android 12/13) can signal the final page
// using a blank token instead of null. Both are terminal, never issued as requests.
// A repeated nonempty token still fails closed, protecting against infinite loops.
internal suspend fun <T> collectBridgePages(fetch: suspend (String?) -> BridgePage<T>): List<T> {
    val result = mutableListOf<T>()
    val visited = mutableSetOf<String>()
    var token: String? = null
    do {
        val page = fetch(token)
        result.addAll(page.items)
        token = page.nextToken?.takeUnless { it.isEmpty() }
        if (token != null && !visited.add(token)) error("Repeated Health Connect page")
    } while (token != null)
    return result
}
