package dev.victor.launcher;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Runs as the shell user (app_process, started through Shizuku), which may read and change the recents list:
 * `list` prints "taskId package" per task of the recents screen, most recent first; `remove <taskId>...` closes tasks;
 * `snapshot <taskId>` writes the task's last frame.
 */
public final class Tasks {
    public static void main(String[] args) throws Exception {
        Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        if (args[0].equals("remove")) {
            Method remove = atm.getClass().getMethod("removeTask", int.class);
            for (int i = 1; i < args.length; i++) remove.invoke(atm, Integer.parseInt(args[i]));
            return;
        }
        if (args[0].equals("snapshot")) {
            snapshot(atm, Integer.parseInt(args[1]));
            return;
        }
        // The same query the system's recents screen makes (2 = RECENT_IGNORE_UNAVAILABLE), for user 0.
        Object slice = atm.getClass().getMethod("getRecentTasks", int.class, int.class, int.class).invoke(atm, 100, 2, 0);
        @SuppressWarnings("unchecked")
        List<ActivityManager.RecentTaskInfo> tasks = (List<ActivityManager.RecentTaskInfo>)
                slice.getClass().getMethod("getList").invoke(slice);
        for (ActivityManager.RecentTaskInfo t : tasks) {
            ComponentName c = t.baseIntent.getComponent() != null ? t.baseIntent.getComponent() : t.baseActivity;
            if (c != null) System.out.println(t.taskId + " " + c.getPackageName());
        }
    }

    /**
     * Writes the task's last frame, the picture the recents screen shows, as a JPEG. Android 17 moved it to a
     * snapshot manager (task, 0, 1 = high / 2 = low resolution); before, getTaskSnapshot's trailing booleans changed across
     * versions: the first is always isLowResolution, any later one takeSnapshotIfNeeded.
     */
    private static void snapshot(Object atm, int taskId) throws Exception {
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
        if (shot == null) return;
        Bitmap frame;
        try { // Android 17 no longer hands out the buffer itself
            frame = (Bitmap) shot.getClass().getMethod("wrapToBitmap").invoke(shot);
        } catch (NoSuchMethodException e) {
            HardwareBuffer buffer = (HardwareBuffer) shot.getClass().getMethod("getHardwareBuffer").invoke(shot);
            ColorSpace space = (ColorSpace) shot.getClass().getMethod("getColorSpace").invoke(shot);
            frame = Bitmap.wrapHardwareBuffer(buffer, space);
        }
        if (frame == null) return;
        frame.compress(Bitmap.CompressFormat.JPEG, 85, System.out);
        System.out.flush();
    }
}
