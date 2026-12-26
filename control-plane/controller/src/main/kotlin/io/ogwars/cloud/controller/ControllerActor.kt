package io.ogwars.cloud.controller

import io.ogwars.cloud.domain.audit.Actor

/** Who the controller's own events name when nobody asked for them. */
internal val CONTROLLER = Actor.system("controller")
