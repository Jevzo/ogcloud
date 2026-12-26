package io.ogwars.cloud.sdk;

// Java, since a Kotlin enum names a Kotlin type that OgCloud's plugins relocate (D-0333).
public enum RoutingStrategy {
    LEAST_FILLED,
    MOST_FILLED,
    BALANCED,
    ROUND_ROBIN
}
