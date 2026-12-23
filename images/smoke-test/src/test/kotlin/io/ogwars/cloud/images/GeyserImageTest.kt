package io.ogwars.cloud.images

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName
import java.math.BigInteger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.util.Base64
import java.util.HexFormat

/** Geyser's image answers a Bedrock client's server list with the identity it was given (D-0286). */
class GeyserImageTest {
    @Test
    fun `Geyser answers the server list and keeps the mounted identity`() {
        val identity = ecKey()
        GenericContainer(DockerImageName.parse("${property("registry")}/geyser:${property("version")}")).use { geyser ->
            geyser
                .withEnv("OGCLOUD_GEYSER_CONFIG_FILE", "$MOUNTED/config.yml")
                .withEnv("OGCLOUD_GEYSER_IDENTITY_FILE", "$MOUNTED/identity.pem")
                .withCopyToContainer(Transferable.of(identity), "$MOUNTED/identity.pem")
                .withCopyToContainer(
                    Transferable.of(Base64.getEncoder().encodeToString(ByteArray(16))),
                    "$MOUNTED/key.pem",
                ).withCopyToContainer(Transferable.of(CONFIG), "$MOUNTED/config.yml")
                .withExposedPorts(JOIN_PORT)
                .waitingFor(Wait.forHttp("/v1/join").forPort(JOIN_PORT).withStartupTimeout(Duration.ofMinutes(3)))
                .start()

            val answer =
                HttpClient.newHttpClient().send(
                    HttpRequest
                        .newBuilder(URI("http://${geyser.host}:${geyser.getMappedPort(JOIN_PORT)}/v1/join"))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )

            answer.statusCode() shouldBe 200
            answer.body() shouldContain "\"name\":\"Smoke\""
            geyser.execInContainer("cat", "nethernet/identity.pem").stdout shouldBe identity
            geyser.execInContainer("cat", "/licenses/MIT.txt").stdout shouldContain "GeyserMC"
        }
    }

    /** A P-384 key as openssl writes it (RFC 5915): Geyser wants the public key in the file, which Java leaves out. */
    private fun ecKey(): String {
        val generator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }
        val pair = generator.generateKeyPair()
        val secret = (pair.private as ECPrivateKey).s
        val point = (pair.public as ECPublicKey).w
        val der =
            "3081a4020101" + "0430" + hex(secret) + "a00706052b81040022" + "a16403620004" + hex(point.affineX) +
                hex(point.affineY)
        val encoded = Base64.getMimeEncoder(PEM_LINE, "\n".toByteArray()).encodeToString(HexFormat.of().parseHex(der))
        return "-----BEGIN EC PRIVATE KEY-----\n$encoded\n-----END EC PRIVATE KEY-----\n"
    }

    private fun hex(number: BigInteger) = number.toString(HEX_RADIX).padStart(COORDINATE_DIGITS, '0')

    private companion object {
        const val JOIN_PORT = 19132
        const val MOUNTED = "/smoke"
        const val PEM_LINE = 64
        const val HEX_RADIX = 16
        const val COORDINATE_DIGITS = 96

        // Nothing answers as the Java server, so Geyser shows the texts configured here. The config is a version older than
        // the image's Geyser, as the chart's is for a newer build that a network names (D-0284).
        val CONFIG =
            """
            bedrock:
              port: $JOIN_PORT
              webrtc-port: 19133
              signaling:
                stun-discovery: false
            java:
              address: java.invalid
              auth-type: floodgate
            motd:
              primary-motd: Smoke
            advanced:
              floodgate-key-file: $MOUNTED/key.pem
            enable-metrics: false
            config-version: 11
            """.trimIndent()
    }
}
