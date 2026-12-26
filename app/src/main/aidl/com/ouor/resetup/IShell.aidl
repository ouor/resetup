package com.ouor.resetup;

interface IShell {
    void destroy() = 16777114; // reserved by Shizuku
    /** Runs sh -c. First line of the result is the exit code, the rest is stdout and stderr. */
    String exec(String command, in ParcelFileDescriptor stdin, int timeoutSec) = 1;

    /** Current wallpaper image, or null for a live wallpaper. Shell may read it; apps may not. */
    ParcelFileDescriptor wallpaper(int which) = 2;
}
