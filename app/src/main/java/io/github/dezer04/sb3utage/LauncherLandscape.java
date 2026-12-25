package io.github.dezer04.sb3utage;

/**
 * The start screen a restarting game passes through (GameActivity.restart): the same screen, landscape by its manifest
 * entry. The system lays out the first frame by the manifest, so a request in onCreate came too late there: with the
 * phone's rotation locked upright the page stood in portrait for a moment, sideways to the game before and after it.
 */
public final class LauncherLandscape extends LauncherActivity {
}
