package io.ogwars.cloud.controller

import com.sun.net.httpserver.HttpExchange
import io.fabric8.kubernetes.api.model.coordination.v1.Lease
import io.fabric8.kubernetes.client.utils.KubernetesSerialization
import java.time.ZonedDateTime

/** An API server that knows one Lease, behind a front of its own per client, so one client alone can lose it. */
class LeaseApi {
    private val json = KubernetesSerialization()
    private var lease: Lease? = null
    private var version = 0

    @Synchronized
    private fun handle(exchange: HttpExchange): String? {
        val body = exchange.requestBody.readAllBytes()
        if (exchange.requestMethod != "GET") {
            lease =
                json.unmarshal(body.inputStream(), Lease::class.java).apply {
                    metadata.resourceVersion = (++version).toString()
                }
        }
        return lease?.let(json::asJson)
    }

    /** Writes [holder] into the Lease, as a replica does that believes the leader is gone. */
    @Synchronized
    fun giveTo(holder: String) {
        checkNotNull(lease).apply {
            metadata.resourceVersion = (++version).toString()
            spec.holderIdentity = holder
            spec.renewTime = ZonedDateTime.now()
        }
    }

    fun front() = ApiFront(::handle)
}
