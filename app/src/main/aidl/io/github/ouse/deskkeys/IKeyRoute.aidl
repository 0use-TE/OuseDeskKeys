package io.github.ouse.deskkeys;

// One token per focused window. No keystrokes or input history cross this boundary.
interface IKeyRoute {
    boolean setRoute(IBinder owner, int mode, int displayId);
    // Appended for compatibility with the first release. Configured exceptions only.
    boolean configure(IBinder owner, int mode, int displayId, in int[] localShortcuts);
}
