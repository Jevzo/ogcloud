package io.ogwars.cloud.domain.common

import java.math.BigDecimal

/** Kubernetes quantities: memory and storage such as "1536Mi", "2G" or "1e9", and CPU such as "500m" or "1.5". */
object KubernetesQuantity {
    // A number with a binary or decimal suffix, or with a decimal exponent, never both. Bytes in a Long have 19 digits, so
    // longer numbers and exponents say nothing more, and working out 1e99999999 takes a processor half a minute.
    const val PATTERN = "^(\\d{1,40}(?:\\.\\d{1,40})?)(?:(Ki|Mi|Gi|Ti|Pi|Ei|m|k|M|G|T|P|E)|[eE](-?\\d{1,2}))?$"
    private val QUANTITY = Regex(PATTERN)
    private val FACTORS =
        mapOf(
            "Ki" to BigDecimal.TWO.pow(10),
            "Mi" to BigDecimal.TWO.pow(20),
            "Gi" to BigDecimal.TWO.pow(30),
            "Ti" to BigDecimal.TWO.pow(40),
            "Pi" to BigDecimal.TWO.pow(50),
            "Ei" to BigDecimal.TWO.pow(60),
            "m" to BigDecimal.ONE.movePointLeft(3),
            "k" to BigDecimal.TEN.pow(3),
            "M" to BigDecimal.TEN.pow(6),
            "G" to BigDecimal.TEN.pow(9),
            "T" to BigDecimal.TEN.pow(12),
            "P" to BigDecimal.TEN.pow(15),
            "E" to BigDecimal.TEN.pow(18),
        )
    private val BINARY_UNITS = listOf("Ei", "Pi", "Ti", "Gi", "Mi", "Ki")

    /** Memory or storage in bytes, or null when it is no whole number of them or in no form Kubernetes knows. */
    fun bytes(quantity: String): Long? = parse(quantity)?.wholeOrNull()

    /** CPU in thousandths of a core, the smallest share Kubernetes gives, or null as for [bytes]. */
    fun millicores(quantity: String): Long? = parse(quantity)?.movePointRight(3)?.wholeOrNull()

    private fun parse(quantity: String): BigDecimal? {
        val (number, unit, exponent) = QUANTITY.matchEntire(quantity)?.destructured ?: return null
        val factor =
            if (exponent.isEmpty()) {
                FACTORS[unit] ?: BigDecimal.ONE
            } else {
                BigDecimal.ONE.scaleByPowerOfTen(
                    exponent.toInt(),
                )
            }
        return BigDecimal(number) * factor
    }

    private fun BigDecimal.wholeOrNull(): Long? =
        try {
            toBigIntegerExact().longValueExact()
        } catch (_: ArithmeticException) {
            // A fraction, or past a Long.
            null
        }

    /** The bytes in the largest binary unit that divides them, e.g. 1536Mi. */
    fun format(bytes: Long): String {
        val unit = BINARY_UNITS.firstOrNull { bytes % FACTORS.getValue(it).toLong() == 0L } ?: return bytes.toString()
        return "${bytes / FACTORS.getValue(unit).toLong()}$unit"
    }
}
