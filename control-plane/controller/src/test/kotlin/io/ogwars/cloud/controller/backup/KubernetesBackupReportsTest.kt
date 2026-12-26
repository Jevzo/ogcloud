package io.ogwars.cloud.controller.backup

import io.ogwars.cloud.controller.TestCluster
import io.ogwars.cloud.controller.config.BackupProperties
import io.ogwars.cloud.controller.config.ControllerProperties
import io.fabric8.kubernetes.api.model.apiextensions.v1.CustomResourceDefinitionBuilder
import io.fabric8.kubernetes.api.model.batch.v1.JobConditionBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Reads what CloudNativePG 1.30 and Kubernetes write; the operator itself does not run here, only its two kinds exist. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KubernetesBackupReportsTest {
    private val client = TestCluster.client()

    init {
        listOf("Cluster", "Backup").forEach { defineKind(client, it) }
    }

    @AfterAll
    fun close() {
        client.close()
    }

    @Test
    fun `the newest finished backup, the last copy and a failing log are read`() {
        val reports = reports("backups-failing")
        apply(
            "backups-failing",
            """
            apiVersion: postgresql.cnpg.io/v1
            kind: Cluster
            metadata: {name: ogcloud-postgres}
            status:
              conditions:
                - {type: Ready, status: "True", message: Cluster is Ready}
                - {type: ContinuousArchiving, status: "False", message: AccessDenied}
            """,
            backup("first", "2026-12-23T03:00:09Z"),
            backup("second", "2026-12-24T03:00:09Z"),
            backup("running", "2026-12-25T03:00:09Z", phase = "running"),
            backup("failed", "", phase = "failed"),
            backup("another", "2026-12-25T03:00:09Z", cluster = "another"),
            cronJob("ogcloud-backup-templates"),
            cronJob("another"),
        )
        apply(
            "backups-failing",
            job("lost", owner = "ogcloud-backup-templates"),
            job("tried", owner = "ogcloud-backup-templates"),
            job("another", owner = "another"),
        )
        client
            .batch()
            .v1()
            .cronjobs()
            .inNamespace("backups-failing")
            .withName("ogcloud-backup-templates")
            .editStatus { it.also { copy -> copy.status.lastSuccessfulTime = "2026-12-24T07:30:04Z" } }
        fail("lost", "2026-12-24T06:30:04Z", "PodFailurePolicy")
        fail("tried", "2026-12-24T05:30:04Z", "BackoffLimitExceeded")
        fail("another", "2026-12-24T09:30:04Z", "PodFailurePolicy")

        val report = reports.read()

        report.logFailure shouldBe "AccessDenied"
        report.database.savedAt shouldBe Instant.parse("2026-12-24T03:00:09Z")
        // The failed one's own time is when it was made, just now.
        report.database.failedAt.shouldNotBeNull() shouldBeGreaterThan report.database.savedAt
        report.templates shouldBe
            Attempts(Instant.parse("2026-12-24T07:30:04Z"), Instant.parse("2026-12-24T06:30:04Z"))
        report.templatesGoneAt shouldBe Instant.parse("2026-12-24T06:30:04Z")
    }

    @Test
    fun `before the first backup, the time counts from the install`() {
        val reports = reports("backups-new")
        apply(
            "backups-new",
            """
            apiVersion: postgresql.cnpg.io/v1
            kind: Cluster
            metadata: {name: ogcloud-postgres}
            """,
            cronJob("ogcloud-backup-templates"),
        )

        val report = reports.read()

        report.logFailure shouldBe null
        val lately = Instant.now().minus(Duration.ofMinutes(10))
        listOf(report.database, report.templates).forEach {
            it.savedAt shouldBeGreaterThan lately
            it.failedAt shouldBe null
        }
        report.templatesGoneAt shouldBe null
    }

    private fun fail(
        job: String,
        at: String,
        reason: String,
    ) {
        // Kubernetes takes the end of a Job only with the condition that leads to it.
        val conditions =
            listOf("FailureTarget", "Failed").map {
                JobConditionBuilder()
                    .withType(it)
                    .withStatus("True")
                    .withReason(reason)
                    .withLastTransitionTime(at)
                    .build()
            }
        client
            .batch()
            .v1()
            .jobs()
            .inNamespace("backups-failing")
            .withName(job)
            .editStatus {
                it.also { failed ->
                    failed.status.startTime = at
                    failed.status.conditions = conditions
                }
            }
    }

    private fun reports(namespace: String): BackupReports {
        TestCluster.createNamespace(namespace)
        return KubernetesBackupReports(
            client,
            ControllerProperties(namespace, "test"),
            BackupProperties(enabled = true),
        )
    }

    private fun apply(
        namespace: String,
        vararg manifests: String,
    ) = manifests.forEach {
        client.resource(it.trimIndent()).inNamespace(namespace).create()
    }

    private fun backup(
        name: String,
        stoppedAt: String,
        phase: String = "completed",
        cluster: String = "ogcloud-postgres",
    ) = """
        apiVersion: postgresql.cnpg.io/v1
        kind: Backup
        metadata: {name: $name}
        spec: {cluster: {name: $cluster}}
        status: {phase: $phase, stoppedAt: "$stoppedAt"}
        """

    private fun cronJob(name: String) =
        """
        apiVersion: batch/v1
        kind: CronJob
        metadata: {name: $name}
        spec:
          schedule: "30 * * * *"
          suspend: true
          jobTemplate: {spec: $NEVER_RUNS}
        """

    /** Owned by a CronJob that exists, or Kubernetes would delete it. */
    private fun job(
        name: String,
        owner: String,
    ): String {
        val cronJobs = client.batch().v1().cronjobs()
        val uid =
            cronJobs
                .inNamespace("backups-failing")
                .withName(owner)
                .require()
                .metadata.uid
        return """
        apiVersion: batch/v1
        kind: Job
        metadata:
          name: $name
          ownerReferences: [{apiVersion: batch/v1, kind: CronJob, name: $owner, uid: $uid}]
        spec: $NEVER_RUNS
        """
    }

    private fun defineKind(
        client: KubernetesClient,
        kind: String,
    ) {
        val plural = "${kind.lowercase()}s"
        val definitions = client.apiextensions().v1().customResourceDefinitions()
        definitions
            .resource(
                CustomResourceDefinitionBuilder()
                    .withNewMetadata()
                    .withName("$plural.postgresql.cnpg.io")
                    .endMetadata()
                    .withNewSpec()
                    .withGroup("postgresql.cnpg.io")
                    .withScope("Namespaced")
                    .withNewNames()
                    .withKind(kind)
                    .withPlural(plural)
                    .endNames()
                    .addNewVersion()
                    .withName("v1")
                    .withServed(true)
                    .withStorage(true)
                    .withNewSchema()
                    .withNewOpenAPIV3Schema()
                    .withType("object")
                    .withXKubernetesPreserveUnknownFields(true)
                    .endOpenAPIV3Schema()
                    .endSchema()
                    .endVersion()
                    .endSpec()
                    .build(),
            ).serverSideApply()
        definitions.withName("$plural.postgresql.cnpg.io").waitUntilCondition({ definition ->
            definition
                ?.status
                ?.conditions
                .orEmpty()
                .any { it.type == "Established" && it.status == "True" }
        }, 1, TimeUnit.MINUTES)
    }

    private companion object {
        const val NEVER_RUNS =
            "{suspend: true, template: {spec: {restartPolicy: Never, " +
                "containers: [{name: backup, image: \"registry.invalid/ogcloud/never:0\"}]}}}"
    }
}
