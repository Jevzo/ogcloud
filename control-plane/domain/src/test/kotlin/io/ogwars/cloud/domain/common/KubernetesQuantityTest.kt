package io.ogwars.cloud.domain.common

import io.kotest.matchers.shouldBe
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class KubernetesQuantityTest {
    @ParameterizedTest
    @CsvSource(
        "1536Mi, 1610612736",
        "2Gi, 2147483648",
        "1.5Gi, 1610612736",
        "2G, 2000000000",
        "512M, 512000000",
        "64Ki, 65536",
        "1000, 1000",
        "1e9, 1000000000",
        "15E8, 1500000000",
        "1Pi, 1125899906842624",
        "2P, 2000000000000000",
        "1Ei, 1152921504606846976",
    )
    fun `Kubernetes memory quantities are read in bytes`(
        quantity: String,
        bytes: Long,
    ) {
        KubernetesQuantity.bytes(quantity) shouldBe bytes
    }

    @ParameterizedTest
    // 8Ei and 1e19 are past a Long's bytes; 1e-3 and 1Gie3 are no whole quantity of bytes; written out, 1e99999999 is
    // a hundred million digits.
    @CsvSource(
        "lots",
        "1.5",
        "-1Gi",
        "2gi",
        "500m",
        "''",
        "8Ei",
        "1e19",
        "1e-3",
        "1Gie3",
        "1e99999999",
        "1e9999999999",
    )
    fun `anything else is not a memory quantity`(quantity: String) {
        KubernetesQuantity.bytes(quantity) shouldBe null
    }

    @ParameterizedTest
    @CsvSource("500m, 500", "1, 1000", "0.5, 500", "1.25, 1250", "2k, 2000000", "1e1, 10000", "0, 0")
    fun `Kubernetes CPU quantities are read in thousandths of a core`(
        quantity: String,
        millicores: Long,
    ) {
        KubernetesQuantity.millicores(quantity) shouldBe millicores
    }

    @ParameterizedTest
    @CsvSource("two", "-1", "0.0005", "0.5m", "1 core", "500M i", "''", "1e19")
    fun `anything else is not a CPU quantity`(quantity: String) {
        KubernetesQuantity.millicores(quantity) shouldBe null
    }

    @ParameterizedTest
    @CsvSource("1610612736, 1536Mi", "2147483648, 2Gi", "1000, 1000")
    fun `byte counts are shown in the largest whole binary unit`(
        bytes: Long,
        shown: String,
    ) {
        KubernetesQuantity.format(bytes) shouldBe shown
    }
}
