import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

private const val NATIVES = "META-INF/native/"
private const val GRPC_NATIVES = "io_grpc_netty_shaded_"

/**
 * Relocating gRPC under [prefix] moves the name Netty loads gRPC's native transport and TLS libraries by, so their files
 * take the same prefix; otherwise Netty finds none and falls back to NIO and the JDK's TLS.
 */
internal fun ShadowJar.renameGrpcNatives(prefix: String) {
    val renamed = prefix.replace('.', '_') + "_" + GRPC_NATIVES
    eachFile {
        if (path.startsWith(NATIVES)) name = name.replace(GRPC_NATIVES, renamed)
    }
}
