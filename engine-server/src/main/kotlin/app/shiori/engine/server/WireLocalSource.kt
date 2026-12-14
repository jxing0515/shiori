package app.shiori.engine.server

import kotlinx.serialization.Serializable

/** T77: local source configuration + a cheap summary of what the folder currently contains. */
@Serializable
internal data class WireLocalSourceResponse(
    val path: String,
    val active: Boolean,
    val series: Int,
)
