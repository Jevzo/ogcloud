package io.ogwars.cloud.controller.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** The backups the chart sets up (D-0166), which the controller watches (D-0336). */
@ConfigurationProperties("ogcloud.controller.backups")
data class BackupProperties(
    val enabled: Boolean = false,
    /** CloudNativePG's Cluster. */
    val database: String = "ogcloud-postgres",
    /** The CronJob that copies the template archives. */
    val templateCopy: String = "ogcloud-backup-templates",
    val databaseMaxAge: Duration = Duration.ofDays(2),
    val templatesMaxAge: Duration = Duration.ofHours(3),
    /** The name a restored cluster's PostgreSQL has; empty where nothing was restored. */
    val restoredAs: String = "",
)
