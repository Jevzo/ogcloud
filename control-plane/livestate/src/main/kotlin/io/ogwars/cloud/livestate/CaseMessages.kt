package io.ogwars.cloud.livestate

import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.CaseInfo
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.domain.moderation.Case

/** A case as moderators in game read it. */
fun Case.toProto(): CaseInfo =
    CaseInfo
        .newBuilder()
        .setNumber(number)
        .setPlayerName(playerName)
        .setState(state.toProto())
        .setModerator((closing?.by ?: holder?.who)?.name.orEmpty())
        .setModeratorUuid(holder?.player?.toString().orEmpty())
        .addAllReasons(reasons)
        .setReports(reports)
        .setOpenedAt(openedAt.toTimestamp())
        .apply { this@toProto.closing?.let { setOutcome(it.outcome.toProto()) } }
        .build()

/** The team hears of [news] in game; dashboards only that the case changed (D-0363). */
fun Case.toChanged(
    metadata: EventMetadata,
    news: CaseChanged.Builder.() -> Unit = {},
): CaseChanged =
    CaseChanged
        .newBuilder()
        .setMetadata(metadata)
        .setCaseId(id.toString())
        .setNumber(number)
        .setPlayerUuid(playerUuid.toString())
        .setPlayerName(playerName)
        .apply(news)
        .build()
