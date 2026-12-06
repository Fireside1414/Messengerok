package app.hushmessenger.extension;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeProvider;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Liquid glass UI (#liquid_glass). Gives Messenger's floating tab bar pill, chat top bar, floating composer capsule,
 * floating message menu and pop-up dialogs/sheets an iOS 26 Liquid Glass look on Android 12+: live vibrancy-boosted
 * backdrop blur, translucent glass tint, soft specular inner sheen and a directional luminous rim.
 *
 * <p>Everything stays reversible: turning the switch off, pausing HushMessenger or entering safe mode restores the
 * original backgrounds, outlines and padding without leaving modified views behind.
 */
public final class LiquidGlass {
    static final String KEY = "liquid_glass";
    /** Glass intensity style: one of [STYLES]. Nothing saved means [BALANCED]. */
    static final String STYLE = "liquid_glass_style";
    static final String FROSTED = "frosted";
    static final String BALANCED = "balanced";
    static final String CLEAR = "clear";
    static final String[] STYLES = {FROSTED, BALANCED, CLEAR};

    /** Chat activities whose bars are handled by IosBars rather than the Home screen watcher. */
    private static final String CHAT_ACTIVITY = "com.facebook.messaging.msys.thread.fragment.MsysThreadViewActivity";
    private static final String BUSINESS_CHAT_ACTIVITY = "com.facebook.orca.threadview.ThreadViewActivity";

    /** Minimum time between full Home view walks while Messenger lays out continuously. */
    static final long LOOK_MS = 350;
    private static final int PILL_SEARCH_LIMIT = 48;
    private static final float SATURATION = 1.18f;

    /** Whether the device supports GPU RenderEffect blurs. Tests swap this. */
    static java.util.function.BooleanSupplier blurs = () -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    /** Clock used to throttle Home view walks. Tests swap this. */
    static java.util.function.LongSupplier clock = android.os.SystemClock::uptimeMillis;

    private static Application watching;
    private static Application.ActivityLifecycleCallbacks screens;
    private static final Set<View> watched = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<View, HomeInstall> homeInstalls = new WeakHashMap<>();
    private static final Map<View, Long> lastLook = new WeakHashMap<>();

    private LiquidGlass() {}

    static void resetForTests() {
        if (watching != null && screens != null) watching.unregisterActivityLifecycleCallbacks(screens);
        watching = null;
        screens = null;
        watched.clear();
        homeInstalls.clear();
        lastLook.clear();
        blurs = () -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
        clock = android.os.SystemClock::uptimeMillis;
    }

    /** Whether Liquid glass is enabled and runnable right now, without updating last-active telemetry. */
    static boolean wanted() {
        return blurs.getAsBoolean() && Settings.wouldUse(KEY);
    }

    /** Whether Liquid glass is enabled and runnable right now, recording an active use. */
    static boolean active() {
        return blurs.getAsBoolean() && Settings.enabled(KEY);
    }

    /** Selected glass style, or [BALANCED] when unset or unknown. */
    static String picked() {
        String saved = Settings.preferences == null ? null : Settings.preferences.getString(STYLE, null);
        for (String style : STYLES) if (style.equals(saved)) return style;
        return BALANCED;
    }

    /** Visual parameters for each glass intensity preset. */
    static final class Spec {
        final int blurDp;
        final int barTintAlpha;
        final int pillTintAlpha;
        final int cardTintAlpha;
        final int sheenTopLight, sheenTopDark;
        final int sheenBottomLight, sheenBottomDark;
        final int rimTopLight, rimTopDark;
        final int rimMidLight, rimMidDark;
        final int rimBottomLight, rimBottomDark;

        private Spec(int blurDp, int barTintAlpha, int pillTintAlpha, int cardTintAlpha,
                     int sheenTopLight, int sheenTopDark, int sheenBottomLight, int sheenBottomDark,
                     int rimTopLight, int rimTopDark, int rimMidLight, int rimMidDark,
                     int rimBottomLight, int rimBottomDark) {
            this.blurDp = blurDp;
            this.barTintAlpha = barTintAlpha;
            this.pillTintAlpha = pillTintAlpha;
            this.cardTintAlpha = cardTintAlpha;
            this.sheenTopLight = sheenTopLight;
            this.sheenTopDark = sheenTopDark;
            this.sheenBottomLight = sheenBottomLight;
            this.sheenBottomDark = sheenBottomDark;
            this.rimTopLight = rimTopLight;
            this.rimTopDark = rimTopDark;
            this.rimMidLight = rimMidLight;
            this.rimMidDark = rimMidDark;
            this.rimBottomLight = rimBottomLight;
            this.rimBottomDark = rimBottomDark;
        }
    }

    private static final Spec SPEC_FROSTED = new Spec(
        28, 0xB8, 0xAE, 0xBC,
        0x2E, 0x1A, 0x12, 0x0A,
        0xCC, 0x52, 0x38, 0x18, 0x6E, 0x2A
    );
    private static final Spec SPEC_BALANCED = new Spec(
        24, 0x8E, 0x7E, 0x98,
        0x3C, 0x22, 0x18, 0x0E,
        0xE0, 0x64, 0x42, 0x1E, 0x80, 0x34
    );
    private static final Spec SPEC_CLEAR = new Spec(
        18, 0x58, 0x4A, 0x68,
        0x48, 0x2A, 0x1E, 0x12,
        0xEE, 0x78, 0x50, 0x24, 0x96, 0x40
    );

    static Spec spec() {
        return specFor(picked());
    }

    static Spec specFor(String style) {
        if (FROSTED.equals(style)) return SPEC_FROSTED;
        if (CLEAR.equals(style)) return SPEC_CLEAR;
        return SPEC_BALANCED;
    }

    /** Registers lifecycle callbacks on Messenger's Application so the Home floating tab bar gets Liquid glass. */
    static void register(Application app) {
        if (app == null || watching != null) return;
        screens = new Screens();
        watching = app;
        app.registerActivityLifecycleCallbacks(screens);
    }

    private static final class Screens implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityResumed(Activity activity) { screenShown(activity); }
        @Override public void onActivityCreated(Activity activity, Bundle state) {}
        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityPaused(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {}
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
        @Override public void onActivityDestroyed(Activity activity) {}
    }

    /** Watches a Messenger activity's content root for the floating tab bar. */
    static void screenShown(Activity activity) {
        try {
            if (activity == null || InvisibleButtons.ours(activity) || isChatOnlyActivity(activity)) return;
            if (activity.getWindow() == null) return;
            View content = activity.findViewById(android.R.id.content);
            View root = content != null ? content : activity.getWindow().peekDecorView();
            if (root == null) return;
            watchHome(root);
            if (root.isAttachedToWindow()) lookHome(root, true);
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't watch Messenger's home screen for Liquid glass", error);
        }
    }

    private static boolean isChatOnlyActivity(Activity activity) {
        String name = activity.getClass().getName();
        return CHAT_ACTIVITY.equals(name) || BUSINESS_CHAT_ACTIVITY.equals(name);
    }

    static void watchHome(View root) {
        if (!watched.add(root)) return;
        ViewTreeObserver.OnGlobalLayoutListener onLayout = () -> lookHome(root, false);
        ViewTreeObserver.OnScrollChangedListener onScroll = () -> redrawHome(root);
        ViewTreeObserver.OnPreDrawListener onDraw = () -> {
            upkeepHome(root);
            return true;
        };
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View attached) {
                listen(attached.getViewTreeObserver(), onLayout, onScroll, onDraw);
                lookHome(attached, true);
            }

            @Override public void onViewDetachedFromWindow(View detached) {
                ViewTreeObserver observer = detached.getViewTreeObserver();
                observer.removeOnGlobalLayoutListener(onLayout);
                observer.removeOnScrollChangedListener(onScroll);
                observer.removeOnPreDrawListener(onDraw);
                restoreHome(detached);
            }
        });
        if (root.isAttachedToWindow()) listen(root.getViewTreeObserver(), onLayout, onScroll, onDraw);
    }

    private static void listen(ViewTreeObserver observer, ViewTreeObserver.OnGlobalLayoutListener onLayout,
                               ViewTreeObserver.OnScrollChangedListener onScroll, ViewTreeObserver.OnPreDrawListener onDraw) {
        observer.addOnGlobalLayoutListener(onLayout);
        observer.addOnScrollChangedListener(onScroll);
        observer.addOnPreDrawListener(onDraw);
    }

    /** Looks for the Home screen's bottom tab bar and installs a live glass surface on its floating pill. */
    static void lookHome(View root, boolean now) {
        try {
            if (!(root instanceof ViewGroup)) return;
            if (!wanted()) {
                restoreHome(root);
                return;
            }
            long at = clock.getAsLong();
            Long last = lastLook.get(root);
            if (!now && last != null && at - last < LOOK_MS && homeInstalls.containsKey(root)) return;
            lastLook.put(root, at);

            ViewGroup frame = (ViewGroup) root;
            HomeTarget target = findHomeTarget(frame);
            if (target == null) {
                restoreHome(root);
                return;
            }
            if (installHome(root, target)) Settings.enabled(KEY);
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't apply Liquid glass to the tab bar", error);
        }
    }

    static void redrawHome(View root) {
        HomeInstall had = homeInstalls.get(root);
        if (had != null && had.pill != null && had.pill.isAttachedToWindow()) had.pill.invalidate();
    }

    static void upkeepHome(View root) {
        HomeInstall had = homeInstalls.get(root);
        if (had == null || had.broken) return;
        try {
            if (!wanted()) {
                restoreHome(root);
                return;
            }
            if (!had.alive()) return;
            applyPillGlass(had.pill, had.pages, had.pillCornerRadius, had.floating);
        } catch (Throwable error) {
            had.broken = true;
            Settings.hookFailedPrivately(KEY, "Can't keep Liquid glass on the tab bar", error);
        }
    }

    static void restoreHome(View root) {
        HomeInstall had = homeInstalls.remove(root);
        if (had == null || had.pill == null) return;
        Drawable now = had.pill.getBackground();
        if (now instanceof GlassSurface) {
            had.pill.setBackground(((GlassSurface) now).own);
        }
        if (had.outlineProvider != null || had.pill.getOutlineProvider() != ViewOutlineProvider.BACKGROUND) {
            had.pill.setOutlineProvider(had.outlineProvider);
        }
        had.pill.setClipToOutline(had.clipToOutline);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            had.pill.setOutlineAmbientShadowColor(had.ambientShadow);
            had.pill.setOutlineSpotShadowColor(had.spotShadow);
        }
    }

    /** Home screen bottom bar pill + the pages container behind it. */
    static final class HomeTarget {
        final View pill;
        final View pages;
        final float cornerRadius;
        final boolean floating;

        HomeTarget(View pill, View pages, float cornerRadius, boolean floating) {
            this.pill = pill;
            this.pages = pages;
            this.cornerRadius = cornerRadius;
            this.floating = floating;
        }
    }

    private static final class HomeInstall {
        final View pill;
        final View pages;
        final float pillCornerRadius;
        final boolean floating;
        final ViewOutlineProvider outlineProvider;
        final boolean clipToOutline;
        final int ambientShadow, spotShadow;
        boolean broken;

        HomeInstall(HomeTarget target) {
            this.pill = target.pill;
            this.pages = target.pages;
            this.pillCornerRadius = target.cornerRadius;
            this.floating = target.floating;
            this.outlineProvider = pill.getOutlineProvider();
            this.clipToOutline = pill.getClipToOutline();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                this.ambientShadow = pill.getOutlineAmbientShadowColor();
                this.spotShadow = pill.getOutlineSpotShadowColor();
            } else {
                this.ambientShadow = 0;
                this.spotShadow = 0;
            }
        }

        boolean holds(HomeTarget target) {
            return pill == target.pill && pages == target.pages && floating == target.floating
                && Math.abs(pillCornerRadius - target.cornerRadius) < 1f;
        }

        boolean alive() {
            return pill.getParent() != null && pill.isShown() && pages.getParent() != null;
        }
    }

    private static boolean installHome(View root, HomeTarget target) {
        HomeInstall had = homeInstalls.get(root);
        if (had != null && had.holds(target)) {
            applyPillGlass(target.pill, target.pages, target.cornerRadius, target.floating);
            return true;
        }
        if (had != null) restoreHome(root);
        HomeInstall install = new HomeInstall(target);
        homeInstalls.put(root, install);
        applyPillGlass(target.pill, target.pages, target.cornerRadius, target.floating);
        return true;
    }

    static HomeTarget findHomeTarget(ViewGroup frame) {
        View bar = TabFollow.bar(frame);
        List<View> pagesList = TabFollow.pages(frame);
        if (bar == null || pagesList.isEmpty()) return null;
        View pages = largestPage(pagesList);
        if (pages == null || pages.getWidth() <= 0 || pages.getHeight() <= 0) return null;

        View pill = findFloatingPillView(frame, bar);
        if (pill != null) {
            float radius = pillCornerRadius(pill);
            return new HomeTarget(pill, pages, radius, true);
        }
        // Regular non-floating overlay bar: frost only if pages extend behind it.
        if (bar.getWidth() > 0 && bar.getHeight() > 0 && TabFollow.box(frame, pages).bottom > TabFollow.box(frame, bar).top) {
            return new HomeTarget(bar, pages, 0f, false);
        }
        return null;
    }

    private static View largestPage(List<View> pages) {
        View best = null;
        int bestArea = 0;
        for (View v : pages) {
            if (v.getVisibility() != View.VISIBLE) continue;
            int area = v.getWidth() * v.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = v;
            }
        }
        return best;
    }

    /** Finds the rounded floating pill view inside [bar], or null when [bar] is a plain full-width bar. */
    static View findFloatingPillView(ViewGroup frame, View bar) {
        int frameWidth = frame.getWidth();
        ArrayDeque<View> queue = new ArrayDeque<>();
        queue.add(bar);
        for (int seen = 0; !queue.isEmpty() && seen < PILL_SEARCH_LIMIT; seen++) {
            View candidate = queue.poll();
            if (candidate.getVisibility() != View.VISIBLE || candidate.getWidth() <= 0 || candidate.getHeight() <= 0) continue;
            Drawable bg = candidate.getBackground();
            Drawable rawBg = bg instanceof GlassSurface ? ((GlassSurface) bg).own : bg;
            if (rawBg instanceof GradientDrawable && isRounded((GradientDrawable) rawBg)
                    && candidate.getWidth() < frameWidth * 0.98f) {
                return candidate;
            }
            AccessibilityNodeProvider provider = candidate.getAccessibilityNodeProvider();
            if (provider != null && candidate.getWidth() < frameWidth * 0.96f && candidate.getHeight() > 0) {
                return candidate;
            }
            if (candidate instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) candidate;
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
        }
        return null;
    }

    private static boolean isRounded(GradientDrawable drawable) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && drawable.getCornerRadius() > 0f) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            float[] radii = drawable.getCornerRadii();
            if (radii != null) for (float r : radii) if (r > 0f) return true;
        }
        return false;
    }

    private static float pillCornerRadius(View pill) {
        Drawable bg = pill.getBackground();
        Drawable raw = bg instanceof GlassSurface ? ((GlassSurface) bg).own : bg;
        if (raw instanceof GradientDrawable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            float r = ((GradientDrawable) raw).getCornerRadius();
            if (r > 0f) return r;
        }
        return pill.getHeight() / 2f;
    }

    private static void applyPillGlass(View pill, View pages, float cornerRadius, boolean floating) {
        if (!blurs.getAsBoolean() || pill == null) return;
        Drawable now = pill.getBackground();
        Spec spec = spec();
        boolean light = isLightContext(pill, now);
        if (now instanceof GlassSurface) {
            GlassSurface existing = (GlassSurface) now;
            if (existing.matches(light, spec, cornerRadius)) return;
            now = existing.own;
        }
        float density = density(pill.getContext());
        float radiusPx = Math.max(1f, spec.blurDp * density);
        Integer fallback = solidOrTintedBase(pages, now, light);
        BackdropBlurDrawable backdrop = new BackdropBlurDrawable(pages, pill, radiusPx, fallback, cornerRadius, light);
        int tint = tintColor(light, floating ? spec.pillTintAlpha : spec.barTintAlpha, ownColor(now));
        GlassSurface surface = new GlassSurface(backdrop, now, tint, cornerRadius, light, spec, density, floating, false);
        pill.setBackground(surface);
        if (floating && cornerRadius > 0f) {
            pill.setClipToOutline(true);
            pill.setOutlineProvider(new PillOutlineProvider(cornerRadius));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                int shadow = light ? 0x1A000000 : 0x3A000000;
                pill.setOutlineAmbientShadowColor(shadow);
                pill.setOutlineSpotShadowColor(shadow);
            }
        }
    }

    /** Creates a Liquid glass drawable for a chat bar (top bar or floating composer capsule). */
    static Drawable chatBarGlass(View bar, View list, Drawable own, float cornerRadius, boolean floatingCapsule,
                                 boolean topEdgeRim, boolean bottomEdgeRim, int insetX, int insetY) {
        boolean light = MaterialYouTheme.chatIsLight();
        Spec spec = spec();
        float density = density(bar.getContext());
        float radiusPx = Math.max(1f, spec.blurDp * density);
        Integer base = solidColor(own);
        BackdropBlurDrawable backdrop = new BackdropBlurDrawable(list, bar, radiusPx, base, cornerRadius, light, insetX, insetY);
        int tint = tintColor(light, floatingCapsule ? spec.pillTintAlpha : spec.barTintAlpha, ownColor(own));
        return new GlassSurface(backdrop, own, tint, cornerRadius, light, spec, density,
            floatingCapsule, !floatingCapsule, topEdgeRim, bottomEdgeRim, insetX, insetY);
    }

    /** Computes safe capsule insets for [bar] without cutting into any visible child view. */
    static int[] capsuleInsets(View bar, float density) {
        int targetX = Math.round(8f * density);
        int targetY = Math.round(4f * density);
        if (!(bar instanceof ViewGroup) || bar.getWidth() <= 0 || bar.getHeight() <= 0) {
            return new int[] {targetX, targetY};
        }
        ViewGroup group = (ViewGroup) bar;
        int minLeft = targetX, minRight = targetX, minTop = targetY, minBottom = targetY;
        boolean hasChild = false;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() <= 0 || child.getHeight() <= 0) continue;
            hasChild = true;
            minLeft = Math.min(minLeft, Math.max(0, child.getLeft()));
            minRight = Math.min(minRight, Math.max(0, bar.getWidth() - child.getRight()));
            minTop = Math.min(minTop, Math.max(0, child.getTop()));
            minBottom = Math.min(minBottom, Math.max(0, bar.getHeight() - child.getBottom()));
        }
        if (!hasChild) return new int[] {targetX, targetY};
        return new int[] {Math.min(minLeft, minRight), Math.min(minTop, minBottom)};
    }

    /** Creates a Liquid glass card background for FloatingMenu or dialogs. */
    static Drawable cardGlass(View card, View backdropSource, float cornerRadius, boolean light) {
        Spec spec = spec();
        float density = density(card.getContext());
        float radiusPx = Math.max(1f, spec.blurDp * density);
        BackdropBlurDrawable backdrop = backdropSource != null && blurs.getAsBoolean()
            ? new BackdropBlurDrawable(backdropSource, card, radiusPx, null, cornerRadius, light)
            : null;
        int tint = tintColor(light, spec.cardTintAlpha, ChatDialogs.surface(light));
        return new GlassSurface(backdrop, null, tint, cornerRadius, light, spec, density, true, false);
    }

    /** Applies Liquid glass specular rim and translucent tint to a standard dialog card. */
    static Drawable dialogCardGlass(Context context, float cornerRadius, boolean light, boolean withBlurBehind) {
        Spec spec = spec();
        float density = density(context);
        int alpha = withBlurBehind ? spec.cardTintAlpha : 0xF2;
        int tint = tintColor(light, alpha, ChatDialogs.surface(light));
        return new GlassSurface(null, null, tint, cornerRadius, light, spec, density, true, false);
    }

    /** Upgrades rounded popup/sheet containers inside a Messenger dialog with a subtle Liquid glass surface. */
    static void dressDialogWindow(android.app.Dialog dialog, android.view.Window window) {
        if (dialog == null || window == null || !wanted()) return;
        View decor = window.peekDecorView();
        if (!(decor instanceof ViewGroup)) return;
        float density = density(dialog.getContext());
        Spec spec = spec();
        ArrayDeque<View> queue = new ArrayDeque<>();
        queue.add(decor);
        for (int seen = 0; !queue.isEmpty() && seen < 32; seen++) {
            View view = queue.poll();
            Drawable bg = view.getBackground();
            if (bg instanceof GlassSurface || bg instanceof ChatDialogs.Frost) continue;
            if (bg instanceof GradientDrawable && isRounded((GradientDrawable) bg)) {
                float radius = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                    ? ((GradientDrawable) bg).getCornerRadius() : 20f * density;
                if (radius <= 0f) radius = 20f * density;
                boolean light = isLightContext(view, bg);
                int tint = tintColor(light, spec.cardTintAlpha, ownColor(bg));
                view.setBackground(new GlassSurface(null, bg, tint, radius, light, spec, density, true, false));
                return;
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
        }
    }

    /** See-through color modulation for Messenger's native floating pill when Liquid glass is active. */
    static int pillPaintColor(int color) {
        int alpha = Color.alpha(color);
        if (alpha == 0) return color;
        String picked = picked();
        int percent;
        if (FROSTED.equals(picked)) percent = 45;
        else if (CLEAR.equals(picked)) percent = 18;
        else percent = 30;
        // Shadow colors usually come in with low alpha; soften muddy shadows further so glass stays airy.
        if (alpha <= 0x45 && (color & 0x00FFFFFF) == 0) percent = Math.min(percent, 25);
        int nextAlpha = Math.round(alpha * percent / 100f);
        return (nextAlpha << 24) | (color & 0x00FFFFFF);
    }

    static boolean isLightContext(View view, Drawable own) {
        Integer ownColor = ownColor(own);
        if (ownColor != null && Color.alpha(ownColor) >= 0x40) {
            return luminance(ownColor) >= 140;
        }
        for (ViewParent at = view.getParent(); at instanceof View; at = at.getParent()) {
            Integer bg = solidColor(((View) at).getBackground());
            if (bg != null) return luminance(bg) >= 140;
        }
        return !SettingsTheme.nightMode(view.getResources().getConfiguration());
    }

    private static int luminance(int color) {
        return (((color >> 16) & 0xFF) * 299 + ((color >> 8) & 0xFF) * 587 + (color & 0xFF) * 114) / 1000;
    }

    static int tintColor(boolean light, int alpha, Integer baseHint) {
        int base;
        if (baseHint != null && Color.alpha(baseHint) > 0) {
            base = baseHint & 0x00FFFFFF;
        } else {
            int themeBase = MaterialYouTheme.fds(light ? 0xFFF2F5FA : 0xFF16191F);
            base = themeBase & 0x00FFFFFF;
        }
        // Subtle icy/obsidian lift so the glass tint stays clean rather than muddy.
        if (light) {
            int r = Math.min(255, ((base >> 16) & 0xFF) + 12);
            int g = Math.min(255, ((base >> 8) & 0xFF) + 14);
            int b = Math.min(255, (base & 0xFF) + 18);
            base = (r << 16) | (g << 8) | b;
        }
        return (alpha << 24) | base;
    }

    private static Integer ownColor(Drawable own) {
        if (own instanceof ColorDrawable) return ((ColorDrawable) own).getColor();
        if (own instanceof GradientDrawable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            android.content.res.ColorStateList list = ((GradientDrawable) own).getColor();
            if (list != null) return list.getDefaultColor();
        }
        return null;
    }

    private static Integer solidColor(Drawable d) {
        if (d instanceof ColorDrawable) {
            int c = ((ColorDrawable) d).getColor();
            return Color.alpha(c) == 0xFF ? c : null;
        }
        return null;
    }

    private static Integer solidOrTintedBase(View pages, Drawable own, boolean light) {
        for (ViewParent at = pages.getParent(); at instanceof View; at = at.getParent()) {
            Integer c = solidColor(((View) at).getBackground());
            if (c != null) return c;
        }
        Integer ownC = solidColor(own);
        if (ownC != null) return ownC;
        return light ? 0xFFF4F6FA : 0xFF0E1014;
    }

    private static float density(Context context) {
        if (context == null) return 1f;
        float d = context.getResources().getDisplayMetrics().density;
        return d <= 0f ? 1f : d;
    }

    @TargetApi(Build.VERSION_CODES.S)
    static RenderEffect createGlassEffect(float radius) {
        RenderEffect blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP);
        ColorMatrix matrix = new ColorMatrix();
        matrix.setSaturation(SATURATION);
        RenderEffect vibrancy = RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(matrix));
        return RenderEffect.createChainEffect(vibrancy, blur);
    }

    private static final class PillOutlineProvider extends ViewOutlineProvider {
        private final float radius;

        PillOutlineProvider(float radius) {
            this.radius = radius;
        }

        @Override public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
        }
    }

    /**
     * Live GPU-blurred backdrop of [source] clipped to an optional rounded rectangle and inset.
     */
    @TargetApi(Build.VERSION_CODES.S)
    static final class BackdropBlurDrawable extends Drawable {
        private final WeakReference<View> source, holder;
        private final RenderNode node = new RenderNode("hush-liquid-glass");
        private final float radius, cornerRadius;
        private final Integer fallback;
        private final boolean light;
        private final int insetX, insetY;
        private final Paint base = new Paint();
        private final Path clipPath = new Path();
        private final RectF box = new RectF();

        BackdropBlurDrawable(View source, View holder, float radius, Integer fallback, float cornerRadius, boolean light) {
            this(source, holder, radius, fallback, cornerRadius, light, 0, 0);
        }

        BackdropBlurDrawable(View source, View holder, float radius, Integer fallback, float cornerRadius, boolean light,
                             int insetX, int insetY) {
            this.source = new WeakReference<>(source);
            this.holder = new WeakReference<>(holder);
            this.radius = radius;
            this.fallback = fallback;
            this.cornerRadius = cornerRadius;
            this.light = light;
            this.insetX = insetX;
            this.insetY = insetY;
        }

        @Override public void draw(Canvas canvas) {
            View src = source.get(), bar = holder.get();
            Rect raw = getBounds();
            if (src == null || bar == null || raw.isEmpty()) return;
            box.set(raw.left + insetX, raw.top + insetY, raw.right - insetX, raw.bottom - insetY);
            if (box.isEmpty()) return;

            int savedClip = canvas.save();
            if (cornerRadius > 0f) {
                clipPath.reset();
                clipPath.addRoundRect(box, cornerRadius, cornerRadius, Path.Direction.CW);
                canvas.clipPath(clipPath);
            } else {
                canvas.clipRect(box);
            }

            Integer bg = IosBars.baseColour(src, fallback);
            if (bg == null) bg = light ? 0xFFF4F6FA : 0xFF0E1014;
            base.setColor(bg);
            canvas.drawRect(box, base);

            if (canvas instanceof RecordingCanvas && src.getWidth() > 0 && src.getHeight() > 0 && blurs.getAsBoolean()) {
                try {
                    int w = Math.max(1, Math.round(box.width()));
                    int h = Math.max(1, Math.round(box.height()));
                    node.setPosition(0, 0, w, h);
                    RecordingCanvas into = node.beginRecording();
                    try {
                        int[] mine = new int[2], theirs = new int[2];
                        bar.getLocationOnScreen(mine);
                        src.getLocationOnScreen(theirs);
                        into.translate(theirs[0] - mine[0] - box.left, theirs[1] - mine[1] - box.top);
                        src.draw(into);
                    } finally {
                        node.endRecording();
                    }
                    node.setRenderEffect(createGlassEffect(radius));
                    canvas.save();
                    canvas.translate(box.left, box.top);
                    ((RecordingCanvas) canvas).drawRenderNode(node);
                    canvas.restore();
                } catch (Throwable error) {
                    Settings.hookFailedPrivately(KEY, "Can't blur behind Liquid glass surface", error);
                }
            }
            canvas.restoreToCount(savedClip);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /**
     * Complete Liquid Glass surface: optional live backdrop blur, glass tint, specular inner sheen, and directional
     * luminous rim. Keeps [own] so the view can be restored verbatim.
     */
    static final class GlassSurface extends LayerDrawable {
        final Drawable own;
        private final GlassOverlay overlay;
        private final boolean light;
        private final Spec spec;
        private final float cornerRadius;

        GlassSurface(Drawable backdrop, Drawable own, int tint, float cornerRadius, boolean light, Spec spec,
                     float density, boolean fullRim, boolean edgeRims) {
            this(backdrop, own, tint, cornerRadius, light, spec, density, fullRim, edgeRims, false, false, 0, 0);
        }

        GlassSurface(Drawable backdrop, Drawable own, int tint, float cornerRadius, boolean light, Spec spec,
                     float density, boolean fullRim, boolean edgeRims, boolean topEdgeRim, boolean bottomEdgeRim,
                     int insetX, int insetY) {
            this(backdrop, own, new GlassOverlay(tint, cornerRadius, light, spec, density, fullRim, edgeRims,
                topEdgeRim, bottomEdgeRim, insetX, insetY), light, spec, cornerRadius);
        }

        private GlassSurface(Drawable backdrop, Drawable own, GlassOverlay overlay, boolean light, Spec spec, float cornerRadius) {
            super(backdrop == null ? new Drawable[] {overlay} : new Drawable[] {backdrop, overlay});
            this.own = own;
            this.overlay = overlay;
            this.light = light;
            this.spec = spec;
            this.cornerRadius = cornerRadius;
        }

        boolean matches(boolean light, Spec spec, float cornerRadius) {
            return this.light == light && this.spec == spec && Math.abs(this.cornerRadius - cornerRadius) < 1f;
        }
    }

    /**
     * Paints the Liquid Glass tint, top-and-bottom specular inner sheen, and directional luminous glass rim.
     */
    static final class GlassOverlay extends Drawable {
        private final int tint;
        private final float cornerRadius, density;
        private final boolean light, fullRim, edgeRims, topEdgeRim, bottomEdgeRim;
        private final int insetX, insetY;
        private final Spec spec;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF strokeRect = new RectF();
        private int lastWidth = -1, lastHeight = -1;

        GlassOverlay(int tint, float cornerRadius, boolean light, Spec spec, float density,
                     boolean fullRim, boolean edgeRims, boolean topEdgeRim, boolean bottomEdgeRim,
                     int insetX, int insetY) {
            this.tint = tint;
            this.cornerRadius = cornerRadius;
            this.light = light;
            this.spec = spec;
            this.density = density;
            this.fullRim = fullRim;
            this.edgeRims = edgeRims;
            this.topEdgeRim = topEdgeRim;
            this.bottomEdgeRim = bottomEdgeRim;
            this.insetX = insetX;
            this.insetY = insetY;
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(tint);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(Math.max(1f, density * 1.1f));
            edgePaint.setStrokeWidth(Math.max(1f, density * 0.9f));
            edgePaint.setColor(((light ? spec.rimTopLight : spec.rimTopDark) << 24) | 0x00FFFFFF);
        }

        @Override protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            rect.set(bounds.left + insetX, bounds.top + insetY, bounds.right - insetX, bounds.bottom - insetY);
            int w = Math.round(rect.width());
            int h = Math.round(rect.height());
            if (w <= 0 || h <= 0) return;
            if (w == lastWidth && h == lastHeight) return;
            lastWidth = w;
            lastHeight = h;

            int topSheen = ((light ? spec.sheenTopLight : spec.sheenTopDark) << 24) | 0x00FFFFFF;
            int botSheen = ((light ? spec.sheenBottomLight : spec.sheenBottomDark) << 24) | 0x00FFFFFF;
            sheenPaint.setShader(new LinearGradient(
                rect.left, rect.top, rect.left, rect.bottom,
                new int[] {topSheen, 0x00FFFFFF, 0x00FFFFFF, botSheen},
                new float[] {0f, 0.36f, 0.82f, 1f},
                Shader.TileMode.CLAMP));

            int rimTop = ((light ? spec.rimTopLight : spec.rimTopDark) << 24) | 0x00FFFFFF;
            int rimMid = ((light ? spec.rimMidLight : spec.rimMidDark) << 24) | 0x00FFFFFF;
            int rimBot = ((light ? spec.rimBottomLight : spec.rimBottomDark) << 24) | 0x00FFFFFF;
            rimPaint.setShader(new LinearGradient(
                rect.left, rect.top, rect.right * 0.35f, rect.bottom,
                new int[] {rimTop, rimMid, rimBot},
                new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP));
        }

        @Override public void draw(Canvas canvas) {
            if (rect.isEmpty()) return;
            if (cornerRadius > 0f) {
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint);
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, sheenPaint);
                if (fullRim) {
                    float half = rimPaint.getStrokeWidth() / 2f;
                    strokeRect.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half);
                    float r = Math.max(0f, cornerRadius - half);
                    canvas.drawRoundRect(strokeRect, r, r, rimPaint);
                }
            } else {
                canvas.drawRect(rect, fillPaint);
                canvas.drawRect(rect, sheenPaint);
            }
            if (edgeRims) {
                float half = edgePaint.getStrokeWidth() / 2f;
                if (topEdgeRim) canvas.drawLine(rect.left, rect.top + half, rect.right, rect.top + half, edgePaint);
                if (bottomEdgeRim) canvas.drawLine(rect.left, rect.bottom - half, rect.right, rect.bottom - half, edgePaint);
            }
        }

        @Override public void getOutline(Outline outline) {
            if (rect.isEmpty()) return;
            Rect out = new Rect(Math.round(rect.left), Math.round(rect.top), Math.round(rect.right), Math.round(rect.bottom));
            if (cornerRadius > 0f) outline.setRoundRect(out, cornerRadius);
            else outline.setRect(out);
            outline.setAlpha(Color.alpha(tint) / 255f);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
