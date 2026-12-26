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
    private var taker: String? = null

    @Synchronized
    private fun handle(exchange: HttpExchange): String? {
        val body = exchange.requestBody.readAllBytes()
        val reads = exchange.requestMethod == "GET"
        if (!reads) {
            val written = json.unmarshal(body.inputStream(), Lease::class.java)
            // As a real API server: whoever read an older version has to read again.
            if (lease != null && written.metadata.resourceVersion != version.toString()) throw StaleWrite()
            lease = written.apply { metadata.resourceVersion = (++version).toString() }
        }
        return lease?.let(json::asJson).also { if (reads) taker?.let(::take) }
    }

    /** Has [holder] write itself into the Lease right after its next read, as a replica that believes the leader is gone. */
    @Synchronized
    fun giveTo(holder: String) {
        taker = holder
    }

    private fun take(holder: String) {
        checkNotNull(lease).apply {
            metadata.resourceVersion = (++version).toString()
            spec.holderIdentity = holder
            spec.renewTime = ZonedDateTime.now()
        }
        taker = null
    }

    fun front() = ApiFront(::handle)
}
