package io.github.ouse.deskkeys;

// One token per focused window. No keystrokes or input history cross this boundary.
interface IKeyRoute {
    boolean setRoute(IBinder owner, int mode, int displayId);
}
