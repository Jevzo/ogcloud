package io.ogwars.cloud.controller.health

/** For tests whose schema is migrated from the start. */
val OPEN_SCHEMA_GATE =
    SchemaGate { work ->
        work()
        AutoCloseable {}
    }
