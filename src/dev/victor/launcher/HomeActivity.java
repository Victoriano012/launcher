package dev.victor.launcher;

import android.app.Activity;
import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.transition.TransitionSet;
import android.util.SizeF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.VelocityTracker;
import android.view.animation.DecelerateInterpolator;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import rikka.shizuku.Shizuku;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The home screen: Living Sky widget, the open apps, search bar and the 8 most launched apps; focusing the bar turns
 * it into an app search.
 */
public class HomeActivity extends Activity {
    private static final ComponentName SKY = new ComponentName("dev.livingsky", "dev.livingsky.LivingSkyWidget");
    private static final String SKY_URL = "https://github.com/raulconchello/living-sky/releases/latest";
    private static final float CARD_W = 379.4f, CARD_H = 192.4f; // dp: Living Sky's fixed card
    private static final String KEY_WIDGET = "widgetId";
    private static final int HOST_ID = 1, REQ_BIND = 1;
    private static final float STRIP_X1 = 270, STRIP_Y0 = 137; // dp in the card: the daily forecast strip
    private static final int DAY_PAGES = 3;                     // of 5 days each

    static final class App {
        final ComponentName component;
        final String label, key; // key: the label as the search matches it
        final Drawable icon;

        App(LauncherActivityInfo info) {
            component = info.getComponentName();
            label = info.getLabel().toString();
            key = norm(label);
            icon = info.getIcon(0);
        }
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private java.lang.Process server; // Tasks, as the shell user; io thread only
    private DataOutputStream toServer;
    private DataInputStream fromServer;
    private static boolean switcherRestarted;
    private final List<App> results = new ArrayList<>(); // rows of the search list
    private List<App> apps = new ArrayList<>();          // all launchable apps, sorted by name
    private boolean searching, bindAsked;
    private long closedAt; // last close from the wheel
    private Map<String, List<Integer>> taskIds = new HashMap<>(); // package -> its recents tasks

    private AiSwipeLayout swipe;
    private ViewGroup content;
    private View header, spacer, bottom, usageHint;
    private FrameLayout widgetBox;
    private TextView widgetHint;
    private EditText search;
    private OpenAppsWheel wheel;
    private LinearLayout top8;
    private ListView list;

    private LauncherApps launcherApps;
    private AppWidgetManager widgets;
    private AppWidgetHost host;
    private AppWidgetHostView widgetView;

    // Shizuku hands over its binder when it (or this app) starts; without it the wheel stays empty.
    private final Shizuku.OnBinderReceivedListener onShizuku = () -> {
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) reload();
        else if (!Shizuku.shouldShowRequestPermissionRationale()) Shizuku.requestPermission(0); // not after "deny"
    };
    private final Shizuku.OnRequestPermissionResultListener onShizukuAnswer = (code, result) -> reload();
    private final Shizuku.OnBinderDeadListener onShizukuDead = this::reload;

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return results.size(); }
        @Override public Object getItem(int i) { return results.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View row, ViewGroup parent) {
            if (row == null) row = getLayoutInflater().inflate(R.layout.app_row, parent, false);
            App a = results.get(i);
            ((ImageView) row.findViewById(R.id.icon)).setImageDrawable(a.icon);
            ((TextView) row.findViewById(R.id.label)).setText(a.label);
            return row;
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false); // edge-to-edge on every API level, not only 35+
        setContentView(R.layout.home);
        swipe = findViewById(R.id.swipe);
        content = findViewById(R.id.content);
        header = findViewById(R.id.top);
        widgetBox = findViewById(R.id.widget_box);
        widgetHint = findViewById(R.id.widget_hint);
        spacer = findViewById(R.id.spacer);
        wheel = findViewById(R.id.wheel);
        search = findViewById(R.id.search);
        bottom = findViewById(R.id.bottom);
        top8 = findViewById(R.id.top8);
        usageHint = findViewById(R.id.usage_hint);
        list = findViewById(R.id.list);

        launcherApps = getSystemService(LauncherApps.class);
        widgets = AppWidgetManager.getInstance(this);
        host = new AppWidgetHost(this, HOST_ID) {
            @Override
            protected AppWidgetHostView onCreateView(Context c, int id, AppWidgetProviderInfo info) {
                return new SkyView(c);
            }
        };

        content.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return insets;
        });

        widgetBox.addOnLayoutChangeListener((v, l, t, r, b, l0, t0, r0, b0) -> {
            if (r - l != r0 - l0) v.post(this::fitWidget);
        });
        widgetHint.setOnClickListener(v -> {
            if (skyInstalled()) {
                bindAsked = false;
                setupWidget();
            } else {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SKY_URL)));
            }
        });
        usageHint.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));

        Shizuku.addBinderReceivedListenerSticky(onShizuku);
        Shizuku.addRequestPermissionResultListener(onShizukuAnswer);
        Shizuku.addBinderDeadListener(onShizukuDead);

        wheel.onOpen = this::launch;
        wheel.onClose = this::close;
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, v, pos, id) -> launch(results.get(pos)));
        search.setOnFocusChangeListener((v, focused) -> {
            if (focused) openSearch();
        });
        search.setOnEditorActionListener((v, action, event) -> {
            if (searching && !results.isEmpty()) launch(results.get(0));
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) {
                if (!searching) return;
                filter();
                if (results.size() == 1 && s.length() > 0) launch(results.get(0)); // only one match left: open it
            }
        });

        // Always registered: with no callback the system default would finish the home activity on back.
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::closeSearch);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        host.startListening();
        setupWidget();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    @Override
    protected void onStop() {
        super.onStop();
        closeSearch();
        TransitionManager.endTransitions(content); // or it would play on the way back
        host.stopListening();
        sendBroadcast(new Intent("dev.livingsky.RESET_CITY").setPackage("dev.livingsky")); // a picked city is temporary
        if (widgetView instanceof SkyView) ((SkyView) widgetView).firstDays(); // and so are later days
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        Shizuku.removeBinderReceivedListener(onShizuku);
        Shizuku.removeRequestPermissionResultListener(onShizukuAnswer);
        Shizuku.removeBinderDeadListener(onShizukuDead);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        closeSearch(); // Home pressed while already here
    }

    @Override
    public void onBackPressed() {
        closeSearch(); // API 31-32 (no OnBackInvokedDispatcher)
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == REQ_BIND) setupWidget();
    }

    // ---- Living Sky widget

    private boolean skyInstalled() {
        for (AppWidgetProviderInfo p : widgets.getInstalledProvidersForPackage(SKY.getPackageName(), null)) {
            if (SKY.equals(p.provider)) return true;
        }
        return false;
    }

    /** Shows the widget, binding it first if needed; otherwise the hint (not installed / permission refused). */
    private void setupWidget() {
        int id = getPreferences(MODE_PRIVATE).getInt(KEY_WIDGET, -1);
        AppWidgetProviderInfo info = id == -1 ? null : widgets.getAppWidgetInfo(id);
        if (info != null && widgetView != null) return;
        widgetBox.removeAllViews();
        widgetView = null;
        if (info == null) {
            boolean installed = skyInstalled();
            widgetHint.setText(installed ? "Tap to add Living Sky" : "Install Living Sky");
            widgetHint.setVisibility(View.VISIBLE);
            widgetBox.setVisibility(View.GONE);
            if (!installed) return;
            // Never bound, or dropped by the system when Living Sky was uninstalled: start from a fresh id.
            if (id != -1) host.deleteAppWidgetId(id);
            id = host.allocateAppWidgetId();
            getPreferences(MODE_PRIVATE).edit().putInt(KEY_WIDGET, id).apply();
            if (!widgets.bindAppWidgetIdIfAllowed(id, SKY)) {
                if (!bindAsked) { // once; after a refusal the hint asks again
                    bindAsked = true;
                    startActivityForResult(new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, SKY), REQ_BIND);
                }
                return;
            }
            info = widgets.getAppWidgetInfo(id);
        }
        widgetView = host.createView(this, id, info);
        widgetView.updateAppWidgetSize(new Bundle(), Collections.singletonList(new SizeF(CARD_W, CARD_H)));
        widgetBox.addView(widgetView);
        widgetHint.setVisibility(View.GONE);
        widgetBox.setVisibility(View.VISIBLE);
        fitWidget();
    }

    /**
     * Living Sky ignores the widget options: it always draws its card at CARD_W x CARD_H dp (display density),
     * centred in the host view. So the host view gets exactly that size, scaled down only on narrower screens.
     */
    private void fitWidget() {
        int boxW = widgetBox.getWidth();
        if (widgetView == null || boxW == 0) return;
        float density = getResources().getDisplayMetrics().density;
        int w = Math.round(CARD_W * density), h = Math.round(CARD_H * density);
        float scale = Math.min(1, (float) boxW / w); // native (pixel-exact) when it fits, else shrunk to the width
        widgetView.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER_HORIZONTAL));
        widgetView.setPivotX(w / 2f);
        widgetView.setPivotY(0);
        widgetView.setScaleX(scale);
        widgetView.setScaleY(scale);
        widgetBox.getLayoutParams().height = Math.round(h * scale);
        widgetBox.requestLayout();
    }

    /**
     * The Living Sky widget's view. Widgets can't take swipes, so a horizontal swipe over its day strip (Living Sky's
     * view of its pages side by side, clipped to the first) is caught here: the strip follows the finger to a page.
     */
    private class SkyView extends AppWidgetHostView {
        private final int slop = ViewConfiguration.get(HomeActivity.this).getScaledTouchSlop();
        private final DecelerateInterpolator ease = new DecelerateInterpolator();
        private VelocityTracker velocity;
        private float downX, downY, from;
        private boolean swiping;
        private View strip;

        SkyView(Context c) {
            super(c);
        }

        // The system re-applies its default padding when Living Sky is updated, cropping the card.
        @Override
        public void setPadding(int l, int t, int r, int b) {
            super.setPadding(0, 0, 0, 0);
        }

        /** The strip's view, looked up each time: an update of Living Sky may change its id or replace it. */
        private View strip() {
            try {
                String pkg = SKY.getPackageName();
                int id = getPackageManager().getResourcesForApplication(pkg).getIdentifier("strip", "id", pkg);
                return id == 0 ? null : findViewById(id);
            } catch (PackageManager.NameNotFoundException e) {
                return null;
            }
        }

        void firstDays() {
            View s = strip();
            if (s == null) return;
            s.animate().cancel();
            s.setTranslationX(0);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            float density = getResources().getDisplayMetrics().density;
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downX = e.getX();
                downY = e.getY();
                swiping = false;
                strip = e.getX() / density < STRIP_X1 && e.getY() / density > STRIP_Y0 ? strip() : null;
                if (strip != null) {
                    strip.animate().cancel();
                    from = strip.getTranslationX();
                }
                // The hourly column scrolls itself, even on a flick too fast for its list to claim in time; past
                // the first page a swipe right on the strip slides back. Neither opens the shade or the AI app.
                if (e.getX() / density >= STRIP_X1 || strip != null && from < 0) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE && strip != null && !swiping) {
                float dx = e.getX() - downX;
                if (Math.abs(dx) > slop && Math.abs(dx) > 2 * Math.abs(e.getY() - downY)
                        && (dx < 0 ? from > -last() : from < 0)) {
                    swiping = true;
                    downX = e.getX(); // the strip moves from here: no jump
                    getParent().requestDisallowInterceptTouchEvent(true);
                    velocity = VelocityTracker.obtain();
                }
            }
            return swiping;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!swiping) return super.onTouchEvent(e);
            velocity.addMovement(e);
            float page = strip.getWidth() / (float) DAY_PAGES;
            float x = Math.max(-last(), Math.min(0, from + e.getX() - downX));
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_MOVE) strip.setTranslationX(x);
            else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                // a flick goes on to the next page its way; else the nearest page
                velocity.computeCurrentVelocity(1000);
                float v = velocity.getXVelocity(), at = -x / page;
                velocity.recycle();
                swiping = false;
                int to = Math.abs(v) > 400 * getResources().getDisplayMetrics().density
                        ? (int) (v < 0 ? Math.ceil(at) : Math.floor(at)) : Math.round(at);
                strip.animate().translationX(-to * page).setDuration(220).setInterpolator(ease);
            }
            return true;
        }

        /** How far the strip slides: to its last page. */
        private float last() {
            return strip.getWidth() * (DAY_PAGES - 1f) / DAY_PAGES;
        }
    }

    // ---- Apps

    /** Reloads the app list, the top 8 and the open apps off the main thread. */
    private void reload() {
        io.execute(() -> {
            long started = System.currentTimeMillis();
            // First the AI app's last frame, for a swipe right after coming home. Not running: forgotten; Shizuku
            // down or the fetch failed: the one kept from before stays.
            Map<String, List<Integer>> found = recents();
            String ai = AiSwipeLayout.lastUsed(this);
            if (found != null && ai != null) {
                Bitmap aiScreen = found.containsKey(ai) ? snapshot(found.get(ai).get(0)) : null;
                if (aiScreen != null || !found.containsKey(ai)) runOnUiThread(() -> swipe.setScreen(ai, aiScreen));
            }
            Map<String, List<Integer>> tasks = found != null ? found : new LinkedHashMap<>();
            List<App> all = new ArrayList<>();
            Map<String, App> byPackage = new HashMap<>();
            for (LauncherActivityInfo info : launcherApps.getActivityList(null, Process.myUserHandle())) {
                String pkg = info.getComponentName().getPackageName();
                if (pkg.equals(getPackageName())) continue;
                App a = new App(info);
                all.add(a);
                byPackage.putIfAbsent(pkg, a);
            }
            all.sort(Comparator.comparing(a -> a.key));
            boolean usageAllowed = getSystemService(AppOpsManager.class).unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName()) == AppOpsManager.MODE_ALLOWED;
            List<App> top = usageAllowed ? mostLaunched(byPackage) : null;
            List<App> open = new ArrayList<>();
            tasks.keySet().removeAll(Arrays.asList(AiSwipeLayout.PACKAGES)); // they have the swipe and their button
            for (String pkg : tasks.keySet()) if (byPackage.containsKey(pkg)) open.add(byPackage.get(pkg));
            runOnUiThread(() -> {
                apps = all;
                showTop(top);
                if (closedAt < started) { // else `open` predates a close: the wheel is right
                    taskIds = tasks;
                    wheel.setApps(open);
                }
                if (searching) filter();
            });
            restartSwitcher();
        });
    }

    /**
     * An update of this app leaves the AI switcher stopped ("crashed") though still on in Settings, until it is turned
     * off and on: done here as the shell user, once a start of this app.
     */
    private void restartSwitcher() {
        String me = new ComponentName(this, AiSwitcher.class).flattenToString();
        String on = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (switcherRestarted || AiSwitcher.running != null || on == null) return;
        List<String> others = new ArrayList<>(Arrays.asList(on.split(":")));
        if (!others.remove(me)) return;
        try {
            ask("put enabled_accessibility_services " + String.join(":", others));
            ask("put enabled_accessibility_services " + on);
            switcherRestarted = true;
        } catch (Exception ignored) { // no Shizuku
        }
    }

    /** The 8 packages with most launches in the last 7 days (a launch = resumed after a different package). */
    private List<App> mostLaunched(Map<String, App> byPackage) {
        Map<String, Integer> count = new HashMap<>();
        long now = System.currentTimeMillis();
        UsageEvents events = getSystemService(UsageStatsManager.class).queryEvents(now - 7 * 86_400_000L, now);
        UsageEvents.Event e = new UsageEvents.Event();
        String last = null;
        while (events.getNextEvent(e)) {
            if (e.getEventType() != UsageEvents.Event.ACTIVITY_RESUMED) continue;
            String pkg = e.getPackageName();
            if (!pkg.equals(last)) count.merge(pkg, 1, Integer::sum);
            last = pkg;
        }
        count.keySet().retainAll(byPackage.keySet());
        count.keySet().removeAll(Arrays.asList(AiSwipeLayout.PACKAGES));
        // Other launchers are resumed on every Home press or recents (priority < 0 is Settings' fallback home).
        for (ResolveInfo r : getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)) {
            if (r.priority >= 0) count.remove(r.activityInfo.packageName);
        }
        List<String> ranked = new ArrayList<>(count.keySet());
        ranked.sort(Comparator.comparing((String p) -> -count.get(p)).thenComparing(Comparator.<String>naturalOrder()));
        List<App> top = new ArrayList<>();
        for (String pkg : ranked.subList(0, Math.min(8, ranked.size()))) top.add(byPackage.get(pkg));
        return top;
    }

    /** The recents screen's tasks by package, most recent first; null without Shizuku. */
    private Map<String, List<Integer>> recents() {
        Map<String, List<Integer>> tasks = new LinkedHashMap<>();
        try {
            for (String line : new String(ask("list")).split("\n")) {
                String[] f = line.split(" ");
                if (f.length == 2) tasks.computeIfAbsent(f[1], k -> new ArrayList<>()).add(Integer.parseInt(f[0]));
            }
        } catch (Exception e) {
            return null;
        }
        return tasks;
    }

    /** The task's last frame, as the recents screen shows it; null without one. */
    private Bitmap snapshot(int taskId) {
        try {
            byte[] jpeg = ask("snapshot " + taskId);
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Runs a command as the shell user through Shizuku. Throws when Shizuku is not running or not allowed. Shizuku 13
     * made newProcess private; it is still the simplest way to run a command.
     */
    static java.lang.Process shell(String cmd) throws Exception {
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            throw new IllegalStateException("no Shizuku");
        }
        Method newProcess = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        return (java.lang.Process) newProcess.invoke(null, new String[]{"sh", "-c", cmd}, null, null);
    }

    /**
     * Asks {@link Tasks}, kept running as the shell user (starting it takes a second), and returns its answer. Throws
     * when Shizuku is not running or not allowed. Only on the io thread.
     */
    private byte[] ask(String command) throws Exception {
        while (true) {
            boolean fresh = server == null;
            if (fresh) {
                server = shell("CLASSPATH=" + getApplicationInfo().sourceDir + " exec app_process /system/bin "
                        + Tasks.class.getName() + " 2>/dev/null");
                toServer = new DataOutputStream(server.getOutputStream());
                fromServer = new DataInputStream(new BufferedInputStream(server.getInputStream()));
            }
            try {
                toServer.write((command + "\n").getBytes());
                toServer.flush();
                byte[] answer = new byte[fromServer.readInt()];
                fromServer.readFully(answer);
                return answer;
            } catch (IOException e) { // it died (Shizuku restarted, say): start another, once
                server.destroy();
                server = null;
                if (fresh) throw e;
            }
        }
    }

    /** 2 rows x 4 icons; null = no usage access, show the hint instead. */
    private void showTop(List<App> top) {
        usageHint.setVisibility(top == null ? View.VISIBLE : View.GONE);
        top8.setVisibility(top == null ? View.GONE : View.VISIBLE);
        top8.removeAllViews();
        if (top == null) return;
        float density = getResources().getDisplayMetrics().density;
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            for (int c = 0; c < 4; c++) {
                ImageView cell = new ImageView(this); // empty cells keep the columns aligned
                int i = r * 4 + c;
                if (i < top.size()) {
                    App a = top.get(i);
                    cell.setImageDrawable(a.icon);
                    cell.setContentDescription(a.label);
                    cell.setOnClickListener(v -> launch(a));
                }
                row.addView(cell, new LinearLayout.LayoutParams(0, Math.round(56 * density), 1));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = lp.bottomMargin = Math.round(10 * density);
            top8.addView(row, lp);
        }
    }

    private void launch(App a) {
        launcherApps.startMainActivity(a.component, Process.myUserHandle(), null, null);
        closeSearch();
    }

    /** Removes the app's tasks from the recents list, as swiping them away there does. */
    private void close(App a) {
        closedAt = System.currentTimeMillis();
        List<Integer> ids = taskIds.remove(a.component.getPackageName());
        if (ids == null) return;
        StringBuilder args = new StringBuilder("remove");
        for (int id : ids) args.append(' ').append(id);
        io.execute(() -> {
            try {
                ask(args.toString());
            } catch (Exception ignored) { // Shizuku stopped meanwhile: the next reload shows the truth
            }
        });
    }

    // ---- Search

    /** Lower case, accents stripped. */
    private static String norm(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    private void filter() {
        String q = norm(search.getText().toString().trim());
        results.clear();
        for (App a : apps) if (a.key.startsWith(q)) results.add(a);
        for (App a : apps) if (a.key.indexOf(q) > 0) results.add(a); // contains, but not as a prefix
        adapter.notifyDataSetChanged();
        list.setSelection(0);
    }

    private void openSearch() {
        if (searching) return;
        searching = true;
        swipe.swipeEnabled = false;
        filter();
        setSearchLayout(true);
        getSystemService(InputMethodManager.class).showSoftInput(search, 0);
    }

    private void closeSearch() {
        if (!searching) return;
        searching = false;
        swipe.swipeEnabled = true;
        search.setText("");
        content.requestFocus(); // takes the focus off the search bar
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        setSearchLayout(false);
    }

    private void setSearchLayout(boolean on) {
        TransitionManager.beginDelayedTransition(content,
                new AutoTransition().setOrdering(TransitionSet.ORDERING_TOGETHER).setDuration(200));
        int home = on ? View.GONE : View.VISIBLE;
        header.setVisibility(home);
        spacer.setVisibility(home);
        bottom.setVisibility(home);
        list.setVisibility(on ? View.VISIBLE : View.GONE);
    }
}
