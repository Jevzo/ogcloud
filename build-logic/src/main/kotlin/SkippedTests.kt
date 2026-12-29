import org.gradle.api.GradleException
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import java.io.Serializable

/** Fails the build on skipped tests. MockBukkit skips each one that calls what it lacks, which would go unseen. */
internal class SkippedTests :
    TestListener,
    Serializable {
    private val skipped = mutableListOf<String>()

    override fun beforeSuite(suite: TestDescriptor) = Unit

    override fun beforeTest(test: TestDescriptor) = Unit

    override fun afterTest(
        test: TestDescriptor,
        result: TestResult,
    ) {
        if (result.resultType == TestResult.ResultType.SKIPPED) {
            skipped += "${test.className?.substringAfterLast('.')} > ${test.displayName}"
        }
    }

    /** The outermost suite, the whole run, ends last. */
    override fun afterSuite(
        suite: TestDescriptor,
        result: TestResult,
    ) {
        if (suite.parent == null && skipped.isNotEmpty()) {
            throw GradleException("Skipped, which proves nothing: ${skipped.joinToString()}")
        }
    }

    private companion object {
        const val serialVersionUID = 1L
    }
}
