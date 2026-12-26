package io.ogwars.cloud.controller.runtime

import io.ogwars.cloud.domain.runtime.RuntimeArtifact
import io.ogwars.cloud.domain.store.RuntimeArtifactStore

class InMemoryRuntimeArtifactStore : RuntimeArtifactStore {
    private val artifacts = mutableMapOf<Pair<String, String>, RuntimeArtifact>()

    override fun findByProfile(profileId: String) = artifacts.values.filter { it.profileId == profileId }

    override fun profileIds() = artifacts.values.map { it.profileId }.toSet()

    override fun save(artifact: RuntimeArtifact) {
        artifacts[artifact.profileId to artifact.path] = artifact
    }

    override fun delete(
        profileId: String,
        path: String,
    ) {
        artifacts.remove(profileId to path)
    }
}
