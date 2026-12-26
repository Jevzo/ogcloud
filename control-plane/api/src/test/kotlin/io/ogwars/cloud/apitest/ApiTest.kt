package io.ogwars.cloud.apitest

import io.ogwars.cloud.livestate.ValkeyContainerConfiguration
import io.ogwars.cloud.messaging.KafkaContainerConfiguration
import io.ogwars.cloud.persistence.PostgresContainerConfiguration
import io.ogwars.cloud.storage.SeaweedFsContainerConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistrar
import org.springframework.test.context.TestPropertySource
import java.nio.file.Path

/** The issuer tokens carry in tests; nothing listens there, flows only read the redirects. */
const val TEST_ISSUER = "http://ogcloud.test"

const val TEST_SETUP_TOKEN = "test-setup-token"
const val TEST_TOTP_KEY_ID = "k1"

/** 32 zero bytes, base64: fine for tests, never for an installation. */
const val TEST_TOTP_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
const val TEST_PSEUDONYM_KEY = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
const val UNLIMITED = 1_000_000

/** Small, so the size limit can be tested without large uploads. */
const val TEST_MAX_UPLOAD = "1MB"

const val TEST_GRAFANA_REDIRECT = "https://grafana.test/login/generic_oauth"
const val TEST_GRAFANA_SECRET = "grafana-test-secret"

/** Static values, known before the web server and its filters start. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@TestPropertySource(
    properties = [
        "ogcloud.auth.setup-token=$TEST_SETUP_TOKEN",
        "ogcloud.privacy.pseudonym-key=$TEST_PSEUDONYM_KEY",
        "ogcloud.auth.totp.keys.$TEST_TOTP_KEY_ID=$TEST_TOTP_KEY",
        "ogcloud.auth.totp.active-key-id=$TEST_TOTP_KEY_ID",
        // Every API test signs in from 127.0.0.1; RateLimitFilterTest covers the limits themselves.
        "ogcloud.rate-limits.auth.capacity=$UNLIMITED",
        "ogcloud.rate-limits.auth.per-minute=$UNLIMITED",
        "ogcloud.rate-limits.refresh.capacity=$UNLIMITED",
        "ogcloud.rate-limits.refresh.per-minute=$UNLIMITED",
        "ogcloud.rate-limits.pages.capacity=$UNLIMITED",
        "ogcloud.rate-limits.pages.per-minute=$UNLIMITED",
        "ogcloud.rate-limits.api.capacity=$UNLIMITED",
        "ogcloud.rate-limits.api.per-minute=$UNLIMITED",
        "ogcloud.templates.max-upload-size=$TEST_MAX_UPLOAD",
        "ogcloud.groups.allowed-image-prefixes=registry.example.com/",
        "ogcloud.groups.allowed-pull-secrets=registry-login",
        "ogcloud.auth.clients.grafana.redirect-uri=$TEST_GRAFANA_REDIRECT",
        "ogcloud.auth.clients.grafana.client-secret=$TEST_GRAFANA_SECRET",
        // The committed contract is rendered from the served one, which running installs leave off (D-0241).
        "springdoc.api-docs.enabled=true",
    ],
)
@Import(ApiTestConfiguration::class)
annotation class ApiTestSetup

/** The full API against real PostgreSQL, Valkey and Kafka; one cached context for every API test. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ApiTestSetup
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["ogcloud.auth.issuer=$TEST_ISSUER"],
)
annotation class ApiTest

@TestConfiguration(proxyBeanMethods = false)
@Import(
    PostgresContainerConfiguration::class,
    ValkeyContainerConfiguration::class,
    KafkaContainerConfiguration::class,
    SeaweedFsContainerConfiguration::class,
    ProbeController::class,
)
class ApiTestConfiguration {
    @Bean
    fun apiTestProperties() =
        DynamicPropertyRegistrar { registry ->
            registry.add("ogcloud.auth.signing.keys-dir") { TestSigningKeys.dir.toString() }
            // Built by `mise run build:login`, which check:jvm runs first (D-0212).
            registry.add("ogcloud.auth.login-pages") {
                Path
                    .of("../../apps/web/dist-login")
                    .toAbsolutePath()
                    .normalize()
                    .toString()
            }
            registry.add("ogcloud.auth.signing.active-key-id") { TestSigningKeys.CURRENT }
        }
}
