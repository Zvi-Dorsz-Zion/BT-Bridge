package com.btbridge.inject;

import android.os.ParcelFileDescriptor;
import android.system.Os;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * Whether the other end of a connection inside the phone is in this process. Android doesn't tell who opened it, but the app's own
 * connections are among its open files, and there each one tells its port.
 */
final class Own {
    private Own() { }

    static boolean has(int port) {
        String[] all = new File("/proc/self/fd").list();
        if (all == null) return false;
        // The newest are the last, and it was opened just now.
        java.util.Arrays.sort(all, (a, b) -> a.length() != b.length() ? b.length() - a.length() : b.compareTo(a));
        for (String f : all) {
            try {
                if (!Os.readlink("/proc/self/fd/" + f).startsWith("socket:")) continue;
                // A copy: closing it doesn't close the app's own.
                try (ParcelFileDescriptor p = ParcelFileDescriptor.fromFd(Integer.parseInt(f))) {
                    SocketAddress a = Os.getsockname(p.getFileDescriptor());
                    if (a instanceof InetSocketAddress && ((InetSocketAddress) a).getPort() == port && ((InetSocketAddress) a).getAddress().isLoopbackAddress()) return true;
                }
            } catch (Exception ignored) {
                // Closed meanwhile, or another kind of socket.
            }
        }
        return false;
    }
}
