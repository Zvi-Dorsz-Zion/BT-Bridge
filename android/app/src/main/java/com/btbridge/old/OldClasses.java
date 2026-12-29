package com.btbridge.old;

import android.content.Context;
import android.os.Build;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;

/**
 * On Android 4.4 only: adds the classes that the app and Compose name and that came later (assets/old.dex, made by android/oldcalls).
 * From 5.0 on nothing here is read or loaded. Has to be called before anything else of the app.
 */
public final class OldClasses {
    public static void add(Context c) {
        if (Build.VERSION.SDK_INT >= 21) return;
        try {
            // One file for each install: written once, and not at every start.
            File dir = c.getDir("old", 0), dex = new File(dir, c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime + ".dex");
            File made = c.getDir("oldopt", 0);
            if (!dex.exists()) {
                clear(dir);
                clear(made);
                File part = new File(dir, "part");
                InputStream in = c.getAssets().open("old.dex");
                try {
                    OutputStream out = new FileOutputStream(part);
                    try { byte[] b = new byte[8192]; for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n); } finally { out.close(); }
                } finally { in.close(); }
                if (!part.renameTo(dex)) throw new IOException("old.dex wasn't saved");
            }
            Field f = Class.forName("dalvik.system.BaseDexClassLoader").getDeclaredField("pathList");
            f.setAccessible(true);
            Object list = f.get(c.getClassLoader());
            Method make = list.getClass().getDeclaredMethod("makeDexElements", ArrayList.class, File.class, ArrayList.class);
            make.setAccessible(true);
            ArrayList<File> files = new ArrayList<>();
            files.add(dex);
            ArrayList<IOException> bad = new ArrayList<>();
            Object[] more = (Object[]) make.invoke(null, files, made, bad);
            if (!bad.isEmpty()) throw bad.get(0);
            Field e = list.getClass().getDeclaredField("dexElements");
            e.setAccessible(true);
            Object[] had = (Object[]) e.get(list);
            Object[] all = (Object[]) Array.newInstance(had.getClass().getComponentType(), had.length + more.length);
            System.arraycopy(had, 0, all, 0, had.length);
            System.arraycopy(more, 0, all, had.length, more.length);
            e.set(list, all);
        } catch (Exception x) {
            // The app's own log doesn't exist yet. Without these classes its screens won't open, and this says why.
            Log.e("BtBridge", "old classes", x);
        }
    }

    private static void clear(File dir) {
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) f.delete();
    }
}
