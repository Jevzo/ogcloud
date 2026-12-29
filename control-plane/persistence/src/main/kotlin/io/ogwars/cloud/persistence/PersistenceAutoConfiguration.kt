package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.moderation.SecondAccounts
import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.PunishmentStore
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.data.jdbc.repository.config.EnableJdbcRepositories

/** `ogcloud.second-accounts.*` */
@ConfigurationProperties("ogcloud.second-accounts")
data class SecondAccountProperties(
    val maxAccounts: Int = 20,
)

/** The persistence ports on the service's DataSource (D-0074); the service provides the `Clock`. */
@AutoConfiguration
@EnableJdbcRepositories(basePackageClasses = [PersistenceAutoConfiguration::class])
@EnableConfigurationProperties(SecondAccountProperties::class)
@Import(PersistenceStores::class)
class PersistenceAutoConfiguration {
    /** Both services tell moderators of them, by the same rule. */
    @Bean
    fun secondAccounts(
        addresses: AddressStore,
        punishments: PunishmentStore,
        properties: SecondAccountProperties,
    ) = SecondAccounts(addresses, punishments, properties.maxAccounts)
}

/** Every store, also imported by the module's test slice. */
@Configuration(proxyBeanMethods = false)
@Import(
    JsonCodec::class,
    PostgresOutages::class,
    JdbcGroupStore::class,
    JdbcNetworkSettingsStore::class,
    JdbcPermissionGroupStore::class,
    JdbcTemplateVersionStore::class,
    JdbcPlayerStore::class,
    JdbcAddressStore::class,
    JdbcNpcStore::class,
    JdbcPortalStore::class,
    JdbcPunishmentTemplateStore::class,
    JdbcChatRuleStore::class,
    JdbcPunishmentStore::class,
    JdbcPlayerNoteStore::class,
    JdbcCaseStore::class,
    JdbcCaseFileStore::class,
    JdbcJobStore::class,
    JdbcAuditLogStore::class,
    JdbcPseudonymStore::class,
    JdbcScalingLogStore::class,
    JdbcRetentionStore::class,
    JdbcRuntimeArtifactStore::class,
    JdbcWebUserStore::class,
    JdbcRoleStore::class,
    JdbcTotpStore::class,
    SchemaVersionProbe::class,
)
class PersistenceStores
