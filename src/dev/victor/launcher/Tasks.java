package dev.victor.launcher;

import android.app.ActivityManager;
import android.content.ComponentName;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Runs as the shell user (app_process, started through Shizuku), which may read and change the recents list:
 * `list` prints "taskId package" per task of the recents screen, most recent first; `remove <taskId>...` closes tasks.
 */
public final class Tasks {
    public static void main(String[] args) throws Exception {
        Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        if (args[0].equals("remove")) {
            Method remove = atm.getClass().getMethod("removeTask", int.class);
            for (int i = 1; i < args.length; i++) remove.invoke(atm, Integer.parseInt(args[i]));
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
}
