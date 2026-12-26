package io.ogwars.cloud.domain.group

/**
 * The JVM flags a group may add (D-0328): options for memory and garbage collection and a few named settings. Any
 * other could load code into a server or send its logins to somebody else's session server. The entrypoint splits them
 * into words and passes quotes on as they are, so a value holds neither (D-0143). Checked on writes only.
 */
object JvmFlags {
    private val WHITESPACE = Regex("\\s+")
    private val SIZE = Regex("-X(?:ms|mx|mn|ss)\\d+[kKmMgGtT]?")
    private val OPTION = Regex("-XX:(?:[+-](\\w+)|(\\w+)=[\\w.]+)")
    private val SETTING = Regex("-D([\\w.-]+)(?:=[^'\"\$`\\\\]*)?")

    private val OPTIONS =
        setOf(
            // The heap and its generations
            "InitialHeapSize",
            "MinHeapSize",
            "MaxHeapSize",
            "SoftMaxHeapSize",
            "InitialRAMPercentage",
            "MinRAMPercentage",
            "MaxRAMPercentage",
            "MinHeapFreeRatio",
            "MaxHeapFreeRatio",
            "NewSize",
            "MaxNewSize",
            "NewRatio",
            "SurvivorRatio",
            "TargetSurvivorRatio",
            "InitialTenuringThreshold",
            "MaxTenuringThreshold",
            // Memory beside the heap, and how all of it is laid out
            "MetaspaceSize",
            "MaxMetaspaceSize",
            "CompressedClassSpaceSize",
            "MaxDirectMemorySize",
            "ReservedCodeCacheSize",
            "ThreadStackSize",
            "TrimNativeHeapInterval",
            "AlwaysPreTouch",
            "UseCompactObjectHeaders",
            "UseCompressedOops",
            "UseLargePages",
            "UseTransparentHugePages",
            "UseNUMA",
            "UseStringDeduplication",
            "PerfDisableSharedMem",
            "ExitOnOutOfMemoryError",
            // Every collector
            "UnlockExperimentalVMOptions",
            "UseSerialGC",
            "UseParallelGC",
            "UseG1GC",
            "UseShenandoahGC",
            "UseZGC",
            "ParallelGCThreads",
            "ConcGCThreads",
            "ParallelRefProcEnabled",
            "MaxGCPauseMillis",
            "GCPauseIntervalMillis",
            "GCTimeRatio",
            "DisableExplicitGC",
            "ExplicitGCInvokesConcurrent",
            // G1
            "G1HeapRegionSize",
            "G1NewSizePercent",
            "G1MaxNewSizePercent",
            "G1ReservePercent",
            "G1HeapWastePercent",
            "G1MixedGCCountTarget",
            "G1MixedGCLiveThresholdPercent",
            "G1RSetUpdatingPauseTimePercent",
            "G1PeriodicGCInterval",
            "G1UseAdaptiveIHOP",
            "InitiatingHeapOccupancyPercent",
            // Shenandoah and ZGC
            "ShenandoahGCMode",
            "ShenandoahGCHeuristics",
            "ZAllocationSpikeTolerance",
            "ZCollectionInterval",
            "ZFragmentationLimit",
            "ZUncommit",
            "ZUncommitDelay",
        )

    private val SETTINGS =
        setOf(
            // Markers in the flag sets people copy
            "using.aikars.flags",
            "aikars.new.flags",
            "file.encoding",
            "user.country",
            "user.language",
            "user.timezone",
            "java.net.preferIPv4Stack",
            // Spigot's and Paper's, then Velocity's
            "disable.watchdog",
            "paper.playerconnection.keepalive",
            "velocity.increased-compression-cap",
            "velocity.max-known-packs",
            "velocity.packet-decode-logging",
        )

    /** Refuses every flag that is not on the lists, and says which. */
    fun check(flags: String) {
        val refused = flags.split(WHITESPACE).filterNot { it.isEmpty() || isAllowed(it) }
        require(refused.isEmpty()) {
            "jvmFlags may only set memory and garbage collection and a few named -D settings, not ${refused.joinToString()}"
        }
    }

    private fun isAllowed(flag: String): Boolean {
        if (SIZE.matches(flag)) return true
        OPTION.matchEntire(flag)?.let { match -> return match.groupValues.drop(1).any { it in OPTIONS } }
        return SETTING.matchEntire(flag)?.let { it.groupValues[1] in SETTINGS } == true
    }
}
