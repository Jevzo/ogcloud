package io.ogwars.cloud.domain.retention

import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Data kinds deleted once they are older than their retention (D-0043). */
enum class RetentionKind(
    /** Unless the settings say otherwise. */
    val age: Duration,
) {
    AUDIT_LOG(Duration.ofDays(90)),
    SCALING_LOG(Duration.ofDays(30)),
    FINISHED_JOB(Duration.ofDays(30)),

    /** What an erasure had to leave until it was over (D-0365). */
    ERASED_PUNISHMENT(Duration.ZERO),

    /** Fingerprints of the addresses players join from (D-0365). */
    ADDRESS(Duration.ofDays(30)),
}

data class RetentionSettings(
    val templateVersionsToKeep: Int = 3,
    val deletedGroupGrace: Duration = Duration.ofDays(7),
    val ages: Map<RetentionKind, Duration> = emptyMap(),
) {
    init {
        require(templateVersionsToKeep >= 0) { "templateVersionsToKeep must not be negative" }
    }
}

/** Decides what the cleanup loop may delete; it never deletes anything still referenced. */
class RetentionPolicy(
    private val settings: RetentionSettings = RetentionSettings(),
) {
    /**
     * Keeps the active version, the newest [RetentionSettings.templateVersionsToKeep] others, and the newest of the
     * saves nobody asked for, which come every half hour and would push out all others (D-0323).
     */
    fun templateVersionsToDelete(
        versions: List<TemplateVersion>,
        activeVersionId: UUID?,
    ): List<TemplateVersion> {
        val (background, others) =
            versions
                .sortedByDescending(TemplateVersion::createdAt)
                .partition { it.source == TemplateSource.BACKGROUND }
        return background.drop(1).filter { it.id != activeVersionId } +
            others.filter { it.id != activeVersionId }.drop(settings.templateVersionsToKeep)
    }

    /** The instant before which records of [kind] are deleted. */
    fun cutoff(
        kind: RetentionKind,
        now: Instant,
    ): Instant = now.minus(settings.ages[kind] ?: kind.age)
}
