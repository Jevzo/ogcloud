package io.ogwars.cloud.sdk;

// Java, since a Kotlin enum names a Kotlin type that OgCloud's plugins relocate (D-0333).
public enum ServerState {
    REQUESTED,
    PREPARING,
    STARTING,
    RUNNING,
    DRAINING,
    STOPPING,
    STOPPED
}
