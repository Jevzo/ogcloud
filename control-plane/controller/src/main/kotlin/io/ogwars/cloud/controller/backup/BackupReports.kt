package io.ogwars.cloud.controller.backup

import io.ogwars.cloud.controller.config.BackupProperties
import io.ogwars.cloud.controller.config.ControllerProperties
import io.fabric8.kubernetes.api.model.GenericKubernetesResource
import io.fabric8.kubernetes.api.model.batch.v1.JobCondition
import io.fabric8.kubernetes.client.KubernetesClient
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.time.Instant

/** What the backups say about themselves. */
data class BackupReport(
    /** Why PostgreSQL's log does not reach the backup target; null while it does. */
    val logFailure: String?,
    val database: Attempts,
    val templates: Attempts,
    /** When the copy last found all it had copied before gone from its source. */
    val templatesGoneAt: Instant?,
)

/** [savedAt] is when the last good backup ended; before the first one, when the backups were set up. */
data class Attempts(
    val savedAt: Instant,
    val failedAt: Instant?,
)

fun interface BackupReports {
    fun read(): BackupReport
}

/** From CloudNativePG's Cluster and Backups, and from the copy's CronJob and its Jobs. */
@Component
@ConditionalOnProperty("ogcloud.controller.backups.enabled")
class KubernetesBackupReports(
    private val client: KubernetesClient,
    private val controller: ControllerProperties,
    private val backups: BackupProperties,
) : BackupReports {
    override fun read(): BackupReport {
        val cluster = postgres("Cluster").withName(backups.database).require()
        val failures = failedCopies()
        return BackupReport(logFailure(cluster), baseBackups(cluster), copies(failures), goneAt(failures))
    }

    private fun postgres(kind: String) =
        client.genericKubernetesResources(POSTGRES_API, kind).inNamespace(controller.namespace)

    private fun logFailure(cluster: GenericKubernetesResource): String? =
        cluster
            .get<List<Map<String, Any?>>>("status", "conditions")
            .orEmpty()
            .find { it["type"] == "ContinuousArchiving" && it["status"] == "False" }
            ?.let { it["message"]?.toString().orEmpty() }

    private fun baseBackups(cluster: GenericKubernetesResource): Attempts {
        val byPhase =
            postgres("Backup")
                .list()
                .items
                .filter { it.get<String>("spec", "cluster", "name") == backups.database }
                .groupBy { it.get<String>("status", "phase") }
        val saved = byPhase["completed"].orEmpty().mapNotNull { it.get<String>("status", "stoppedAt") }
        val failed = byPhase["failed"].orEmpty().map { it.metadata.creationTimestamp }
        return Attempts(saved.latest() ?: Instant.parse(cluster.metadata.creationTimestamp), failed.latest())
    }

    private fun copies(failures: List<JobCondition>): Attempts {
        val copy =
            client
                .batch()
                .v1()
                .cronjobs()
                .inNamespace(controller.namespace)
                .withName(backups.templateCopy)
                .require()
        val savedAt = copy.status?.lastSuccessfulTime ?: copy.metadata.creationTimestamp
        return Attempts(Instant.parse(savedAt), failures.map { it.lastTransitionTime }.latest())
    }

    /** Its exit code for this ends the Job through the pod failure policy, without a second try (D-0298). */
    private fun goneAt(failures: List<JobCondition>): Instant? =
        failures.filter { it.reason == "PodFailurePolicy" }.map { it.lastTransitionTime }.latest()

    /** Why each of the copy's failed Jobs failed; the CronJob keeps the last few. */
    private fun failedCopies(): List<JobCondition> =
        client
            .batch()
            .v1()
            .jobs()
            .inNamespace(controller.namespace)
            .list()
            .items
            .filter { job -> job.metadata.ownerReferences.any { it.name == backups.templateCopy } }
            .flatMap { it.status?.conditions.orEmpty() }
            .filter { it.type == "Failed" && it.status == "True" }

    private fun List<String>.latest(): Instant? = maxOfOrNull(Instant::parse)

    private companion object {
        const val POSTGRES_API = "postgresql.cnpg.io/v1"
    }
}
