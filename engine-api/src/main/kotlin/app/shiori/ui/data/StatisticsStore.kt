package app.shiori.ui.data

import app.shiori.ui.model.StatisticsSummary

/**
 * T16 seam for the statistics screen.
 *
 * The desktop host implements this over `StatisticsRepository.snapshot()` (T11) — one mapping
 * from the repository model to [StatisticsSummary] and nothing else. The screen never computes
 * counts itself.
 */
interface StatisticsStore {
    suspend fun snapshot(): StatisticsSummary
}

/** Used before wiring / in previews: an empty library, so the screen shows its empty state. */
object EmptyStatisticsStore : StatisticsStore {
    override suspend fun snapshot(): StatisticsSummary = StatisticsSummary.EMPTY
}
