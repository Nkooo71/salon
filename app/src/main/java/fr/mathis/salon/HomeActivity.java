package fr.mathis.salon;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.ExifInterface;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Salon : un écran d'accueil Android TV réduit au strict minimum, façon Apple TV.
 *
 * Une photo plein écran qui change toute seule, un dock en verre avec les applis favorites,
 * les sources (HDMI, TV) juste en dessous. Une seule activité, aucune dépendance.
 *
 * Les photos viennent du dossier perso de l'appli s'il en contient ; sinon de la photo du jour
 * de Bing, téléchargée au plus quelques fois par jour. C'est le seul accès réseau de Salon.
 */
public class HomeActivity extends Activity {

    /** Épinglées au tout premier lancement si elles sont installées, dans cet ordre. */
    private static final String[] STREAMING = {
            "com.netflix.ninja",                  // Netflix
            "com.disney.disneyplus",              // Disney+
            "com.amazon.amazonvideo.livingroom",  // Prime Video
            "com.google.android.youtube.tv",      // YouTube
            "com.canal.android.canal",            // Canal+
            "com.apple.atve.androidtv.appletv",   // Apple TV
            "com.wbd.stream",                     // Max
            "com.cbs.ott",                        // Paramount+
            "tv.molotov.app",                     // Molotov
            "fr.francetv.pluzz",                  // france.tv
            "tv.arte.plus7",                      // Arte
            "com.crunchyroll.crunchyroid",        // Crunchyroll
            "com.dazn",                           // DAZN
            "com.plexapp.android",                // Plex
            "com.spotify.tv.android",             // Spotify
            "com.google.android.youtube.tvmusic", // YouTube Music
    };

    private static final int COLS = 5;                             // grille « Toutes les applis »
    private static final long ROTATION_MS = 3 * 60 * 1000L;        // une nouvelle photo toutes les 3 min
    private static final long FONDU_MS = 1200;
    private static final long BING_OK_MS = 6 * 60 * 60 * 1000L;    // photos du jour : vérifiées toutes les 6 h
    private static final long BING_RETRY_MS = 15 * 60 * 1000L;     // après un échec, on réessaie 15 min plus tard
    private static final int BING_MAX = 10;                        // photos du jour gardées en mémoire

    // Palette « soir au salon » : bleu nuit, halo de lampe, lin.
    private static final int NUIT_CLAIRE = 0xFF232A47;
    private static final int ENCRE = 0xFF121729;
    private static final int LIN = 0xFFF5EEE5;
    private static final int BRUME = 0xFFA9A6BC;
    private static final int LAMPE = 0xFFF2A65A;
    private static final int OMBRE = 0x99000000;
    private static final int VERRE = 0x400B0F1A;   // teinte du dock
    private static final int PILULE = 0x33FFFFFF;  // sources au repos
    private static final int VOILE = 0xE60E1220;   // fond de « Toutes les applis »

    private static final String PREFS = "salon";
    private static final String KEY_PINNED = "pinned";
    private static final String KEY_HIDDEN_SOURCES = "hidden_sources";
    private static final String KEY_BING_OK = "bing_ok";
    private static final String KEY_BING_TRY = "bing_try";
    private static final String KEY_TIP = "tip_shown";

    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final Interpolator EASE = new DecelerateInterpolator(1.5f);

    private final ExecutorService worker = Executors.newSingleThreadExecutor(); // applis
    private final ExecutorService images = Executors.newSingleThreadExecutor(); // photos
    private final ExecutorService net = Executors.newSingleThreadExecutor();    // téléchargements
    private final Handler ui = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private PackageManager pm;
    private float density;
    private int screenW, screenH;
    private int artW, artH, gap;
    private Typeface serif, sans, sansMedium;

    private FrameLayout homeLayer;
    private ScrollView allPage;
    private ImageView wallBack, wallFront;
    private GlassView glass;
    private TextView caption;
    private LinearLayout dockRow, sourcesRow, allGrid;
    private View allAppsButton, resetButton;

    private final Map<String, App> apps = new LinkedHashMap<>();
    private final List<View> homeTiles = new ArrayList<>();
    private final List<View> sourceTiles = new ArrayList<>();
    private List<String> pinned = new ArrayList<>();
    private String sourcesSignature;
    private String tvAppPackage;

    private boolean started, resumed;
    private boolean appsDirty = true;
    private boolean initialFocusDone;
    private int generation;
    private String movingPkg;
    private int swallowKeyUp = -1;
    private int wallIndex = -1;

    // ------------------------------------------------------------------ cycle de vie

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        pm = getPackageManager();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        density = dm.density;
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
        artW = dp(156);
        artH = dp(88);
        gap = dp(16);
        serif = Typeface.create("serif", Typeface.NORMAL);
        sans = Typeface.create("sans-serif", Typeface.NORMAL);
        sansMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);

        setContentView(buildLayout());

        // Une appli installée, mise à jour ou supprimée : on recharge la liste.
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addDataScheme("package");
        registerReceiver(packageReceiver, filter);
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        nextWallpaper(); // de retour à l'accueil : une nouvelle photo, en fondu
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        refreshSources(false);
        if (appsDirty) reloadApps();
        ui.removeCallbacks(rotate);
        ui.postDelayed(rotate, ROTATION_MS);
        maybeRefreshBing();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(rotate);
        if (movingPkg != null) endMove();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        // L'accueil n'est plus à l'écran : on rend la mémoire des photos à Netflix et compagnie.
        releaseWallpaper();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(packageReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        ui.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        images.shutdownNow();
        net.shutdownNow();
    }

    /** Touche Accueil : si on y était déjà, retour à la première tuile du dock. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        boolean alreadyHome = hasWindowFocus()
                && (intent.getFlags() & Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT) == 0;
        boolean wasOnAll = allPage.getVisibility() == View.VISIBLE;
        if (movingPkg != null) endMove();
        showHome(null);
        if (alreadyHome || wasOnAll) focusFirstTile();
    }

    @Override
    public void onBackPressed() {
        if (allPage.getVisibility() == View.VISIBLE) showHome(allAppsButton);
        // Sur l'accueil, Retour ne fait rien : un écran d'accueil ne se ferme pas.
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        int action = event.getAction();

        if (action == KeyEvent.ACTION_UP && code == swallowKeyUp) {
            swallowKeyUp = -1;
            return true;
        }

        // Mode rangement : gauche/droite déplacent la tuile dans le dock, OK ou Retour valident.
        if (movingPkg != null) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (action == KeyEvent.ACTION_DOWN) moveBy(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (action == KeyEvent.ACTION_DOWN) moveBy(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                case KeyEvent.KEYCODE_BACK:
                    if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        endMove();
                        swallowKeyUp = code;
                    }
                    return true;
                default:
                    break;
            }
        }

        // Touche Menu (si la télécommande en a une) = appui long sur OK.
        if (code == KeyEvent.KEYCODE_MENU && action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            View focused = getCurrentFocus();
            if (focused != null && focused.isLongClickable()) {
                focused.performLongClick();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ------------------------------------------------------------------ mise en page

    private View buildLayout() {
        FrameLayout root = new FrameLayout(this);

        // La photo, sur deux couches pour pouvoir faire des fondus.
        wallBack = new ImageView(this);
        wallBack.setScaleType(ImageView.ScaleType.CENTER_CROP);
        wallFront = new ImageView(this);
        wallFront.setScaleType(ImageView.ScaleType.CENTER_CROP);
        wallFront.setVisibility(View.INVISIBLE);
        root.addView(wallBack, new FrameLayout.LayoutParams(MATCH, MATCH));
        root.addView(wallFront, new FrameLayout.LayoutParams(MATCH, MATCH));

        // Deux voiles dégradés : l'heure et le dock restent lisibles sur n'importe quelle photo.
        View topVeil = new View(this);
        topVeil.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x8C0B0F1A, 0x000B0F1A}));
        root.addView(topVeil, new FrameLayout.LayoutParams(MATCH, dp(220), Gravity.TOP));
        View bottomVeil = new View(this);
        bottomVeil.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x000B0F1A, 0xB30B0F1A}));
        root.addView(bottomVeil, new FrameLayout.LayoutParams(MATCH, dp(300), Gravity.BOTTOM));

        // ---- Accueil ----
        homeLayer = new FrameLayout(this);
        noClip(homeLayer);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.TOP);
        header.setPadding(dp(56), dp(40), dp(56), 0);
        noClip(header);

        LinearLayout clock = column();
        TextClock time = new TextClock(this);
        time.setFormat24Hour("HH:mm");
        time.setFormat12Hour("HH:mm");
        text(time, 54, LIN, serif);
        shadow(time);
        TextClock date = new TextClock(this);
        date.setFormat24Hour("EEEE d MMMM");
        date.setFormat12Hour("EEEE d MMMM");
        text(date, 17, LIN, sans);
        shadow(date);
        clock.addView(time);
        clock.addView(date, lp(WRAP, WRAP, 0, dp(2)));
        header.addView(clock, new LinearLayout.LayoutParams(0, WRAP, 1f));

        allAppsButton = quietButton("Toutes les applis", R.drawable.ic_apps, v -> showAll());
        header.addView(allAppsButton, lp(WRAP, dp(40), 0, dp(10)));
        header.addView(quietButton("Paramètres", R.drawable.ic_settings, v -> openSettings()),
                lp(WRAP, dp(40), dp(8), dp(10)));
        homeLayer.addView(header, new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP));

        // Le dock : verre dépoli et applis favorites, sur une seule rangée.
        // Le verre prend la taille des tuiles, jamais l'inverse : sinon il réclame tout l'écran.
        FrameLayout dock = new FrameLayout(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, heightSpec);
                glass.measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
            }
        };
        noClip(dock);
        glass = new GlassView(this, VERRE);
        round(glass, dp(26));
        dock.addView(glass, new FrameLayout.LayoutParams(MATCH, MATCH));
        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        dockRow.setPadding(dp(20), dp(18), dp(20), dp(10));
        noClip(dockRow);
        dock.addView(dockRow, new FrameLayout.LayoutParams(WRAP, WRAP));
        GradientDrawable edge = new GradientDrawable();
        edge.setColor(Color.TRANSPARENT);
        edge.setCornerRadius(dp(26));
        edge.setStroke(Math.max(1, dp(1)), 0x2EFFFFFF);
        dock.setForeground(edge);

        sourcesRow = new LinearLayout(this);
        sourcesRow.setOrientation(LinearLayout.HORIZONTAL);
        noClip(sourcesRow);

        LinearLayout lower = column();
        lower.setGravity(Gravity.CENTER_HORIZONTAL);
        lower.addView(dock, new LinearLayout.LayoutParams(WRAP, WRAP));
        lower.addView(sourcesRow, lp(WRAP, WRAP, 0, dp(22)));
        FrameLayout.LayoutParams lowerLp = new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM);
        lowerLp.bottomMargin = dp(60);
        homeLayer.addView(lower, lowerLp);

        // Le lieu de la photo, discret, en bas à gauche.
        caption = new TextView(this);
        text(caption, 12, LIN, sans);
        shadow(caption);
        caption.setAlpha(0f);
        caption.setSingleLine(true);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setMaxWidth(dp(420));
        FrameLayout.LayoutParams captionLp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.START);
        captionLp.leftMargin = dp(56);
        captionLp.bottomMargin = dp(28);
        homeLayer.addView(caption, captionLp);

        root.addView(homeLayer, new FrameLayout.LayoutParams(MATCH, MATCH));

        // ---- Toutes les applis ----
        allPage = new ScrollView(this);
        allPage.setFillViewport(true);
        allPage.setVerticalScrollBarEnabled(false);
        allPage.setOverScrollMode(View.OVER_SCROLL_NEVER);
        allPage.setBackgroundColor(VOILE);
        noClip(allPage);
        LinearLayout all = column();
        all.setPadding(dp(56), dp(40), dp(56), dp(40));
        allPage.addView(all, new FrameLayout.LayoutParams(MATCH, WRAP));

        TextView title = new TextView(this);
        text(title, 32, LIN, serif);
        title.setText("Toutes les applis");
        all.addView(title);

        TextView sub = new TextView(this);
        text(sub, 15, BRUME, sans);
        sub.setText("Maintiens OK sur une appli pour l’ajouter au dock ou l’en retirer.");
        all.addView(sub, lp(WRAP, WRAP, 0, dp(6)));

        allGrid = column();
        all.addView(allGrid, lp(WRAP, WRAP, 0, dp(32)));

        resetButton = button("Réinitialiser l’accueil", 0, v -> confirmReset(),
                NUIT_CLAIRE, LIN, 16, dp(26), dp(22), 1.05f, false);
        all.addView(resetButton, lp(WRAP, dp(52), 0, dp(40)));
        allPage.setVisibility(View.GONE);
        root.addView(allPage, new FrameLayout.LayoutParams(MATCH, MATCH));

        // Si le dock change de place (une source apparaît, un favori s'ajoute),
        // le verre se recale sur la photo qui est derrière lui.
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> glass.invalidate());

        return root;
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        noClip(c);
        return c;
    }

    /** Grille de « Toutes les applis », en rangées de COLS. */
    private void fillGrid(LinearLayout grid, List<View> tiles) {
        grid.removeAllViews();
        LinearLayout row = null;
        for (int i = 0; i < tiles.size(); i++) {
            if (i % COLS == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                noClip(row);
                grid.addView(row, lp(WRAP, WRAP, 0, i == 0 ? 0 : gap));
            }
            row.addView(tiles.get(i), lp(artW, artH, i % COLS == 0 ? 0 : gap, 0));
        }
    }

    // ------------------------------------------------------------------ dock

    private void renderHomeApps() {
        View focused = getCurrentFocus();
        int focusIndex = focused != null ? homeTiles.indexOf(focused) : -1;
        String focusKey = focusIndex >= 0 ? (String) focused.getTag() : null;
        if (movingPkg != null) focusKey = "home:" + movingPkg;

        List<App> favorites = new ArrayList<>();
        for (String p : pinned) {
            App a = apps.get(p);
            if (a != null) favorites.add(a);
        }

        // Une seule rangée : les tuiles rétrécissent un peu s'il y a beaucoup de favoris.
        int n = Math.max(1, favorites.size());
        int space = screenW - dp(136);
        int w = Math.min(dp(150), (space - (n - 1) * dp(18)) / n);
        int h = Math.round(w * 9f / 16f);

        homeTiles.clear();
        dockRow.removeAllViews();
        if (favorites.isEmpty()) {
            dockRow.addView(addCell(w, h), lp(w, WRAP, 0, 0));
        } else {
            for (int i = 0; i < favorites.size(); i++) {
                dockRow.addView(dockCell(favorites.get(i), w, h), lp(w, WRAP, i == 0 ? 0 : dp(18), 0));
            }
        }

        if (focusKey != null) {
            View target = dockRow.findViewWithTag(focusKey);
            if (target == null) {
                target = homeTiles.get(Math.max(0, Math.min(focusIndex, homeTiles.size() - 1)));
            }
            target.requestFocus();
        } else if (!initialFocusDone && homeLayer.getVisibility() == View.VISIBLE) {
            focusFirstTile();
        }
        if (!initialFocusDone && !prefs.getBoolean(KEY_TIP, false)) {
            prefs.edit().putBoolean(KEY_TIP, true).apply();
            toast("Astuce : maintiens OK sur une tuile pour la déplacer ou la retirer.");
        }
        initialFocusDone = true;
    }

    /** Une case du dock : la bannière, et son nom qui apparaît dessous quand elle a le focus. */
    private View dockCell(App a, int w, int h) {
        LinearLayout cell = column();
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        View tile = appTile(a, true);
        cell.addView(tile, new LinearLayout.LayoutParams(w, h));
        TextView label = dockLabel(a.label);
        cell.addView(label, lp(MATCH, WRAP, 0, dp(8)));
        dockFocus(tile, label);
        homeTiles.add(tile);
        return cell;
    }

    /** Dock vide : une case pour aller chercher une appli. */
    private View addCell(int w, int h) {
        LinearLayout cell = column();
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout tile = new FrameLayout(this);
        tile.setTag("home:+");
        GradientDrawable dashed = new GradientDrawable();
        dashed.setColor(0x14FFFFFF);
        dashed.setCornerRadius(dp(12));
        dashed.setStroke(dp(2), 0x80F5EEE5, dp(6), dp(5));
        tile.setBackground(dashed);
        TextView plus = new TextView(this);
        text(plus, 30, LIN, sans);
        plus.setGravity(Gravity.CENTER);
        plus.setText("+");
        tile.addView(plus, new FrameLayout.LayoutParams(MATCH, MATCH));
        round(tile, dp(12));
        tile.setOnClickListener(v -> showAll());
        cell.addView(tile, new LinearLayout.LayoutParams(w, h));
        TextView label = dockLabel("Ajouter une appli");
        cell.addView(label, lp(MATCH, WRAP, 0, dp(8)));
        dockFocus(tile, label);
        homeTiles.add(tile);
        return cell;
    }

    private TextView dockLabel(String s) {
        TextView t = new TextView(this);
        text(t, 14, LIN, sansMedium);
        shadow(t);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setText(s);
        t.setVisibility(View.INVISIBLE);
        return t;
    }

    /** Focus façon Apple TV : la tuile grandit, s'élève avec une ombre, et son nom s'affiche. */
    private void dockFocus(View tile, final View label) {
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setOnFocusChangeListener((v, hasFocus) -> {
            float s = hasFocus ? 1.12f : 1f;
            v.animate().scaleX(s).scaleY(s).translationZ(hasFocus ? dp(12) : 0f)
                    .setDuration(160).setInterpolator(EASE).start();
            label.setVisibility(hasFocus ? View.VISIBLE : View.INVISIBLE);
        });
    }

    // ------------------------------------------------------------------ tuiles et boutons

    private View appTile(final App a, final boolean onHome) {
        FrameLayout t = new FrameLayout(this);
        t.setTag((onHome ? "home:" : "all:") + a.pkg);
        t.setContentDescription(a.label);
        if (a.art != null) {
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.FIT_XY);
            img.setImageBitmap(a.art);
            t.addView(img, new FrameLayout.LayoutParams(MATCH, MATCH));
        } else {
            t.setBackgroundColor(NUIT_CLAIRE);
            TextView name = new TextView(this);
            text(name, 15, LIN, sansMedium);
            name.setGravity(Gravity.CENTER);
            name.setPadding(dp(10), 0, dp(10), 0);
            name.setText(a.label);
            t.addView(name, new FrameLayout.LayoutParams(MATCH, MATCH));
        }
        int radius = onHome ? dp(12) : dp(10);
        t.setForeground(onHome ? moveRing(radius) : ring(radius));
        round(t, radius);
        if (!onHome) focusable(t, 1.08f);
        t.setOnClickListener(v -> launch(a));
        t.setOnLongClickListener(v -> {
            appMenu(a, onHome);
            return true;
        });
        if (onHome && a.pkg.equals(movingPkg)) t.setActivated(true);
        return t;
    }

    private View sourceTile(final Source s) {
        LinearLayout t = pillButton(s.label, s.tuner ? R.drawable.ic_tv : R.drawable.ic_hdmi, v -> openSource(s));
        t.setTag("src:" + s.id);
        t.setContentDescription(s.label);
        t.setOnLongClickListener(v -> {
            sourceMenu(s);
            return true;
        });
        return t;
    }

    /** Pilule translucide sur la photo ; pleine, couleur lin, quand elle a le focus. */
    private LinearLayout pillButton(String label, int iconRes, View.OnClickListener onClick) {
        return button(label, iconRes, onClick, PILULE, LIN, 15, dp(22), dp(20), 1.06f, false);
    }

    /** Bouton discret de l'en-tête : pas de fond tant qu'il n'a pas le focus. */
    private LinearLayout quietButton(String label, int iconRes, View.OnClickListener onClick) {
        return button(label, iconRes, onClick, Color.TRANSPARENT, LIN, 14, dp(20), dp(18), 1.04f, true);
    }

    private LinearLayout button(String label, int iconRes, View.OnClickListener onClick, int restingBg,
                                int restingInk, float textSp, float radius, int iconSize, float scale,
                                boolean shadowed) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(iconRes != 0 ? 16 : 22), 0, dp(20), 0);

        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, rounded(LIN, radius));
        bg.addState(new int[0], rounded(restingBg, radius));
        b.setBackground(bg);

        ColorStateList ink = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_focused}, new int[0]},
                new int[]{ENCRE, restingInk});

        if (iconRes != 0) {
            ImageView icon = new ImageView(this);
            icon.setImageResource(iconRes);
            icon.setImageTintList(ink);
            icon.setDuplicateParentStateEnabled(true);
            b.addView(icon, lp(iconSize, iconSize, 0, 0));
        }
        TextView t = new TextView(this);
        text(t, textSp, restingInk, sansMedium);
        t.setTextColor(ink);
        t.setSingleLine(true);
        t.setText(label);
        t.setDuplicateParentStateEnabled(true);
        if (shadowed) shadow(t);
        b.addView(t, lp(WRAP, WRAP, iconRes != 0 ? dp(10) : 0, 0));

        focusable(b, scale);
        b.setOnClickListener(onClick);
        return b;
    }

    /** Liseré de focus (lin) ou de rangement (lampe), pour la grille « Toutes les applis ». */
    private Drawable ring(int radius) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_activated}, stroke(LAMPE, dp(4), radius));
        s.addState(new int[]{android.R.attr.state_focused}, stroke(LIN, dp(3), radius));
        s.addState(new int[0], new ColorDrawable(Color.TRANSPARENT));
        return s;
    }

    /** Dans le dock, pas de liseré de focus (c'est l'élévation qui le montre), seulement celui de rangement. */
    private Drawable moveRing(int radius) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_activated}, stroke(LAMPE, dp(4), radius));
        s.addState(new int[0], new ColorDrawable(Color.TRANSPARENT));
        return s;
    }

    private static GradientDrawable stroke(int color, int width, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.TRANSPARENT);
        g.setCornerRadius(radius);
        g.setStroke(width, color);
        return g;
    }

    private static GradientDrawable rounded(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private static void focusable(View v, final float scale) {
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnFocusChangeListener((view, hasFocus) -> {
            float s = hasFocus ? scale : 1f;
            view.animate().scaleX(s).scaleY(s).setDuration(140).setInterpolator(EASE).withLayer().start();
        });
    }

    private static void round(View v, final float radius) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        v.setClipToOutline(true);
    }

    private static void text(TextView t, float sp, int color, Typeface typeface) {
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(typeface);
    }

    private void shadow(TextView t) {
        t.setShadowLayer(dp(10), 0, dp(1), OMBRE);
    }

    private static void noClip(ViewGroup g) {
        g.setClipChildren(false);
        g.setClipToPadding(false);
    }

    private static LinearLayout.LayoutParams lp(int width, int height, int left, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height);
        p.leftMargin = left;
        p.topMargin = top;
        return p;
    }

    private int dp(float value) {
        return Math.round(value * density);
    }

    // ------------------------------------------------------------------ navigation

    private void showAll() {
        if (movingPkg != null) endMove();
        homeLayer.setVisibility(View.GONE);
        allPage.setVisibility(View.VISIBLE);
        allPage.scrollTo(0, 0);
        View first = firstChild(allGrid);
        (first != null ? first : resetButton).requestFocus();
    }

    private void showHome(View focusTarget) {
        if (allPage.getVisibility() == View.VISIBLE) {
            allPage.setVisibility(View.GONE);
            homeLayer.setVisibility(View.VISIBLE);
        }
        if (focusTarget != null) focusTarget.requestFocus();
    }

    private void focusFirstTile() {
        if (!homeTiles.isEmpty()) homeTiles.get(0).requestFocus();
        else if (!sourceTiles.isEmpty()) sourceTiles.get(0).requestFocus();
        else allAppsButton.requestFocus();
    }

    private static View firstChild(LinearLayout grid) {
        if (grid.getChildCount() == 0) return null;
        View row = grid.getChildAt(0);
        if (row instanceof ViewGroup && ((ViewGroup) row).getChildCount() > 0) {
            return ((ViewGroup) row).getChildAt(0);
        }
        return null;
    }

    // ------------------------------------------------------------------ applis

    private void reloadApps() {
        appsDirty = false;
        final int gen = ++generation;
        final List<String> saved = readPinned();
        final int w = artW, h = artH;
        worker.execute(() -> {
            final List<App> list = queryApps();
            final Map<String, App> byPkg = new HashMap<>();
            for (App a : list) byPkg.put(a.pkg, a);

            final List<String> home = new ArrayList<>();
            if (saved != null) {
                home.addAll(saved);
            } else {
                for (String p : STREAMING) if (byPkg.containsKey(p)) home.add(p);
            }

            // 1) Les visuels du dock d'abord, pour l'afficher au plus vite.
            final Map<String, Bitmap> first = new HashMap<>();
            for (String p : home) {
                App a = byPkg.get(p);
                if (a != null) first.put(p, render(a, w, h));
            }
            ui.post(() -> {
                if (gen != generation || isDestroyed()) return;
                apps.clear();
                for (App a : list) apps.put(a.pkg, a);
                assignArt(first);
                pinned = home;
                if (saved == null) savePinned();
                renderHomeApps();
            });

            // 2) Puis tout le reste, pour la page « Toutes les applis ».
            final Map<String, Bitmap> rest = new HashMap<>();
            for (App a : list) {
                if (!first.containsKey(a.pkg)) rest.put(a.pkg, render(a, w, h));
            }
            ui.post(() -> {
                if (gen != generation || isDestroyed()) return;
                assignArt(rest);
                renderAllGrid();
            });
        });
    }

    private List<App> queryApps() {
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        Map<String, App> byPkg = new LinkedHashMap<>();
        String self = getPackageName();
        for (ResolveInfo ri : pm.queryIntentActivities(query, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (ai == null || self.equals(ai.packageName) || byPkg.containsKey(ai.packageName)) continue;
            CharSequence label = ri.loadLabel(pm);
            byPkg.put(ai.packageName, new App(ai, label != null ? label.toString() : ai.packageName));
        }
        List<App> list = new ArrayList<>(byPkg.values());
        final Collator collator = Collator.getInstance(Locale.FRENCH);
        Collections.sort(list, (x, y) -> collator.compare(x.label, y.label));
        return list;
    }

    /**
     * Dessine la bannière de l'appli (ou son icône + son nom) à la taille d'une tuile.
     * Une seule petite image par appli en mémoire : c'est ce qui garde l'accueil fluide.
     */
    private Bitmap render(App a, int w, int h) {
        try {
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.drawColor(NUIT_CLAIRE);
            Drawable banner = a.info.loadBanner(pm);
            if (banner != null) {
                banner.setBounds(0, 0, w, h);
                banner.draw(c);
                return bmp;
            }
            Drawable icon = a.info.loadIcon(pm);
            int size = Math.round(h * 0.42f);
            int left = (w - size) / 2;
            int top = Math.round(h * 0.15f);
            if (icon != null) {
                icon.setBounds(left, top, left + size, top + size);
                icon.draw(c);
            }
            TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(LIN);
            paint.setTextSize(h * 0.135f);
            paint.setTypeface(sansMedium);
            paint.setTextAlign(Paint.Align.CENTER);
            CharSequence name = TextUtils.ellipsize(a.label, paint, w * 0.86f, TextUtils.TruncateAt.END);
            c.drawText(name.toString(), w / 2f, h * 0.85f, paint);
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private void assignArt(Map<String, Bitmap> art) {
        for (Map.Entry<String, Bitmap> e : art.entrySet()) {
            App a = apps.get(e.getKey());
            if (a != null) a.art = e.getValue();
        }
    }

    private void renderAllGrid() {
        View focused = getCurrentFocus();
        Object tag = focused != null ? focused.getTag() : null;
        List<View> tiles = new ArrayList<>();
        for (App a : apps.values()) tiles.add(appTile(a, false));
        fillGrid(allGrid, tiles);
        if (tag instanceof String && ((String) tag).startsWith("all:")) {
            View target = allGrid.findViewWithTag(tag);
            if (target != null) target.requestFocus();
        }
    }

    private void launch(App a) {
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setComponent(a.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        if (start(intent)) return;
        Intent fallback = pm.getLeanbackLaunchIntentForPackage(a.pkg);
        if (fallback != null && start(fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return;
        toast(a.label + " ne s’ouvre pas. Essaie Infos sur l’appli, puis Forcer l’arrêt.");
    }

    // ------------------------------------------------------------------ photos

    /** Prépare la photo suivante (décodage et flou en arrière-plan), puis l'affiche en fondu. */
    private void nextWallpaper() {
        final int w = screenW, h = screenH;
        final int start = wallIndex + 1;
        final boolean showing = wallBack.getDrawable() != null;
        images.execute(() -> {
            List<Wall> list = wallpaperList();
            if (list.isEmpty()) return;
            // Une seule photo, déjà à l'écran : inutile de la décoder et de la flouter à nouveau.
            if (showing && list.size() == 1) return;
            final int index = start % list.size();
            Wall wall = list.get(index);
            final Bitmap bmp = decodeCover(wall.file, w, h);
            if (bmp == null) {
                ui.post(() -> wallIndex = index); // photo illisible : on passera à la suivante
                return;
            }
            final Bitmap blur = blurOf(bmp);
            final String text = wall.caption;
            ui.post(() -> {
                if (isDestroyed() || !started) return;
                wallIndex = index;
                showWallpaper(bmp, blur, text);
            });
        });
    }

    private void showWallpaper(final Bitmap bmp, Bitmap blur, String text) {
        wallFront.animate().cancel();
        wallFront.setImageBitmap(bmp);
        wallFront.setAlpha(0f);
        wallFront.setVisibility(View.VISIBLE);
        wallFront.animate().alpha(1f).setDuration(FONDU_MS).withEndAction(() -> {
            wallBack.setImageBitmap(bmp);
            wallFront.setVisibility(View.INVISIBLE);
            wallFront.setImageDrawable(null);
            // La photo couvre tout l'écran : inutile de dessiner le fond de fenêtre en dessous.
            getWindow().setBackgroundDrawable(null);
        }).start();
        glass.setBlur(blur, FONDU_MS);
        setCaption(text);
    }

    private void releaseWallpaper() {
        wallFront.animate().cancel();
        getWindow().setBackgroundDrawableResource(R.drawable.bg_salon);
        wallFront.setImageDrawable(null);
        wallFront.setVisibility(View.INVISIBLE);
        wallBack.setImageDrawable(null);
        glass.setBlur(null, 0);
        caption.animate().cancel();
        caption.setAlpha(0f);
    }

    private void setCaption(String text) {
        caption.animate().cancel();
        if (TextUtils.isEmpty(text)) {
            caption.animate().alpha(0f).setDuration(400).start();
            return;
        }
        caption.setText(text);
        caption.setAlpha(0f);
        caption.animate().alpha(0.75f).setDuration(FONDU_MS).start();
    }

    private final Runnable rotate = new Runnable() {
        @Override
        public void run() {
            if (resumed && homeLayer.getVisibility() == View.VISIBLE) nextWallpaper();
            ui.postDelayed(this, ROTATION_MS);
        }
    };

    /** Tes photos si le dossier en contient, sinon les photos du jour déjà téléchargées. */
    private List<Wall> wallpaperList() {
        List<Wall> out = new ArrayList<>();
        File mine = getExternalFilesDir("fonds"); // /sdcard/Android/data/fr.mathis.salon/files/fonds
        File[] files = mine != null ? mine.listFiles() : null;
        if (files != null) {
            Arrays.sort(files);
            for (File f : files) if (isImage(f)) out.add(new Wall(f, captionFromName(f)));
        }
        if (!out.isEmpty()) return out;
        File[] daily = bingDir().listFiles();
        if (daily != null) {
            Arrays.sort(daily, Collections.reverseOrder());
            for (File f : daily) {
                if (f.getName().endsWith(".jpg")) out.add(new Wall(f, readText(sibling(f, ".txt"))));
            }
        }
        return out;
    }

    private void maybeRefreshBing() {
        long now = System.currentTimeMillis();
        if (now - prefs.getLong(KEY_BING_OK, 0) < BING_OK_MS) return;
        if (now - prefs.getLong(KEY_BING_TRY, 0) < BING_RETRY_MS) return;
        prefs.edit().putLong(KEY_BING_TRY, now).apply();
        net.execute(() -> {
            if (countImages(getExternalFilesDir("fonds")) > 0) return; // tes photos : pas besoin d'internet
            File dir = bingDir();
            boolean hadNone = countImages(dir) == 0;
            if (!fetchBing(dir)) return;
            prefs.edit().putLong(KEY_BING_OK, System.currentTimeMillis()).apply();
            if (hadNone) {
                ui.post(() -> {
                    if (started && !isDestroyed()) nextWallpaper();
                });
            }
        });
    }

    private File bingDir() {
        File dir = new File(getFilesDir(), "bing");
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    /** Télécharge les 8 dernières photos du jour de Bing (en 1920 x 1080) qui manquent encore. */
    private static boolean fetchBing(File dir) {
        try {
            String json = httpGetText("https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=8&mkt=fr-FR");
            JSONArray list = new JSONObject(json).getJSONArray("images");
            for (int i = 0; i < list.length(); i++) {
                JSONObject img = list.getJSONObject(i);
                String day = img.optString("startdate", "");
                String base = img.optString("urlbase", "");
                if (!day.matches("\\d{8}") || !base.startsWith("/")) continue;
                File jpg = new File(dir, day + ".jpg");
                if (jpg.exists()) continue;
                File part = new File(dir, day + ".part");
                if (download("https://www.bing.com" + base + "_1920x1080.jpg", part) && part.renameTo(jpg)) {
                    writeText(new File(dir, day + ".txt"), bingCaption(img));
                } else {
                    part.delete();
                }
            }
            prune(dir);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** « Dune du Pilat, Gironde (© Photographe) » devient « Dune du Pilat, Gironde ». */
    private static String bingCaption(JSONObject img) {
        String c = img.optString("copyright", "");
        int cut = c.indexOf(" (©");
        if (cut > 0) c = c.substring(0, cut);
        if (c.trim().isEmpty()) c = img.optString("title", "");
        return c.trim();
    }

    private static void prune(File dir) {
        File[] jpgs = dir.listFiles((d, name) -> name.endsWith(".jpg"));
        if (jpgs == null || jpgs.length <= BING_MAX) return;
        Arrays.sort(jpgs, Collections.reverseOrder());
        for (int i = BING_MAX; i < jpgs.length; i++) {
            sibling(jpgs[i], ".txt").delete();
            jpgs[i].delete();
        }
    }

    private static String httpGetText(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        try {
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            return new String(readAll(c.getInputStream()), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    private static boolean download(String address, File target) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(address).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            if (c.getResponseCode() != 200) return false;
            InputStream in = c.getInputStream();
            OutputStream out = new FileOutputStream(target);
            try {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                out.close();
                in.close();
            }
            return target.length() > 10000;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static String readText(File f) {
        try {
            return new String(readAll(new FileInputStream(f)), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeText(File f, String text) {
        try {
            OutputStream out = new FileOutputStream(f);
            try {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
        } catch (Exception ignored) {
        }
    }

    private static File sibling(File f, String extension) {
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        return new File(f.getParentFile(), (dot > 0 ? name.substring(0, dot) : name) + extension);
    }

    private static boolean isImage(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return f.isFile() && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp"));
    }

    private static int countImages(File dir) {
        File[] files = dir != null ? dir.listFiles() : null;
        int n = 0;
        if (files != null) for (File f : files) if (isImage(f)) n++;
        return n;
    }

    /** « Lacanau, août 2025.jpg » s'affiche « Lacanau, août 2025 » ; les noms d'appareil photo, rien. */
    private static String captionFromName(File f) {
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        if (name.matches("(?i)^(img|dsc|dscn|pxl|vid|mvimg|photo|screenshot|capture)[-_ ]?\\d.*")) return "";
        if (name.matches("^[\\d_. -]+$")) return "";
        return name.replace('_', ' ').trim();
    }

    /** Décode la photo à la taille de l'écran, la redresse si besoin et la recadre au centre. */
    private static Bitmap decodeCover(File file, int w, int h) {
        try {
            String path = file.getPath();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int rotation = exifRotation(path);
            int bw = rotation % 180 == 0 ? bounds.outWidth : bounds.outHeight;
            int bh = rotation % 180 == 0 ? bounds.outHeight : bounds.outWidth;
            int sample = 1;
            while (bw / (sample * 2) >= w && bh / (sample * 2) >= h) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap src = BitmapFactory.decodeFile(path, opts);
            if (src == null) return null;
            if (rotation != 0) {
                Matrix m = new Matrix();
                m.postRotate(rotation);
                src = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            }
            if (src.getWidth() == w && src.getHeight() == h) return src;
            float scale = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
            int cw = Math.min(src.getWidth(), Math.round(w / scale));
            int ch = Math.min(src.getHeight(), Math.round(h / scale));
            int cx = (src.getWidth() - cw) / 2;
            int cy = (src.getHeight() - ch) / 2;
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            new Canvas(out).drawBitmap(src, new Rect(cx, cy, cx + cw, cy + ch), new Rect(0, 0, w, h),
                    new Paint(Paint.FILTER_BITMAP_FLAG));
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int exifRotation(String path) {
        if (!path.toLowerCase(Locale.ROOT).matches(".*\\.jpe?g$")) return 0;
        try {
            int o = new ExifInterface(path).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (o == ExifInterface.ORIENTATION_ROTATE_90) return 90;
            if (o == ExifInterface.ORIENTATION_ROTATE_180) return 180;
            if (o == ExifInterface.ORIENTATION_ROTATE_270) return 270;
        } catch (Exception ignored) {
        }
        return 0;
    }

    /** Version très floue de la photo, au huitième de sa taille : le GPU l'étire sous le dock. */
    private static Bitmap blurOf(Bitmap wall) {
        int w = Math.max(1, wall.getWidth() / 8);
        int h = Math.max(1, wall.getHeight() / 8);
        Bitmap small = Bitmap.createScaledBitmap(wall, w, h, true);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {   // trois flous « boîte » ≈ un flou gaussien
            boxBlur(px, w, h, 4, true);
            boxBlur(px, w, h, 4, false);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    private static void boxBlur(int[] px, int w, int h, int r, boolean horizontal) {
        int len = horizontal ? w : h;
        int lines = horizontal ? h : w;
        int window = 2 * r + 1;
        int[] line = new int[len];
        for (int l = 0; l < lines; l++) {
            for (int i = 0; i < len; i++) line[i] = px[horizontal ? l * w + i : i * w + l];
            int sr = 0, sg = 0, sb = 0;
            for (int k = -r; k <= r; k++) {
                int c = line[clamp(k, len - 1)];
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }
            for (int i = 0; i < len; i++) {
                px[horizontal ? l * w + i : i * w + l] =
                        0xFF000000 | ((sr / window) << 16) | ((sg / window) << 8) | (sb / window);
                int leave = line[clamp(i - r, len - 1)];
                int enter = line[clamp(i + r + 1, len - 1)];
                sr += ((enter >> 16) & 0xFF) - ((leave >> 16) & 0xFF);
                sg += ((enter >> 8) & 0xFF) - ((leave >> 8) & 0xFF);
                sb += (enter & 0xFF) - (leave & 0xFF);
            }
        }
    }

    private static int clamp(int v, int max) {
        return v < 0 ? 0 : (v > max ? max : v);
    }

    // ------------------------------------------------------------------ sources

    private void refreshSources(boolean force) {
        List<Source> list = loadSources();
        StringBuilder sig = new StringBuilder();
        for (Source s : list) sig.append(s.id).append('\u0001').append(s.label).append('\u0002');
        String signature = sig.toString();
        if (!force && signature.equals(sourcesSignature)) return;
        sourcesSignature = signature;
        renderSources(list);
    }

    private List<Source> loadSources() {
        List<Source> out = new ArrayList<>();
        TvInputManager tim = (TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return out;
        List<TvInputInfo> inputs;
        try {
            inputs = tim.getTvInputList();
        } catch (RuntimeException e) {
            return out;
        }
        Set<String> hidden = prefs.getStringSet(KEY_HIDDEN_SOURCES, Collections.<String>emptySet());
        List<Port> ports = new ArrayList<>();
        TvInputInfo tuner = null;
        for (TvInputInfo info : inputs) {
            try {
                // Un parent = un appareil HDMI-CEC branché sur une prise : on garde la prise.
                if (info.getParentId() != null || hidden.contains(info.getId()) || info.isHidden(this)) continue;
                if (info.isPassthroughInput()) {
                    String order = (info.getType() == TvInputInfo.TYPE_HDMI ? "0" : "1")
                            + label(info, false).toLowerCase(Locale.ROOT);
                    ports.add(new Port(info, order));
                } else if (tuner == null && info.getType() == TvInputInfo.TYPE_TUNER && isSystem(info)) {
                    tuner = info;
                }
            } catch (RuntimeException ignored) {
            }
        }
        Collections.sort(ports, (x, y) -> x.order.compareTo(y.order));
        for (int i = 0; i < ports.size(); i++) {
            TvInputInfo info = ports.get(i).info;
            String name = label(info, true); // le nom donné dans les réglages, ex. « PS5 »
            out.add(new Source(info.getId(), name.isEmpty() ? "Source " + (i + 1) : name, false));
        }
        if (tuner != null) out.add(new Source(tuner.getId(), "TV", true));
        return out;
    }

    private String label(TvInputInfo info, boolean preferCustom) {
        CharSequence l = null;
        if (preferCustom) {
            try {
                l = info.loadCustomLabel(this);
            } catch (RuntimeException ignored) {
            }
        }
        if (TextUtils.isEmpty(l)) {
            try {
                l = info.loadLabel(this);
            } catch (RuntimeException ignored) {
            }
        }
        return l == null ? "" : l.toString().trim();
    }

    private static boolean isSystem(TvInputInfo info) {
        ServiceInfo si = info.getServiceInfo();
        return si != null && si.applicationInfo != null
                && (si.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    private void renderSources(List<Source> list) {
        View focused = getCurrentFocus();
        int focusIndex = focused != null ? sourceTiles.indexOf(focused) : -1;
        String focusKey = focusIndex >= 0 ? (String) focused.getTag() : null;

        sourcesRow.removeAllViews();
        sourceTiles.clear();
        for (Source s : list) {
            View t = sourceTile(s);
            sourcesRow.addView(t, lp(WRAP, dp(44), sourceTiles.isEmpty() ? 0 : dp(12), 0));
            sourceTiles.add(t);
        }
        sourcesRow.setVisibility(sourceTiles.isEmpty() ? View.GONE : View.VISIBLE);

        if (focusKey != null) {
            View target = sourcesRow.findViewWithTag(focusKey);
            if (target == null && !sourceTiles.isEmpty()) {
                target = sourceTiles.get(Math.min(focusIndex, sourceTiles.size() - 1));
            }
            if (target != null) target.requestFocus();
            else focusFirstTile();
        }
    }

    private void openSource(Source s) {
        Uri uri = s.tuner
                ? TvContract.buildChannelsUriForInput(s.id)
                : TvContract.buildChannelUriForPassthroughInput(s.id);
        String type = s.tuner ? TvContract.Channels.CONTENT_TYPE : TvContract.Channels.CONTENT_ITEM_TYPE;

        // 1) La voie standard : demander à l'appli TV du système d'afficher cette entrée.
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, type)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (start(view)) return;
        // 2) La même chose, en laissant Android retrouver le type.
        if (start(new Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return;
        // 3) À défaut, ouvrir l'appli TV elle-même.
        String tvApp = tvAppPackage();
        if (tvApp != null) {
            Intent open = pm.getLeanbackLaunchIntentForPackage(tvApp);
            if (open == null) open = pm.getLaunchIntentForPackage(tvApp);
            if (open != null && start(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return;
        }
        toast("Cette source n’a pas répondu. Le bouton Source de la télécommande permet de basculer.");
    }

    private String tvAppPackage() {
        if (tvAppPackage == null) {
            Intent probe = new Intent(Intent.ACTION_VIEW).setDataAndType(
                    TvContract.buildChannelUriForPassthroughInput("salon"),
                    TvContract.Channels.CONTENT_ITEM_TYPE);
            ResolveInfo ri = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null && !"android".equals(ri.activityInfo.packageName)) {
                tvAppPackage = ri.activityInfo.packageName;
            }
        }
        return tvAppPackage;
    }

    // ------------------------------------------------------------------ menus et rangement

    private void appMenu(final App a, boolean onHome) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (onHome && homeTiles.size() > 1) {
            labels.add("Déplacer");
            actions.add(() -> startMove(a.pkg));
        }
        if (pinned.contains(a.pkg)) {
            labels.add("Retirer du dock");
            actions.add(() -> unpin(a.pkg));
        } else {
            labels.add("Ajouter au dock");
            actions.add(() -> pin(a.pkg));
        }
        labels.add("Infos sur l’appli");
        actions.add(() -> openAppInfo(a.pkg));
        menu(a.label, labels, actions);
    }

    private void sourceMenu(final Source s) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Masquer cette source");
        actions.add(() -> hideSource(s.id));
        menu(s.label, labels, actions);
    }

    private void menu(String title, List<String> labels, final List<Runnable> actions) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setItems(labels.toArray(new CharSequence[0]), (dialog, which) -> actions.get(which).run())
                .show();
    }

    private void pin(String pkg) {
        if (!pinned.contains(pkg)) pinned.add(pkg);
        savePinned();
        renderHomeApps();
        toast("Ajoutée au dock");
    }

    private void unpin(String pkg) {
        pinned.remove(pkg);
        savePinned();
        renderHomeApps();
        toast("Retirée du dock");
    }

    private void hideSource(String id) {
        Set<String> hidden = new HashSet<>(prefs.getStringSet(KEY_HIDDEN_SOURCES, Collections.<String>emptySet()));
        hidden.add(id);
        prefs.edit().putStringSet(KEY_HIDDEN_SOURCES, hidden).apply();
        refreshSources(true);
        toast("Source masquée. Pour la retrouver : Toutes les applis, puis Réinitialiser l’accueil.");
    }

    private void startMove(String pkg) {
        movingPkg = pkg;
        View tile = dockRow.findViewWithTag("home:" + pkg);
        if (tile != null) {
            tile.setActivated(true);
            tile.requestFocus();
        }
        toast("Gauche et droite pour déplacer, OK pour valider.");
    }

    private void moveBy(int delta) {
        // On réordonne seulement les applis visibles ; celles désinstallées restent à la fin.
        List<String> visible = new ArrayList<>();
        List<String> absent = new ArrayList<>();
        for (String p : pinned) (apps.containsKey(p) ? visible : absent).add(p);
        int from = visible.indexOf(movingPkg);
        if (from < 0) {
            endMove();
            return;
        }
        int to = Math.max(0, Math.min(visible.size() - 1, from + delta));
        if (to == from) return;
        visible.remove(from);
        visible.add(to, movingPkg);
        visible.addAll(absent);
        pinned = visible;
        savePinned();
        renderHomeApps();
    }

    private void endMove() {
        View tile = dockRow.findViewWithTag("home:" + movingPkg);
        if (tile != null) tile.setActivated(false);
        movingPkg = null;
    }

    private void confirmReset() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Réinitialiser l’accueil ?")
                .setMessage("Les applis de streaming reprennent leur place d’origine dans le dock "
                        + "et les sources masquées réapparaissent.")
                .setPositiveButton("Réinitialiser", (dialog, which) -> {
                    prefs.edit().clear().apply();
                    initialFocusDone = false;
                    showHome(null);
                    refreshSources(true);
                    reloadApps();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private void savePinned() {
        prefs.edit().putString(KEY_PINNED, TextUtils.join("\n", pinned)).apply();
    }

    private List<String> readPinned() {
        String raw = prefs.getString(KEY_PINNED, null);
        if (raw == null) return null;
        List<String> out = new ArrayList<>();
        for (String p : raw.split("\n")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    // ------------------------------------------------------------------ petits outils

    private void openSettings() {
        if (!start(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
            toast("Les paramètres ne s’ouvrent pas. Le bouton réglages de la télécommande y mène aussi.");
        }
    }

    private void openAppInfo(String pkg) {
        start(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private boolean start(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private final Runnable reloadSoon = new Runnable() {
        @Override
        public void run() {
            if (appsDirty && resumed) reloadApps();
        }
    };

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            appsDirty = true;
            ui.removeCallbacks(reloadSoon);
            ui.postDelayed(reloadSoon, 600);
        }
    };

    // ------------------------------------------------------------------ le verre du dock

    /**
     * Dessine, à travers le dock, la partie de la photo qui se trouve derrière lui, très floutée,
     * puis une teinte sombre par-dessus. Android 11 ne sait pas flouter en direct : on triche
     * avec une copie floue préparée une fois par photo, alignée sur l'écran.
     */
    private static final class GlassView extends View {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF screen = new RectF();
        private final int[] where = new int[2];
        private final int tint;
        private Bitmap blur, previous;
        private float mix = 1f;
        private ValueAnimator fade;

        GlassView(Context context, int tint) {
            super(context);
            this.tint = tint;
        }

        void setBlur(Bitmap next, long duration) {
            if (fade != null) fade.cancel();
            previous = duration > 0 ? blur : null;
            blur = next;
            if (previous == null) {
                mix = 1f;
                invalidate();
                return;
            }
            mix = 0f;
            fade = ValueAnimator.ofFloat(0f, 1f);
            fade.setDuration(duration);
            fade.addUpdateListener(animation -> {
                mix = (Float) animation.getAnimatedValue();
                if (mix >= 1f) previous = null;
                invalidate();
            });
            fade.start();
        }

        /** Aucune taille à lui : c'est le dock qui la lui impose (voir buildLayout). */
        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(resolveSize(0, widthSpec), resolveSize(0, heightSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            View root = getRootView();
            getLocationInWindow(where);
            screen.set(-where[0], -where[1], root.getWidth() - where[0], root.getHeight() - where[1]);
            if (previous != null) {
                paint.setAlpha(255);
                canvas.drawBitmap(previous, null, screen, paint);
            }
            if (blur != null) {
                paint.setAlpha(previous != null ? Math.round(255 * mix) : 255);
                canvas.drawBitmap(blur, null, screen, paint);
            }
            canvas.drawColor(tint);
        }
    }

    // ------------------------------------------------------------------ données

    private static final class App {
        final String pkg;
        final String label;
        final ComponentName component;
        final ActivityInfo info;
        Bitmap art;

        App(ActivityInfo info, String label) {
            this.info = info;
            this.pkg = info.packageName;
            this.label = label;
            this.component = new ComponentName(info.packageName, info.name);
        }
    }

    private static final class Source {
        final String id;
        final String label;
        final boolean tuner;

        Source(String id, String label, boolean tuner) {
            this.id = id;
            this.label = label;
            this.tuner = tuner;
        }
    }

    private static final class Port {
        final TvInputInfo info;
        final String order;

        Port(TvInputInfo info, String order) {
            this.info = info;
            this.order = order;
        }
    }

    private static final class Wall {
        final File file;
        final String caption;

        Wall(File file, String caption) {
            this.file = file;
            this.caption = caption;
        }
    }
}
