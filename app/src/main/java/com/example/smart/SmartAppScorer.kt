package com.example.smart

import com.example.data.db.AppLaunchEventEntity
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Contexto temporal local de una apertura (franja horaria 0..23 y laborable/fin de semana).
 */
data class LaunchTimeContext(
    val hourOfDay: Int,
    val isWeekend: Boolean
)

/**
 * Resultado inmutable cacheado para los tres widgets del Escritorio inteligente.
 */
data class SmartDesktopSnapshot(
    val enabled: Boolean = true,
    val hasComputed: Boolean = false,
    val recentPackages: List<String> = emptyList(),
    val mostUsed7DaysPackages: List<String> = emptyList(),
    val mostUsed30DaysPackages: List<String> = emptyList(),
    val suggestedNowPackages: List<String> = emptyList(),
    val hasEnoughSuggestionData: Boolean = false,
    val computedHour: Int = -1,
    val computedIsWeekend: Boolean = false,
    val revision: Long = -1L
)

/**
 * Motor determinista de puntuación y clasificación local para el Escritorio inteligente (v4b).
 *
 * Sin red, sin permisos adicionales y 100 % determinista para pruebas unitarias.
 */
object SmartAppScorer {

    const val RETENTION_DAYS: Long = 90L
    const val PERIOD_DAYS_7: Int = 7
    const val PERIOD_DAYS_30: Int = 30
    const val MS_PER_DAY: Long = 86_400_000L

    /** Vida media de decaimiento exponencial por recencia (14 días -> peso 0.5). */
    const val RECENCY_HALF_LIFE_DAYS: Double = 14.0
    private val DECAY_LAMBDA: Double = ln(2.0) / RECENCY_HALF_LIFE_DAYS

    /** Mínimo de aperturas en el historial total antes de sugerir. */
    const val MIN_TOTAL_HISTORY_LAUNCHES: Int = 3

    /** Mínimo de aperturas de una app dentro de la franja (±1 h) y tipo de día actual. */
    const val MIN_CONTEXT_LAUNCHES_PER_APP: Int = 2

    /** Número máximo de apps cacheadas (los widgets permiten configurar entre 4 y 8). */
    const val MAX_CACHED_APPS: Int = 8

    fun extractTimeContext(
        timestampMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): LaunchTimeContext {
        val zdt = Instant.ofEpochMilli(timestampMs).atZone(zoneId)
        val dow = zdt.dayOfWeek
        val isWeekend = dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY
        return LaunchTimeContext(
            hourOfDay = zdt.hour.coerceIn(0, 23),
            isWeekend = isWeekend
        )
    }

    /**
     * Distancia horaria circular entre dos horas del día (0..23), contemplando el salto 23 <-> 0.
     */
    fun circularHourDistance(hourA: Int, hourB: Int): Int {
        val a = ((hourA % 24) + 24) % 24
        val b = ((hourB % 24) + 24) % 24
        val raw = abs(a - b)
        return minOf(raw, 24 - raw)
    }

    fun retentionCutoffMillis(nowMillis: Long): Long =
        (nowMillis - RETENTION_DAYS * MS_PER_DAY).coerceAtLeast(0L)

    /**
     * Calcula de una sola pasada las listas de Recientes, Más usadas (7 y 30 días) y Sugeridas ahora.
     * Nunca inventa aplicaciones cuando no hay datos suficientes.
     */
    fun computeSnapshot(
        events: List<AppLaunchEventEntity>,
        excludedPackages: Set<String>,
        allowedPackages: Set<String>?,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        enabled: Boolean = true,
        revision: Long = 0L,
        maxItems: Int = MAX_CACHED_APPS
    ): SmartDesktopSnapshot {
        val nowCtx = extractTimeContext(nowMillis, zoneId)
        if (!enabled) {
            return SmartDesktopSnapshot(
                enabled = false,
                hasComputed = true,
                computedHour = nowCtx.hourOfDay,
                computedIsWeekend = nowCtx.isWeekend,
                revision = revision
            )
        }

        val limit = maxItems.coerceIn(1, MAX_CACHED_APPS)
        val minRetentionTs = retentionCutoffMillis(nowMillis)
        val maxAllowedTs = nowMillis + 60_000L

        val validEvents = events.asSequence()
            .filter { ev ->
                ev.packageName.isNotBlank() &&
                    ev.packageName !in excludedPackages &&
                    (allowedPackages == null || ev.packageName in allowedPackages) &&
                    ev.timestampMs >= minRetentionTs &&
                    ev.timestampMs <= maxAllowedTs
            }
            .sortedByDescending { it.timestampMs }
            .toList()

        if (validEvents.isEmpty()) {
            return SmartDesktopSnapshot(
                enabled = true,
                hasComputed = true,
                recentPackages = emptyList(),
                mostUsed7DaysPackages = emptyList(),
                mostUsed30DaysPackages = emptyList(),
                suggestedNowPackages = emptyList(),
                hasEnoughSuggestionData = false,
                computedHour = nowCtx.hourOfDay,
                computedIsWeekend = nowCtx.isWeekend,
                revision = revision
            )
        }

        // 1. Recientes: últimas apps abiertas sin duplicados
        val recents = ArrayList<String>(limit)
        val seenRecents = HashSet<String>(limit * 2)
        for (ev in validEvents) {
            if (seenRecents.add(ev.packageName)) {
                recents.add(ev.packageName)
                if (recents.size >= limit) break
            }
        }

        // 2. Más usadas: 7 días y 30 días
        val mostUsed7d = computeMostUsed(
            sortedDescEvents = validEvents,
            cutoffMs = nowMillis - PERIOD_DAYS_7 * MS_PER_DAY,
            limit = limit
        )
        val mostUsed30d = computeMostUsed(
            sortedDescEvents = validEvents,
            cutoffMs = nowMillis - PERIOD_DAYS_30 * MS_PER_DAY,
            limit = limit
        )

        // 3. Sugeridas ahora: franja horaria actual (±1 h) + tipo de día + decaimiento por recencia
        val suggested = computeSuggestedNow(
            validEvents = validEvents,
            nowMillis = nowMillis,
            nowCtx = nowCtx,
            limit = limit
        )

        return SmartDesktopSnapshot(
            enabled = true,
            hasComputed = true,
            recentPackages = recents,
            mostUsed7DaysPackages = mostUsed7d,
            mostUsed30DaysPackages = mostUsed30d,
            suggestedNowPackages = suggested,
            hasEnoughSuggestionData = suggested.isNotEmpty(),
            computedHour = nowCtx.hourOfDay,
            computedIsWeekend = nowCtx.isWeekend,
            revision = revision
        )
    }

    private fun computeMostUsed(
        sortedDescEvents: List<AppLaunchEventEntity>,
        cutoffMs: Long,
        limit: Int
    ): List<String> {
        val counts = HashMap<String, Int>()
        val latestTs = HashMap<String, Long>()
        for (ev in sortedDescEvents) {
            if (ev.timestampMs < cutoffMs) break
            counts[ev.packageName] = (counts[ev.packageName] ?: 0) + 1
            if (!latestTs.containsKey(ev.packageName)) {
                latestTs[ev.packageName] = ev.timestampMs
            }
        }
        if (counts.isEmpty()) return emptyList()
        return counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenByDescending { latestTs[it.key] ?: 0L }
                    .thenBy { it.key }
            )
            .take(limit)
            .map { it.key }
    }

    private class ScoreAccumulator {
        var score: Double = 0.0
        var matchingLaunches: Int = 0
        var latestMatchingTs: Long = 0L
    }

    private fun computeSuggestedNow(
        validEvents: List<AppLaunchEventEntity>,
        nowMillis: Long,
        nowCtx: LaunchTimeContext,
        limit: Int
    ): List<String> {
        if (validEvents.size < MIN_TOTAL_HISTORY_LAUNCHES) {
            return emptyList()
        }

        val scores = HashMap<String, ScoreAccumulator>()
        for (ev in validEvents) {
            if (ev.isWeekend != nowCtx.isWeekend) continue
            val hourDist = circularHourDistance(ev.hourOfDay, nowCtx.hourOfDay)
            if (hourDist > 1) continue

            val hourWeight = if (hourDist == 0) 1.0 else 0.75
            val ageDays = ((nowMillis - ev.timestampMs).coerceAtLeast(0L)).toDouble() / MS_PER_DAY.toDouble()
            val recencyWeight = exp(-DECAY_LAMBDA * ageDays)

            val acc = scores.getOrPut(ev.packageName) { ScoreAccumulator() }
            acc.score += hourWeight * recencyWeight
            acc.matchingLaunches += 1
            if (ev.timestampMs > acc.latestMatchingTs) {
                acc.latestMatchingTs = ev.timestampMs
            }
        }

        return scores.entries
            .asSequence()
            .filter { (_, acc) -> acc.matchingLaunches >= MIN_CONTEXT_LAUNCHES_PER_APP && acc.score > 0.0 }
            .sortedWith(
                compareByDescending<Map.Entry<String, ScoreAccumulator>> { it.value.score }
                    .thenByDescending { it.value.matchingLaunches }
                    .thenByDescending { it.value.latestMatchingTs }
                    .thenBy { it.key }
            )
            .take(limit)
            .map { it.key }
            .toList()
    }
}
