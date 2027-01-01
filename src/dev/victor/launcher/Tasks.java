package dev.victor.launcher;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Runs as the shell user (app_process, started once through Shizuku and kept: starting one takes a second), which
 * may read and change the recents list. Reads one command per line and answers each with its length (4 bytes) and
 * its bytes: `list` gives "taskId package" lines per task of the recents screen, most recent first;
 * `snapshot <taskId>` the task's last frame as a JPEG (empty without one); `remove <taskId>...` closes tasks
 * and `put <key> <value>` sets a secure setting (empty). Ends with its input, when the launcher goes.
 */
public final class Tasks {
    public static void main(String[] args) throws Exception {
        Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        // Some GPU drivers print to stdout: the answers get their own copy of it, and stdout itself goes nowhere.
        FileDescriptor answers = Os.dup(FileDescriptor.out);
        Os.dup2(Os.open("/dev/null", OsConstants.O_WRONLY, 0), 1);
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(answers)));
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = in.readLine()) != null; ) {
            String[] a = line.split(" ");
            byte[] answer = new byte[0];
            try {
                if (a[0].equals("list")) answer = list(atm).getBytes();
                else if (a[0].equals("snapshot")) answer = snapshot(atm, Integer.parseInt(a[1]));
                else if (a[0].equals("remove")) remove(atm, a);
                else if (a[0].equals("put")) { // a secure setting
                    Runtime.getRuntime().exec(new String[]{"settings", "put", "secure", a[1], a.length > 2 ? a[2] : ""}).waitFor();
                }
            } catch (Exception e) { // an empty answer
            }
            out.writeInt(answer.length);
            out.write(answer);
            out.flush();
        }
    }

    private static String list(Object atm) throws Exception {
        // The same query the system's recents screen makes (2 = RECENT_IGNORE_UNAVAILABLE), for user 0.
        Object slice = atm.getClass().getMethod("getRecentTasks", int.class, int.class, int.class).invoke(atm, 100, 2, 0);
        @SuppressWarnings("unchecked")
        List<ActivityManager.RecentTaskInfo> tasks = (List<ActivityManager.RecentTaskInfo>)
                slice.getClass().getMethod("getList").invoke(slice);
        StringBuilder s = new StringBuilder();
        for (ActivityManager.RecentTaskInfo t : tasks) {
            ComponentName c = t.baseIntent.getComponent() != null ? t.baseIntent.getComponent() : t.baseActivity;
            if (c != null) s.append(t.taskId).append(' ').append(c.getPackageName()).append('\n');
        }
        return s.toString();
    }

    private static void remove(Object atm, String[] a) throws Exception {
        Method remove = atm.getClass().getMethod("removeTask", int.class);
        for (int i = 1; i < a.length; i++) remove.invoke(atm, Integer.parseInt(a[i]));
    }

    /**
     * The task's last frame, the picture the recents screen shows, as a JPEG. Android 17 moved it to a snapshot
     * manager (task, 0, 1 = high / 2 = low resolution); before, getTaskSnapshot's trailing booleans changed across
     * versions: the first is always isLowResolution, any later one takeSnapshotIfNeeded.
     */
    private static byte[] snapshot(Object atm, int taskId) throws Exception {
        Object shot = null;
        try {
            Object sm = atm.getClass().getMethod("getTaskSnapshotManager").invoke(atm);
            Method get = sm.getClass().getMethod("getTaskSnapshot", int.class, long.class, int.class);
            for (int res = 1; res <= 2 && shot == null; res++) shot = get.invoke(sm, taskId, 0L, res); // high, else low
        } catch (NoSuchMethodException e) {
            for (Method m : atm.getClass().getMethods()) {
                if (!m.getName().equals("getTaskSnapshot") || m.getParameterTypes()[0] != int.class) continue;
                Object[] a = new Object[m.getParameterCount()];
                a[0] = taskId;
                for (int i = 1; i < a.length; i++) a[i] = i > 1;
                shot = m.invoke(atm, a);
                break;
            }
        }
        if (shot == null) return new byte[0];
        Bitmap frame;
        try { // Android 17 no longer hands out the buffer itself
            frame = (Bitmap) shot.getClass().getMethod("wrapToBitmap").invoke(shot);
        } catch (NoSuchMethodException e) {
            HardwareBuffer buffer = (HardwareBuffer) shot.getClass().getMethod("getHardwareBuffer").invoke(shot);
            ColorSpace space = (ColorSpace) shot.getClass().getMethod("getColorSpace").invoke(shot);
            frame = Bitmap.wrapHardwareBuffer(buffer, space);
        }
        if (frame == null) return new byte[0];
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        frame.compress(Bitmap.CompressFormat.JPEG, 85, jpeg);
        return jpeg.toByteArray();
    }
}
