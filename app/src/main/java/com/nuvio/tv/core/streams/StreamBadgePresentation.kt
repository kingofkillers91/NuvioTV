package com.nuvio.tv.core.streams

import android.content.Context
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StreamBadgePresentation @Inject constructor(
    private val dataStore: StreamBadgeSettingsDataStore,
    /** Null in unit tests; on device it supplies the capability probe for the Plays here badge. */
    @ApplicationContext private val context: Context? = null
) {
    private val badgeFilterCache = AtomicReference<Pair<StreamBadgeRules, List<CompiledStreamBadgeFilter>>?>()

    private val lastRulesFilters = AtomicReference<Pair<StreamBadgeRules, List<CompiledStreamBadgeFilter>>?>()

    private val badgeInstancePool = AtomicReference<HashMap<String, StreamBadge>>(HashMap(64))

    suspend fun apply(groups: List<AddonStreams>): List<AddonStreams> {
        return withContext(Dispatchers.Default) {
            apply(groups, dataStore.settings.first().rules)
        }
    }

    suspend fun hasActiveFilters(): Boolean =
        withContext(Dispatchers.Default) {
            getBadgeFilters(dataStore.settings.first().rules).isNotEmpty()
        }

    /** True when either imported filters or the device compatibility badge has work to do. */
    fun hasBadgeWork(): Boolean = context != null

    fun apply(groups: List<AddonStreams>, rules: StreamBadgeRules): List<AddonStreams> {
        val filters = getBadgeFilters(rules)
        val capabilities = context?.let { AndroidDeviceCapabilities.capture(it) }
        if (filters.isEmpty() && capabilities == null) return groups
        val pool = badgeInstancePool.get()
        return groups.map { group ->
            group.copy(
                streams = group.streams.map { stream ->
                    val matchedBadges = if (filters.isEmpty()) emptyList()
                        else StreamBadgeMatcher.matchedBadgesPooled(stream, filters, pool)
                    val playsHere = if (capabilities != null && isFullyCompatible(factsFor(stream), capabilities))
                        listOf(playsHereBadge()) else emptyList()
                    val allBadges = playsHere + matchedBadges
                    if (allBadges.isEmpty()) {
                        stream
                    } else {
                        stream.copy(badges = mergeBadges(stream.badges, allBadges, pool))
                    }
                }
            )
        }
    }

    /** The release-name facts a row proves compatibility from; filename first, then title and name. */
    private fun factsFor(stream: Stream): StreamRankingFacts = StreamRankingFacts.parse(
        listOfNotNull(stream.behaviorHints?.filename, stream.title, stream.name)
            .joinToString(" ").ifEmpty { stream.description.orEmpty() })

    private fun getBadgeFilters(rules: StreamBadgeRules): List<CompiledStreamBadgeFilter> {
        // The settings flow hands out one rules instance per change, so the same
        // instance arrives for every batch: skip normalizing and deep-comparing it.
        lastRulesFilters.get()?.let { (source, compiled) ->
            if (source === rules) return compiled
        }
        val normalized = rules.normalized()
        val cached = badgeFilterCache.get()
        if (cached?.first == normalized) {
            lastRulesFilters.set(rules to cached.second)
            return cached.second
        }
        val compiled = StreamBadgeMatcher.compile(normalized)
        // Rebuild the badge instance pool from compiled filters so all
        // matching operations reuse these canonical instances.
        val newPool = HashMap<String, StreamBadge>(compiled.size * 2)
        compiled.forEach { filter ->
            val key = filter.badge.dedupeKey()
            newPool.putIfAbsent(key, filter.badge)
        }
        badgeInstancePool.set(newPool)
        badgeFilterCache.set(normalized to compiled)
        lastRulesFilters.set(rules to compiled)
        return compiled
    }

    private fun mergeBadges(
        existing: List<StreamBadge>,
        matched: List<StreamBadge>,
        pool: HashMap<String, StreamBadge>
    ): List<StreamBadge> {
        // Fast path: no existing badges, just return matched (already pooled).
        if (existing.isEmpty()) return matched

        val capacity = existing.size + matched.size
        val merged = LinkedHashMap<String, StreamBadge>(capacity)
        existing.forEach { badge ->
            val key = badge.dedupeKey()
            if (key !in merged) merged[key] = pool.getOrPut(key) { badge }
        }
        matched.forEach { badge ->
            val key = badge.dedupeKey()
            if (key !in merged) merged[key] = badge // already pooled
        }
        return merged.values.toList()
    }
}
