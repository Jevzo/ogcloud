package io.ogwars.cloud.messaging

import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.common.OutageDetector
import io.ogwars.cloud.domain.store.ProblemStore
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.kafka.core.KafkaTemplate
import java.time.Clock

/** The publisher side of Kafka (D-0074); services build listener factories per consumer group from [KafkaComponents]. */
@AutoConfiguration
@EnableConfigurationProperties(KafkaSettings::class)
class MessagingAutoConfiguration {
    @Bean
    fun kafkaComponents(
        settings: KafkaSettings,
        dependencies: ObjectProvider<OutageDetector>,
        meters: ObjectProvider<MeterRegistry>,
        problems: ObjectProvider<ProblemStore>,
        clock: Clock,
    ): KafkaComponents =
        KafkaComponents(
            settings,
            clock,
            dependencies.toList(),
            LostRecords(meters.ifAvailable, problems.ifAvailable, clock),
        )

    @Bean
    fun kafkaTemplate(components: KafkaComponents): KafkaTemplate<String, ByteArray> = components.template()

    @Bean
    fun eventPublisher(template: KafkaTemplate<String, ByteArray>): EventPublisher = EventPublisher(template)

    @Bean
    fun eventMetadataFactory(
        settings: KafkaSettings,
        clock: Clock,
        ids: IdGenerator,
    ): EventMetadataFactory = EventMetadataFactory(clock, ids, settings.clientId)
}
