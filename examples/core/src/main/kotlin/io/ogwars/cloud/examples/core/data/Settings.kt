package io.ogwars.cloud.examples.core.data

import java.io.Reader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/** A plugin's `.properties` file. Whatever it lacks comes from the one in the jar, which a new folder gets a copy of. */
class Settings private constructor(
    private val file: Path,
    private val values: Properties,
) {
    val keys: Set<String> get() = values.stringPropertyNames()

    fun text(key: String): String = requireNotNull(values.getProperty(key)) { "$file has no $key" }

    fun number(
        key: String,
        allowed: IntRange,
    ): Int =
        requireNotNull(text(key).trim().toIntOrNull()?.takeIf { it in allowed }) {
            "$key in $file must be a number from ${allowed.first} to ${allowed.last}, not ${text(key)}"
        }

    companion object {
        fun read(
            file: Path,
            jar: Class<*>,
        ): Settings {
            val name = "/${file.fileName}"
            val shipped =
                requireNotNull(
                    jar.getResourceAsStream(name),
                ) { "The plugin's jar has no $name" }.use { it.readBytes() }
            if (Files.notExists(file)) {
                Files.createDirectories(file.parent)
                Files.write(file, shipped)
            }
            val values = Properties()
            shipped.inputStream().reader().use(values::load)
            Files.newBufferedReader(file).use { reader: Reader -> values.load(reader) }
            return Settings(file, values)
        }
    }
}
