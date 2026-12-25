package com.pocketagent.core.agent

import com.pocketagent.data.db.UserMemoryEntity

/**
 * Pure JVM relevance scorer and near-duplicate detector for long-term user memories
 * so SystemPrompt stays compact and cache-friendly even as memories grow.
 */
object MemoryRetriever {

    fun selectRelevant(
        memories: List<UserMemoryEntity>,
        query: String,
        maxCount: Int = 12
    ): List<UserMemoryEntity> {
        if (memories.size <= maxCount) return memories
        val pinned = memories
            .filter { it.category == "preference" || it.category == "folder_rule" }
            .sortedByDescending { it.updatedAt }
            .take(4)
        val pinnedIds = pinned.map { it.id }.toSet()
        val queryTokens = extractTokens(query)
        val remaining = memories
            .filterNot { it.id in pinnedIds }
            .sortedWith(
                compareByDescending<UserMemoryEntity> { score(it, queryTokens) }
                    .thenByDescending { it.updatedAt }
            )
            .take((maxCount - pinned.size).coerceAtLeast(0))
        return pinned + remaining
    }

    fun isNearDuplicate(a: String, b: String): Boolean {
        val na = normalize(a)
        val nb = normalize(b)
        if (na == nb) return true
        if (na.isEmpty() || nb.isEmpty()) return false
        val ta = extractTokens(na)
        val tb = extractTokens(nb)
        if (ta.isEmpty() || tb.isEmpty()) return false
        val inter = ta.intersect(tb).size
        val union = ta.union(tb).size
        return union > 0 && (inter.toDouble() / union.toDouble()) >= 0.80
    }

    fun score(memory: UserMemoryEntity, queryTokens: Set<String>): Double {
        if (queryTokens.isEmpty()) return 0.0
        val memTokens = extractTokens("${memory.category} ${memory.content}")
        val overlap = memTokens.intersect(queryTokens).size
        return overlap.toDouble()
    }

    private fun normalize(raw: String): String =
        raw.lowercase().replace(Regex("[\\s，。！？、；：“”‘’.,!?;:'\"()（）\\[\\]]+"), "")

    internal fun extractTokens(raw: String): Set<String> {
        val out = mutableSetOf<String>()
        val lower = raw.lowercase()
        Regex("[a-z0-9_./-]{2,}").findAll(lower).forEach { out += it.value }
        val cjk = lower.filter { it.code in 0x4E00..0x9FFF }
        if (cjk.length == 1) {
            out += cjk
        } else {
            for (i in 0 until cjk.length - 1) {
                out += cjk.substring(i, i + 2)
            }
        }
        return out
    }
}
