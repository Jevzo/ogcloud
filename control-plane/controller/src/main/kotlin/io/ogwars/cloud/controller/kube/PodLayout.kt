package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.domain.runtime.RuntimeProfiles

/** Where things are in a game server's pod: what [PodSpecBuilder] mounts and the generated configs name. */
object PodLayout {
    const val SERVER_CONTAINER = "server"
    const val LOADER_CONTAINER = "template-loader"
    const val AGENT_CONTAINER = "template-agent"
    const val MINECRAFT_PORT = RuntimeProfiles.SERVER_PORT

    const val DATA_PATH = "/data"
    const val TMP_PATH = "/tmp"
    const val GATEWAY_TOKEN_PATH = "/var/run/secrets/ogcloud/gateway"
    const val GATEWAY_TOKEN_FILE = "token"
    const val GATEWAY_CA_FILE = "ca.crt"
    const val FORWARDING_PATH = "/var/run/secrets/ogcloud/forwarding"

    /** The newest forwarding token, which the image's entrypoint writes for Velocity. */
    const val FORWARDING_SECRET_FILE = "$TMP_PATH/ogcloud/forwarding.secret"
    const val FLOODGATE_PATH = "/var/run/secrets/ogcloud/floodgate"

    /** The key Floodgate shares with Geyser: the `key.pem` entry of its Secret. */
    const val FLOODGATE_KEY_FILE = "$FLOODGATE_PATH/key.pem"
}
