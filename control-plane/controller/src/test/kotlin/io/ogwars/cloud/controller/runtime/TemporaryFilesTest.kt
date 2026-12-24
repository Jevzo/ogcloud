package io.ogwars.cloud.controller.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.writeText

class TemporaryFilesTest {
    @Test
    fun `files are gone after their use, and those of a killed controller at the next start`() {
        lateinit var used: Path
        withTempFile { used = it }
        used.exists() shouldBe false

        // Written after its use ended, as if the controller had been killed before it could delete the file.
        used.writeText("left behind")
        TemporaryFiles()

        used.exists() shouldBe false
    }
}
