package com.aopc.setupwizard

import kotlinx.coroutines.flow.SharedFlow

/**
 * The host that watches the pointer's scroll for the lists.
 *
 * A mouse's wheel needs nothing: the framework hands it to the view under
 * the pointer as a generic motion event, and Compose's own scroll takes it.
 *
 * A touchpad's scroll needs this. The framework does not give the app a
 * scroll at all: its gesture converter puts a *finger* on the screen -- at
 * the corner, where nothing is -- and drags it, and the distance the user
 * scrolled is on the event's gesture axes. A list is not under that finger,
 * so the list does not move by itself. (The event does carry the gesture's
 * classification, so Compose's own touchpad branch would take it -- but it
 * would take it for the finger at the corner, and what is under that finger
 * is not the list.) So the activity reads the distance off the event and
 * hands it to the list that is on screen.
 */
interface ScrollHost {

    /**
     * The touchpad's scroll, as the distance the list is to move.
     *
     * A stream and not a callback: the list on screen collects it, and the
     * one that goes away stops collecting -- so a screen that is replaced
     * cannot take the next screen's list with it.
     */
    val pointerScroll: SharedFlow<Float>
}
