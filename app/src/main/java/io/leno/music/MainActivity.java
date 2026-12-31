package io.leno.music;

import android.animation.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.*;
import android.util.Log;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;
import java.util.stream.Collectors;
import org.json.*;
import static android.view.ViewGroup.LayoutParams.*;
import static io.leno.music.Art.*;
import static io.leno.music.Song.Source;
import static io.leno.music.Library.Status;

public final class MainActivity extends Screen {
    private enum Page { LISTS, DETAIL, DOWNLOADS, SEARCH, HISTORY, DAILY }

    private static final android.view.animation.PathInterpolator DOCK_EASE =
        new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final DecelerateInterpolator EASE = new DecelerateInterpolator(2f);
    private static final Source[] ALL_SOURCES = {
        Source.NETEASE, Source.KUWO, Source.QQ, Source.KUGOU, Source.YINYUEKU
    };

    private Page page = Page.LISTS;
    private String playlist = "", term = "";
    private Library library;
    private Playback player;
    private int searchId;
    private boolean bound, expanded, active, seeking, sortByHeat = true, loadingMore;
    private Source filter;
    private final Map<Source, List<Song>> results = new EnumMap<>(Source.class);
    private final Map<Source, Integer> nextPages = new EnumMap<>(Source.class);
    private final Map<Source, Integer> sourceTotals = new EnumMap<>(Source.class);
    private final Map<Source, Boolean> sourceMore = new EnumMap<>(Source.class);
    private final Map<Song, Double> heatScores = new HashMap<>();
    private final Set<Source> failures = EnumSet.noneOf(Source.class);
    private final Handler main = new Handler(Looper.getMainLooper());

    // Persistent layout containers (never destroyed on tab/player changes)
    private FrameLayout rootFrame;
    private LinearLayout mainShell, content, mini, tabs;
    private FrameLayout dockHolder;
    private View tabIndicator;
    private LinearLayout tabLists, tabDownloads;
    private Icon tabListsIcon, tabDownloadsIcon;
    private TextView tabListsText, tabDownloadsText;
    private LinearLayout sortChip;
    private Icon sortChipIcon;
    private TextView sortChipText, loadMoreBtn, searchCountBanner;

    // Persistent mini player views
    private ProgressBar miniProgress;
    private ImageView miniCoverImg;
    private TextView miniTitle, miniSub;
    private Icon miniToggle;
    private Song miniCoverSong;

    // Persistent full-screen player overlay
    private LinearLayout fullOverlay;
    private ImageView fullCoverImg;
    private TextView fullTitle, fullSub, fullSourceTag, fullElapsed, fullTotal;
    private SeekBar fullProgress;
    private Icon fullToggle, fullDownload;
    private LinearLayout fullMode, listMode;
    private int renderedDownloadCount;
    private Song fullCoverSong;
    private Song lastPlayedShown;

    // Search page persistent views (updated in-place when each source responds)
    private EditText query;
    private LinearLayout searchResultsHost;
    private LinearLayout chipRow;
    private final Map<String, TextView> chipViews = new LinkedHashMap<>();
    private ListView activeList;
    private SongAdapter activeAdapter;
    private TextView searchStatusText;
    private ProgressBar searchSpinner;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            player = ((Playback.Handle) service).service();
            player.changed = MainActivity.this::playerChanged;
            playerChanged();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            player = null;
            playerChanged();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        library = Library.get(this);

        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(PAPER);
        rootFrame.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = Build.VERSION.SDK_INT >= 30 ?
                insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime()) :
                insets.getSystemWindowInsets();
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        mainShell = column();
        mainShell.setBackgroundColor(PAPER);
        content = column();
        add(mainShell, content, MATCH_PARENT, 0, 1);

        buildMiniPlayer();
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        mp.setMargins(dp(12), dp(2), dp(12), dp(6));
        mainShell.addView(mini, mp);
        mini.setVisibility(View.GONE);

        buildTabs();
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(60));
        tp.setMargins(dp(18), dp(2), dp(18), dp(10));
        mainShell.addView(tabs, tp);

        rootFrame.addView(mainShell, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        buildFullPlayer();
        rootFrame.addView(fullOverlay, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        fullOverlay.setVisibility(View.GONE);

        setContentView(rootFrame);

        if (state != null) {
            String saved = state.getString("page", "LISTS");
            try { page = Page.valueOf(saved); } catch (IllegalArgumentException ignored) { page = Page.LISTS; }
            playlist = state.getString("playlist", "");
            term = state.getString("term", "");
            expanded = state.getBoolean("expanded");
            if(expanded)fullOverlay.setVisibility(View.VISIBLE);
            if (page == Page.DETAIL && !library.lists.containsKey(playlist)) page = Page.LISTS;
        }
        bound = bindService(new Intent(this, Playback.class), connection, BIND_AUTO_CREATE);
        updateTabs(false);
        render(false);
        if (page == Page.SEARCH && !term.isEmpty()) search(term);
        if (page == Page.DAILY) { loadMix(false,false); render(false); }
        if (state==null) acceptShare(getIntent());
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("page", page.name());
        out.putString("playlist", playlist);
        out.putString("term", term);
        out.putBoolean("expanded", expanded);
        super.onSaveInstanceState(out);
    }

    @Override protected void onStart() {
        super.onStart();
        active = true;
        library.changed = this::downloadChanged;
        library.refresh();
        main.post(clock);
    }

    @Override protected void onStop() {
        active = false;
        main.removeCallbacks(clock);
        library.changed = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        searchId++;
        lyrics.dispose();
        if (player != null) player.changed = null;
        if (bound) unbindService(connection);
        super.onDestroy();
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!active) return;
            if (library.busy() && android.os.SystemClock.uptimeMillis()>=nextRefresh) {
                nextRefresh=android.os.SystemClock.uptimeMillis()+1000;
                library.refresh();
            }
            if (player != null && player.current != null && !seeking) {
                int position = player.position();
                int dur = Math.max(1, player.duration());
                if (expanded) {
                    fullProgress.setMax(dur);
                    fullProgress.setProgress(position);
                    if(showingLyrics) lyrics.sync(position);
                    String timeText=time(position/1000);
                    if(!timeText.contentEquals(fullElapsed.getText()))fullElapsed.setText(timeText);
                }
                if (!expanded && mini.getVisibility() == View.VISIBLE) {
                    miniProgress.setMax(dur);
                    miniProgress.setProgress(position);
                }
            }
            main.postDelayed(this, expanded && showingLyrics && player!=null && player.playing?160:500);
        }
    };

    // ==================== Persistent Chrome ====================

    private void buildTabs() {
        tabs = column();
        tabs.setBackground(roundStroke(CARD_HI, LINE, dp(1), dp(30)));
        tabs.setElevation(dp(12));
        tabs.setClipToOutline(true);

        dockHolder = new FrameLayout(this);
        dockHolder.setPadding(dp(5), dp(5), dp(5), dp(5));

        // Smoothly sliding gradient capsule indicator
        tabIndicator = new View(this);
        tabIndicator.setBackground(accentPill(dp(25)));
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(120), MATCH_PARENT);
        ip.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
        dockHolder.addView(tabIndicator, ip);

        LinearLayout row = row();
        tabLists = row();
        tabLists.setGravity(Gravity.CENTER);
        tabListsIcon = new Icon(this, Mark.LIST, PURE_WHITE, 20);
        add(tabLists, tabListsIcon, 22, 24);
        add(tabLists, new Space(this), 7, 1);
        tabListsText = center("歌单", 14, PURE_WHITE, true);
        add(tabLists, tabListsText, WRAP_CONTENT, MATCH_PARENT);
        touch(tabLists, () -> { if (page != Page.LISTS) go(Page.LISTS); });
        add(row, tabLists, 0, MATCH_PARENT, 1);

        tabDownloads = row();
        tabDownloads.setGravity(Gravity.CENTER);
        tabDownloadsIcon = new Icon(this, Mark.DOWN, MUTED, 20);
        add(tabDownloads, tabDownloadsIcon, 22, 24);
        add(tabDownloads, new Space(this), 7, 1);
        tabDownloadsText = center("下载", 14, MUTED, false);
        add(tabDownloads, tabDownloadsText, WRAP_CONTENT, MATCH_PARENT);
        touch(tabDownloads, () -> { if (page != Page.DOWNLOADS) go(Page.DOWNLOADS); });
        add(row, tabDownloads, 0, MATCH_PARENT, 1);

        dockHolder.addView(row, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        add(tabs, dockHolder, MATCH_PARENT, MATCH_PARENT);
        dockHolder.post(() -> updateTabs(false));
    }

    private void updateTabs(boolean animate) {
        boolean onDownloads = page == Page.DOWNLOADS;
        tabListsIcon.setColor(onDownloads ? MUTED : PURE_WHITE);
        tabListsText.setTextColor(onDownloads ? MUTED : PURE_WHITE);
        tabListsText.setTypeface(Typeface.create("sans-serif", onDownloads ? Typeface.NORMAL : Typeface.BOLD));

        tabDownloadsIcon.setColor(onDownloads ? PURE_WHITE : MUTED);
        tabDownloadsText.setTextColor(onDownloads ? PURE_WHITE : MUTED);
        tabDownloadsText.setTypeface(Typeface.create("sans-serif", onDownloads ? Typeface.BOLD : Typeface.NORMAL));

        if (dockHolder == null || dockHolder.getWidth() <= 0) return;
        int innerW = dockHolder.getWidth() - dockHolder.getPaddingLeft() - dockHolder.getPaddingRight();
        int pillW = Math.max(dp(80), innerW / 2);
        ViewGroup.LayoutParams lp = tabIndicator.getLayoutParams();
        if (lp.width != pillW) {
            lp.width = pillW;
            tabIndicator.setLayoutParams(lp);
        }
        float targetX = onDownloads ? (innerW - pillW) : 0f;
        if (animate) {
            tabIndicator.animate().translationX(targetX).setDuration(260).setInterpolator(DOCK_EASE).start();
        } else {
            tabIndicator.animate().cancel();
            tabIndicator.setTranslationX(targetX);
        }
    }

    private void buildMiniPlayer() {
        mini = column();
        mini.setBackground(roundStroke(CARD_HI, LINE, dp(1), dp(20)));
        mini.setElevation(dp(8));
        mini.setClipToOutline(true);

        LinearLayout bar = row();
        pad(bar, 10, 10);

        FrameLayout art = new FrameLayout(this);
        art.setBackground(round(WASH, dp(13)));
        art.setClipToOutline(true);
        art.addView(new Icon(this, Mark.NOTE, GREEN, 18));
        miniCoverImg = new ImageView(this);
        art.addView(miniCoverImg, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        add(bar, art, 42, 42);

        add(bar, new Space(this), 11, 1);
        LinearLayout info = column();
        info.setGravity(Gravity.CENTER_VERTICAL);
        miniTitle = label("", 14, INK, true);
        miniSub = label("", 11, MUTED, false);
        add(info, miniTitle, MATCH_PARENT, WRAP_CONTENT);
        space(info, 3);
        add(info, miniSub, MATCH_PARENT, WRAP_CONTENT);
        add(bar, info, 0, 54, 1);

        miniToggle = button(Mark.PLAY, "播放", 17, PURE_WHITE, () -> { if (player != null) player.toggle(); });
        miniToggle.setBackground(accentPill(dp(20)));
        add(bar, miniToggle, 36, 36);
        add(bar, new Space(this), 4, 1);
        add(bar, button(Mark.NEXT, "下一首", 19, INK, () -> { if (player != null) player.skip(1); }), 38, 40);
        touch(bar, () -> { hideKeyboard(); setExpanded(true); });
        add(mini, bar, MATCH_PARENT, 58);

        miniProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        miniProgress.setProgressDrawable(createProgressDrawable());
        LinearLayout.LayoutParams mplp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(2));
        mplp.setMargins(dp(16), 0, dp(16), dp(5));
        mini.addView(miniProgress, mplp);
    }

    private android.graphics.drawable.LayerDrawable createProgressDrawable() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xff232A3C);
        GradientDrawable fg = new GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT, new int[]{GREEN, ACCENT_2});
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(
            fg, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
            new android.graphics.drawable.Drawable[]{bg, clip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        return ld;
    }

    private void buildFullPlayer() {
        fullOverlay = column();
        fullOverlay.setBackground(playerBackdrop());
        fullOverlay.setClickable(true);

        LinearLayout top = row();
        pad(top, 8, 8);
        add(top, button(Mark.COLLAPSE, "收起", 22, INK, () -> setExpanded(false)), 48, 48);
        LinearLayout modes = row();
        modes.setGravity(Gravity.CENTER);
        modes.setBackground(roundStroke(0x661C2233, 0x33FFFFFF, dp(1), dp(20)));
        modes.setPadding(dp(3), dp(3), dp(3), dp(3));
        songTab = center("歌曲", 14, PURE_WHITE, true);
        songTab.setBackground(accentPill(dp(16)));
        lyricTab = center("歌词", 14, MUTED, false);
        touch(songTab, () -> showLyrics(false));
        touch(lyricTab, () -> showLyrics(true));
        add(modes, songTab, 64, 32);
        add(modes, lyricTab, 64, 32);
        LinearLayout modesWrap = row();
        modesWrap.setGravity(Gravity.CENTER);
        modesWrap.addView(modes, new LinearLayout.LayoutParams(WRAP_CONTENT, dp(38)));
        add(top, modesWrap, 0, 52, 1);
        add(top, button(Mark.MORE, "歌曲选项", 22, INK, () -> {
            if (player != null && player.current != null) actionMenu(player.current);
        }), 48, 48);
        add(fullOverlay, top, MATCH_PARENT, 60);

        LinearLayout body = column();
        pad(body, 28, 28);
        int size = Math.min(width() - 68, Math.max(210, getResources().getConfiguration().screenHeightDp - 410));
        space(body, 20);
        FrameLayout art = new FrameLayout(this);
        art.setBackground(round(PALE, dp(24)));
        art.setClipToOutline(true);
        art.setElevation(dp(8));
        art.addView(new Icon(this, Mark.NOTE, GREEN, 64));
        fullCoverImg = new ImageView(this);
        art.addView(fullCoverImg, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        FrameLayout stage = createSwipeStage();
        coverPanel = art;
        touch(art, () -> showLyrics(true));
        art.setContentDescription("点击或左滑显示歌词");
        stage.addView(art, new FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER));
        lyrics = new LyricView(this, ms -> { if (player != null && player.ready) player.seek(ms); });
        stage.addView(lyrics, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        lyrics.setVisibility(View.GONE);
        add(body, stage, MATCH_PARENT, size);

        space(body, 32);
        fullTitle = center("", 23, INK, true);
        add(body, fullTitle, MATCH_PARENT, 36);
        fullSub = center("", 15, MUTED, false);
        add(body, fullSub, MATCH_PARENT, 28);
        space(body, 6);
        fullSourceTag = center("", 11, GREEN, true);
        fullSourceTag.setBackground(round(PALE, dp(12)));
        pad(fullSourceTag, 12, 12);
        add(body, fullSourceTag, WRAP_CONTENT, 24);

        space(body, 24);
        fullProgress = new SeekBar(this);
        fullProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { seeking = true; }
            public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                if (player != null) player.seek(bar.getProgress());
            }
            public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user) fullElapsed.setText(time(value / 1000));
            }
        });
        add(body, fullProgress, MATCH_PARENT, 36);

        LinearLayout timing = row();
        pad(timing, 12, 12);
        fullElapsed = label("0:00", 13, MUTED, false);
        fullTotal = label("0:00", 13, MUTED, false);
        add(timing, fullElapsed, 0, 22, 1);
        add(timing, fullTotal, WRAP_CONTENT, 22);
        add(body, timing, MATCH_PARENT, 22);

        space(body, 18);
        LinearLayout controls = row();
        add(controls, button(Mark.ADD, "添加到歌单", 22, MUTED, () -> {
            if (player != null && player.current != null) addTo(player.current);
        }), 0, 54, 1);
        add(controls, button(Mark.PREV, "上一首", 26, INK, () -> {
            if (player != null) player.skip(-1);
        }), 0, 58, 1.4f);
        fullToggle = button(Mark.PLAY, "播放", 30, PURE_WHITE, () -> {
            if (player != null) player.toggle();
        });
        fullToggle.setBackground(accentPill(dp(36)));
        fullToggle.setElevation(dp(8));
        add(controls, fullToggle, 72, 72);
        add(controls, button(Mark.NEXT, "下一首", 26, INK, () -> {
            if (player != null) player.skip(1);
        }), 0, 58, 1.4f);
        fullDownload = button(Mark.DOWN, "下载", 22, MUTED, () -> {
            if (player != null && player.current != null) library.download(player.current);
        });
        add(controls, fullDownload, 0, 54, 1);
        add(body, controls, MATCH_PARENT, 84);
        space(body, 8);
        fullMode = modeButton();
        add(body, fullMode, WRAP_CONTENT, 40);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);
        add(fullOverlay, scroll, MATCH_PARENT, 0, 1);
    }

    private FrameLayout createSwipeStage() {
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        final int flingPx = dp(420);
        return new FrameLayout(this) {
            private float downX, downY;
            private boolean dragging;
            private VelocityTracker velocity;

            private void ensureLyricsBound() {
                if (player != null && player.current != null) {
                    lyrics.bind(player.current, player.resolved);
                    lyrics.sync(player.position());
                }
            }

            private void applyDrag(float dx) {
                int w = Math.max(getWidth(), dp(300));
                float max = w;
                float clamped;
                if (!showingLyrics) {
                    // On cover: left swipe (dx < 0) reveals lyrics; slight resistance on right swipe.
                    clamped = dx < 0 ? Math.max(-max, dx) : Math.min(dp(36), dx * 0.18f);
                    float progress = Math.max(0f, Math.min(1f, -clamped / w));
                    if (progress > 0f && lyrics.getVisibility() != View.VISIBLE) {
                        ensureLyricsBound();
                        lyrics.setVisibility(View.VISIBLE);
                    }
                    coverPanel.animate().cancel();
                    lyrics.animate().cancel();
                    coverPanel.setTranslationX(clamped);
                    coverPanel.setAlpha(1f - 0.55f * progress);
                    lyrics.setTranslationX(w + clamped);
                    lyrics.setAlpha(0.25f + 0.75f * progress);
                } else {
                    // On lyrics: right swipe (dx > 0) reveals cover; slight resistance on left swipe.
                    clamped = dx > 0 ? Math.min(max, dx) : Math.max(-dp(36), dx * 0.18f);
                    float progress = Math.max(0f, Math.min(1f, clamped / w));
                    if (progress > 0f && coverPanel.getVisibility() != View.VISIBLE) {
                        coverPanel.setVisibility(View.VISIBLE);
                    }
                    coverPanel.animate().cancel();
                    lyrics.animate().cancel();
                    lyrics.setTranslationX(clamped);
                    lyrics.setAlpha(1f - 0.55f * progress);
                    coverPanel.setTranslationX(-w + clamped);
                    coverPanel.setAlpha(0.25f + 0.75f * progress);
                }
            }

            private void finishDrag(float dx, float vx) {
                int w = Math.max(getWidth(), dp(300));
                boolean switchTo;
                if (!showingLyrics) {
                    switchTo = dx < -w * 0.22f || vx < -flingPx;
                } else {
                    switchTo = !(dx > w * 0.22f || vx > flingPx);
                }
                animateStageTo(switchTo, true);
            }

            @Override public boolean onInterceptTouchEvent(MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        dragging = false;
                        if (velocity != null) velocity.recycle();
                        velocity = VelocityTracker.obtain();
                        velocity.addMovement(e);
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (velocity != null) velocity.addMovement(e);
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                            dragging = true;
                            ViewParent p = getParent();
                            if (p != null) p.requestDisallowInterceptTouchEvent(true);
                            return true;
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        dragging = false;
                        if (velocity != null) { velocity.recycle(); velocity = null; }
                        break;
                }
                return false;
            }

            @Override public boolean onTouchEvent(MotionEvent e) {
                if (velocity == null) velocity = VelocityTracker.obtain();
                velocity.addMovement(e);
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX;
                        if (!dragging && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(e.getRawY() - downY) * 1.2f) {
                            dragging = true;
                            ViewParent p = getParent();
                            if (p != null) p.requestDisallowInterceptTouchEvent(true);
                        }
                        if (dragging) applyDrag(dx);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float totalDx = e.getRawX() - downX;
                        velocity.computeCurrentVelocity(1000);
                        float vx = velocity.getXVelocity();
                        velocity.recycle();
                        velocity = null;
                        ViewParent p = getParent();
                        if (p != null) p.requestDisallowInterceptTouchEvent(false);
                        if (dragging) finishDrag(totalDx, vx);
                        dragging = false;
                        return true;
                }
                return super.onTouchEvent(e);
            }
        };
    }

    private void updateModeTabs(boolean show) {
        songTab.setTextColor(show ? MUTED : PURE_WHITE);
        lyricTab.setTextColor(show ? PURE_WHITE : MUTED);
        songTab.setBackground(show ? null : accentPill(dp(16)));
        lyricTab.setBackground(show ? accentPill(dp(16)) : null);
        songTab.setTypeface(show ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
        lyricTab.setTypeface(show ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private void animateStageTo(boolean show, boolean fromDrag) {
        boolean changed = show != showingLyrics;
        showingLyrics = show;
        updateModeTabs(show);
        int w = Math.max(((View) coverPanel.getParent()).getWidth(), dp(300));
        View enter = show ? lyrics : coverPanel;
        View exit = show ? coverPanel : lyrics;
        enter.animate().cancel();
        exit.animate().cancel();
        if (enter.getVisibility() != View.VISIBLE) {
            enter.setTranslationX(show ? w : -w);
            enter.setAlpha(0.25f);
            enter.setVisibility(View.VISIBLE);
        }
        if (changed && show) updateFullPlayer();
        if (exit.getVisibility() == View.VISIBLE) {
            exit.animate().withLayer()
                .translationX(show ? -w : w)
                .alpha(0f)
                .setDuration(fromDrag ? 210 : 230)
                .setInterpolator(DOCK_EASE)
                .withEndAction(() -> {
                    if (showingLyrics == show) {
                        exit.setVisibility(View.GONE);
                        exit.setTranslationX(0f);
                        exit.setAlpha(1f);
                    }
                }).start();
        }
        enter.animate().withLayer()
            .translationX(0f)
            .alpha(1f)
            .setDuration(fromDrag ? 210 : 230)
            .setInterpolator(DOCK_EASE)
            .start();
    }

    private void showLyrics(boolean show) {
        if (show == showingLyrics) return;
        animateStageTo(show, false);
    }

    private void setExpanded(boolean open) {
        if (open && (player == null || player.current == null)) return;
        if (expanded == open) return;
        expanded = open;
        fullOverlay.animate().cancel();
        float distance=dp(46);
        if(open) {
            updateFullPlayer();
            if(fullOverlay.getVisibility()!=View.VISIBLE) {
                fullOverlay.setTranslationY(distance); fullOverlay.setAlpha(.6f);
                fullOverlay.setVisibility(View.VISIBLE);
            }
            fullOverlay.animate().withLayer().translationY(0).alpha(1f).setDuration(200).setInterpolator(EASE).start();
        } else {
            fullOverlay.animate().withLayer().translationY(distance).alpha(0f).setDuration(160).setInterpolator(EASE)
                .withEndAction(() -> { if(!expanded) fullOverlay.setVisibility(View.GONE); }).start();
        }
    }

    private void playerChanged() {
        refreshMode(fullMode);
        refreshMode(listMode);
        if (player == null || player.current == null) {
            if (expanded) setExpanded(false);
            if (mini.getVisibility() == View.VISIBLE) {
                mini.animate().alpha(0f).setDuration(160).withEndAction(() -> mini.setVisibility(View.GONE)).start();
            }
            lastPlayedShown = null;
            if (activeAdapter != null) activeAdapter.notifyDataSetChanged();
            return;
        }
        Song song = player.current;
        boolean playingOrLoading = player.playing || player.loading;
        Mark mark = playingOrLoading ? Mark.PAUSE : Mark.PLAY;
        String sub = player.loading ? "正在加载音源…" : song.artist;

        if (mini.getVisibility() != View.VISIBLE) {
            mini.setAlpha(0f);
            mini.setVisibility(View.VISIBLE);
            mini.animate().alpha(1f).setDuration(200).setInterpolator(EASE).start();
        }
        miniTitle.setText(song.name);
        miniSub.setText(sub);
        miniToggle.set(mark, PURE_WHITE);
        miniProgress.setMax(Math.max(1, player.duration()));
        miniProgress.setProgress(player.position());
        if (!song.equals(miniCoverSong)) {
            miniCoverSong = song;
            Art.cover(miniCoverImg, song, 128);
        }

        if (expanded || fullOverlay.getVisibility() == View.VISIBLE) updateFullPlayer();

        if (!song.equals(lastPlayedShown)) {
            lastPlayedShown = song;
            if (activeAdapter != null) activeAdapter.notifyDataSetChanged();
        }
    }

    private void updateFullPlayer() {
        if (player == null || player.current == null) return;
        Song song = player.current;
        boolean playingOrLoading = player.playing || player.loading;
        fullTitle.setText(song.name);
        fullSub.setText(player.loading ? "正在连接音源…" : song.artist);
        String tag = player.activeTag.isEmpty() ? song.label() : player.activeTag;
        fullSourceTag.setText(tag);
        if(showingLyrics){
            lyrics.bind(song,player.resolved);
            lyrics.sync(player.position());
        }
        fullToggle.set(playingOrLoading ? Mark.PAUSE : Mark.PLAY, PURE_WHITE);
        int dur = Math.max(1, player.duration());
        int pos = player.position();
        if (!seeking) {
            fullProgress.setMax(dur);
            fullProgress.setProgress(pos);
            fullElapsed.setText(time(pos / 1000));
        }
        fullTotal.setText(time(dur / 1000));
        fullProgress.setEnabled(player.ready);
        updateDownloadIcon(fullDownload, song);
        if (!song.equals(fullCoverSong)) {
            fullCoverSong = song;
            Art.cover(fullCoverImg, song, 640);
        }
    }

    // ==================== Navigation ====================

    private void go(Page target) {
        hideKeyboard();
        endSelection();
        if (expanded) setExpanded(false);
        boolean animate = target != page;
        page = target;
        updateTabs(true);
        render(animate);
    }

    @Override public void onBackPressed() {
        if (expanded) { setExpanded(false); return; }
        if (selecting) { endSelection();render(false);return; }
        switch (page) {
            case DAILY:
            case DETAIL: go(Page.LISTS); break;
            case SEARCH:
            case HISTORY: go(Page.LISTS); break;
            case DOWNLOADS: go(Page.LISTS); break;
            default: moveTaskToBack(true);
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(rootFrame.getWindowToken(), 0);
        if (query != null) query.clearFocus();
    }

    private void render(boolean animate) {
        content.animate().cancel();
        content.removeAllViews();
        activeAdapter = null;
        activeList = null;
        listMode = null;
        query = null;
        searchResultsHost = null;
        chipRow = null;
        chipViews.clear();
        sortChip = null;
        sortChipIcon = null;
        sortChipText = null;
        loadMoreBtn = null;
        searchCountBanner = null;
        searchStatusText = null;
        searchSpinner = null;

        switch (page) {
            case LISTS: playlists(); break;
            case DAILY: dailyPage(); break;
            case DETAIL: detail(); break;
            case DOWNLOADS: downloads(); break;
            case SEARCH: searchPage(); break;
            case HISTORY:
                title("最近播放", true, null);
                if (library.recent.isEmpty()) empty(Mark.HISTORY, "还没有播放记录", "去搜索", () -> openSearch(true));
                else songs(new ArrayList<>(library.recent), null);
                break;
        }
        if (animate) {
            content.setAlpha(.7f);
            content.setTranslationY(dp(6));
            content.animate().alpha(1f).translationY(0f).setDuration(155).setInterpolator(EASE).start();
        } else {
            content.setAlpha(1f);
            content.setTranslationY(0f);
        }
    }

    private void openSearch(boolean focusKeyboard) {
        go(Page.SEARCH);
        if (focusKeyboard && query != null) {
            query.requestFocus();
            query.postDelayed(() -> {
                if (query != null && query.hasFocus()) {
                    InputMethodManager imm = getSystemService(InputMethodManager.class);
                    if (imm != null) imm.showSoftInput(query, 0);
                }
            }, 140);
        }
    }

    // ==================== Shared Chrome Builders ====================

    private void title(String text, boolean back, View action) {
        LinearLayout bar = row();
        pad(bar, back ? 4 : 20, 12);
        if (back) add(bar, button(Mark.BACK, "返回", 22, INK, this::onBackPressed), 44, 48);
        add(bar, label(text, back ? 21 : 26, INK, true), 0, 62, 1);
        if (action != null) add(bar, action, action instanceof Icon ? 46 : WRAP_CONTENT, 44);
        add(content, bar, MATCH_PARENT, 62);
    }

    private View searchBarTrigger() {
        LinearLayout holder = row();
        pad(holder, 20, 20);
        LinearLayout box = row();
        pad(box, 14, 14);
        box.setBackground(roundStroke(WASH, LINE, dp(1), dp(18)));
        add(box, new Icon(this, Mark.SEARCH, MUTED, 19), 22, 42);
        add(box, label("  搜索歌曲、歌手", 14, MUTED, false), 0, 42, 1);
        touch(box, () -> openSearch(true));
        add(holder, box, MATCH_PARENT, 46);
        return holder;
    }

    // ==================== Playlists Page (Main Home) ====================

    private static final int OPEN_LIST=74;
    private long nextRefresh;
    private List<Song> daily=new ArrayList<>();
    private boolean loadingMix;
    private TextView mixButton;
    private boolean selecting;
    private final Set<String> chosenLists=new LinkedHashSet<>();
    private final Set<Song> chosenTracks=new LinkedHashSet<>();
    private TextView countLabel,deleteButton,allButton;
    private BaseAdapter selectionAdapter;
    private LyricView lyrics;
    private FrameLayout coverPanel;
    private TextView songTab,lyricTab;
    private boolean showingLyrics;

    private void acceptShare(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction())) return;
        CharSequence text=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if(text!=null) importSheet(text.toString());
        intent.setAction(Intent.ACTION_MAIN);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        acceptShare(intent);
    }

    private void importSheet(String shared) {
        Sheet sheet=new Sheet("导入歌单");
        LinearLayout body=sheet.body;
        pad(body,10,10);
        TextView note=label("粘贴公开链接或分享文案，也可按「歌手 - 歌名」每行粘贴一首。",14,MUTED,false);
        note.setSingleLine(false);
        note.setLineSpacing(dp(3),1f);
        add(body,note,MATCH_PARENT,WRAP_CONTENT);
        space(body,14);
        EditText input=new EditText(this);
        input.setTextSize(15);
        input.setHint("QQ 音乐、网易云、酷狗、酷我、Apple Music、Spotify、YouTube Music");
        input.setHintTextColor(MUTED);
        input.setTextColor(INK);
        input.setGravity(Gravity.TOP|Gravity.START);
        input.setBackground(round(WASH,dp(14)));
        input.setPadding(dp(14),dp(12),dp(14),dp(12));
        input.setText(shared);
        add(body,input,MATCH_PARENT,108);
        space(body,16);
        TextView fetch=center("读取歌单",16,PURE_WHITE,true);
        fetch.setBackground(accentPill(dp(24)));
        touch(fetch,() -> {
            String text=input.getText().toString().trim();
            if(text.isEmpty()){input.setError("请粘贴歌单内容");return;}
            sheet.dialog.dismiss();
            readPlaylist(text,null);
        });
        add(body,fetch,MATCH_PARENT,48);
        sheet.option(Mark.IMPORT,"从文件导入",() -> {
            Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE);
            try { startActivityForResult(picker,OPEN_LIST); }
            catch(ActivityNotFoundException e) { library.toast("未找到文件选择器"); }
        });
        add(body,label("CSV  /  TXT  /  M3U  /  M3U8  /  JSON",12,MUTED,false),MATCH_PARENT,26);
        sheet.dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        sheet.show();
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==OPEN_LIST && result==RESULT_OK && data!=null && data.getData()!=null)
            readPlaylist(null,data.getData());
    }

    private void readPlaylist(String text,android.net.Uri uri) {
        Sheet loading=new Sheet("正在读取歌单");
        add(loading.body,new ProgressBar(this),32,32);
        space(loading.body,22);
        loading.show();
        java.util.concurrent.Future<?> task=Catalog.io.submit(() -> {
            try {
                Playlists parsed;
                if(uri==null) parsed=Playlists.from(text,null);
                else {
                    String name="文件歌单";
                    String col=android.provider.OpenableColumns.DISPLAY_NAME;
                    try(android.database.Cursor cursor=getContentResolver().query(uri,new String[]{col},null,null,null)){
                        if(cursor!=null && cursor.moveToFirst() && !cursor.isNull(0))name=cursor.getString(0);
                    }
                    try(java.io.InputStream in=getContentResolver().openInputStream(uri)) {
                        if(in==null)throw new java.io.IOException("无法打开文件");
                        parsed=Playlists.from(Playlists.readFile(in),name);
                    }
                }
                main.post(() -> {
                    if(isDestroyed() || !loading.dialog.isShowing())return;
                    loading.dialog.dismiss();
                    preview(parsed);
                });
            } catch(Exception e) {
                main.post(() -> {
                    if(isDestroyed() || !loading.dialog.isShowing())return;
                    loading.dialog.dismiss();
                    String reason=e.getClass()==java.io.IOException.class ? e.getMessage() :
                        "读取失败，请检查网络、歌单的公开状态或文件格式。";
                    new android.app.AlertDialog.Builder(this, android.app.AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle("未能导入").setMessage(reason)
                        .setNegativeButton("取消",null).setPositiveButton("返回修改",(d,w)->importSheet(text)).show();
                });
            }
        });
        loading.dialog.setOnDismissListener(d -> task.cancel(true));
    }

    private void preview(Playlists parsed) {
        Sheet sheet=new Sheet("确认导入");
        pad(sheet.body,10,10);
        String title=parsed.title;
        for(int n=2;library.lists.containsKey(title);n++) title=parsed.title+" ("+n+")";
        EditText name=new EditText(this);
        name.setText(title);
        name.setHint("歌单名称");
        name.setTextSize(17);
        name.setSingleLine();
        name.setBackground(round(WASH,dp(12)));
        pad(name,14,14);
        add(sheet.body,name,MATCH_PARENT,48);
        int count=parsed.songs.size();
        int skipped=parsed.expected-count;
        String summary=count+" 首  ·  保留原顺序"+(skipped>0?"  ·  重复或缺失 "+skipped+" 首":"");
        add(sheet.body,label(summary,14,GREEN,true),MATCH_PARENT,44);
        if(parsed.songs.get(0).source==Source.IMPORT) {
            TextView hint=label("按公开页面或清单导入，播放时匹配音源。若曲目不全，可改用导出文件。",13,MUTED,false);
            hint.setSingleLine(false);
            add(sheet.body,hint,MATCH_PARENT,WRAP_CONTENT);
            space(sheet.body,8);
        }
        int visible=Math.min(4,count);
        for(int i=0;i<visible;i++){
            int index=(i==3 && count>4)?count-1:i;
            Song song=parsed.songs.get(index);
            add(sheet.body,label((index+1)+"    "+song.name+"  ·  "+song.artist,14,INK,false),MATCH_PARENT,32);
            if(i==2 && count>4)add(sheet.body,label(" …",14,MUTED,false),MATCH_PARENT,20);
        }
        space(sheet.body,16);
        TextView save=center("导入 "+count+" 首歌曲",16,PURE_WHITE,true);
        save.setBackground(accentPill(dp(24)));
        touch(save,() -> {
            String value=name.getText().toString().trim();
            if(value.isEmpty() || library.lists.containsKey(value)) { name.setError("请输入未使用的歌单名称");return; }
            library.lists.put(value,new ArrayList<>(parsed.songs));
            library.saveLists();
            playlist=value;
            sheet.dialog.dismiss();
            go(Page.DETAIL);
        });
        add(sheet.body,save,MATCH_PARENT,48);
        sheet.show();
    }

    private void loadMix(boolean shuffle,boolean playAfter) {
        if(loadingMix)return;
        loadingMix=true;
        if(mixButton!=null)mixButton.setText("正在更新…");
        Catalog.io.execute(() -> {
            List<Song> fresh=new ArrayList<>();
            try { fresh.addAll(DailyMix.load(library.prefs,shuffle)); }
            catch(Exception e) { Log.w("Leno","Daily charts unavailable",e); }
            main.post(() -> {
                if(isDestroyed())return;
                loadingMix=false;
                if(!fresh.isEmpty()) daily=fresh;
                if(page!=Page.DAILY)return;
                if(fresh.isEmpty())library.toast("暂时无法获取新歌榜和热歌榜");
                render(false);
                if(playAfter && !daily.isEmpty())playAll(daily);
            });
        });
    }

    private void dailyPage() {
        mixButton=center(loadingMix?"正在更新…":"换一批",14,GREEN,true);
        pad(mixButton,8,8);
        touch(mixButton,() -> loadMix(true,false));
        title("每日推荐",true,mixButton);
        if(daily.isEmpty()) {
            if(loadingMix){space(content,80);add(content,new ProgressBar(this),34,34);}
            else empty(Mark.REFRESH,"无法加载推荐歌曲","重新加载",() -> {loadMix(true,false);render(false);});
            return;
        }
        playAllBar(daily);
        songs(daily,null);
    }

    private void showMix(boolean playAfter) {
        loadMix(false,playAfter);
        go(Page.DAILY);
    }

    private void mixCard(LinearLayout host) {
        LinearLayout wrap=row();
        pad(wrap,20,20);
        FrameLayout card=new FrameLayout(this);
        card.setBackground(roundStroke(0xff2E1429, 0x44FF6B86, dp(1), dp(22)));
        card.setElevation(dp(8));
        card.setClipToOutline(true);
        card.addView(new MixArt(this));
        LinearLayout text=column();
        text.setGravity(Gravity.CENTER_VERTICAL);
        pad(text,20,14);
        add(text,label("每日推荐",22,PURE_WHITE,true),WRAP_CONTENT,32);
        add(text,label("新歌榜  ·  热歌榜",12,0xffFFD0DC,false),WRAP_CONTENT,22);
        LinearLayout play=pill(Mark.PLAY,"随机听",true,() -> showMix(true));
        space(text,6);
        add(text,play,WRAP_CONTENT,32);
        card.addView(text);
        touch(card,() -> showMix(false));
        add(wrap,card,MATCH_PARENT,118);
        space(host,10);
        add(host,wrap,MATCH_PARENT,118);
        space(host,12);
    }

    private void beginSelection() {
        int first=activeList==null?0:activeList.getFirstVisiblePosition()-activeList.getHeaderViewsCount();
        int offset=activeList==null || activeList.getChildCount()==0?0:activeList.getChildAt(0).getTop();
        selecting=true;
        render(false);
        if(first>=0 && activeList!=null)activeList.setSelectionFromTop(first,offset);
    }

    private void endSelection() {
        selecting=false;
        chosenLists.clear(); chosenTracks.clear();
        selectionAdapter=null;
    }

    private void batchHeader() {
        LinearLayout bar=row();
        pad(bar,10,10);
        TextView cancel=center("取消",15,MUTED,false);
        touch(cancel,() -> {endSelection();render(false);});
        add(bar,cancel,60,46);
        countLabel=center("选择项目",17,INK,true);
        add(bar,countLabel,0,46,1);
        allButton=center("全选",15,GREEN,true);
        touch(allButton,() -> {
            boolean clear=selectionSize()==selectionTotal();
            chosenTracks.clear(); chosenLists.clear();
            if(!clear) {
                if(page==Page.LISTS)chosenLists.addAll(library.lists.keySet());
                else chosenTracks.addAll(batchTracks());
            }
            selectionChanged();
        });
        add(bar,allButton,72,46);
        add(content,bar,MATCH_PARENT,60);
    }
    private void batchFooter() {
        deleteButton=center("删除",16,DANGER,true);
        deleteButton.setBackground(roundStroke(DANGER_BG, 0x44FF6B6B, dp(1), dp(22)));
        touch(deleteButton,this::removeBatch);
        LinearLayout wrap=row();
        pad(wrap,20,20);
        add(wrap,deleteButton,MATCH_PARENT,44);
        add(content,wrap,MATCH_PARENT,62);
        selectionChanged();
    }
    private List<Song> batchTracks() {
        return page==Page.DOWNLOADS ? library.downloads().stream()
            .filter(s -> library.progress(s).status!=Status.STARTING).collect(Collectors.toList())
            : library.lists.get(playlist);
    }
    private int selectionSize(){ return page==Page.LISTS?chosenLists.size():chosenTracks.size(); }
    private int selectionTotal(){return page==Page.LISTS?library.lists.size():batchTracks().size();}
    private void selectionChanged() {
        int n=selectionSize();
        countLabel.setText("已选 "+n+" 项");
        allButton.setText(n>0 && n==selectionTotal()?"取消全选":"全选");
        deleteButton.setText((page==Page.DETAIL?"从歌单移除":page==Page.LISTS?"删除歌单":"删除下载")+(n>0?"  ("+n+")":""));
        deleteButton.setEnabled(n>0);
        deleteButton.setAlpha(n>0?1f:.45f);
        if(selectionAdapter!=null)selectionAdapter.notifyDataSetChanged();
        if(activeAdapter!=null)activeAdapter.notifyDataSetChanged();
    }
    private void removeBatch() {
        int count=selectionSize();
        if(count==0)return;
        String question=page==Page.DOWNLOADS?"删除选中的 "+count+" 项下载？相应的本地音频文件也会删除。":
            page==Page.LISTS?"删除选中的 "+count+" 个歌单？已下载文件会保留。":
            "从「"+playlist+"」移除 "+count+" 首歌曲？已下载文件会保留。";
        confirm(question,() -> {
            if(page==Page.DOWNLOADS) {
                Set<Song> remove=new LinkedHashSet<>(chosenTracks);
                endSelection();
                library.removeDownloads(remove);
            } else {
                if(page==Page.LISTS)library.lists.keySet().removeAll(chosenLists);
                else library.lists.get(playlist).removeIf(chosenTracks::contains);
                library.saveLists();
                endSelection();
            }
            render(false);
        });
    }

    private void playlists() {
        LinearLayout head=column();
        if(selecting)batchHeader();
        else {
            LinearLayout top=row();
            pad(top,20,12);
            add(top,new Icon(this,Mark.LOGO,GREEN,26),28,44);
            add(top,new Space(this),9,1);
            add(top,label("我的歌单",25,INK,true),0,60,1);
            add(top,button(Mark.HISTORY,"最近播放",22,INK,() -> go(Page.HISTORY)),44,44);
            add(content,top,MATCH_PARENT,62);
            add(content,searchBarTrigger(),MATCH_PARENT,52);
            mixCard(head);
            LinearLayout actions=row();
            pad(actions,20,14);
            add(actions,pill(Mark.PLUS,"新建",true,() -> editList(null,null)),WRAP_CONTENT,38);
            add(actions,new Space(this),10,1);
            add(actions,pill(Mark.IMPORT,"导入",false,() -> importSheet("")),WRAP_CONTENT,38);
            add(actions,new Space(this),0,1,1);
            if (!library.lists.isEmpty()) {
                TextView manage=center("管理",14,GREEN,true);
                touch(manage,this::beginSelection);
                add(actions,manage,54,44);
            }
            add(head,actions,MATCH_PARENT,50);
            space(head,8);
        }
        if(library.lists.isEmpty()) {
            add(content,head,MATCH_PARENT,WRAP_CONTENT);
            empty(Mark.LIST,"从其他平台导入，或创建你的第一张歌单",null,null);
            return;
        }
        List<String> titles=new ArrayList<>(library.lists.keySet());
        activeList=makeListView();
        if(!selecting)activeList.addHeaderView(head,null,false);
        selectionAdapter=new BaseAdapter(){
            @Override public int getCount(){return titles.size();}
            @Override public String getItem(int pos){return titles.get(pos);}
            @Override public long getItemId(int pos){return pos;}
            @Override public View getView(int pos,View view,ViewGroup parent){
                LinearLayout row;
                if(view==null) {
                    row=row();
                    row.setLayoutParams(new AbsListView.LayoutParams(MATCH_PARENT,dp(80)));
                    pad(row,20,16);
                    add(row,cover(null,13,24,160),60,60);
                    add(row,new Space(MainActivity.this),14,1);
                    add(row,pair("","",17),0,66,1);
                    add(row,new Icon(MainActivity.this,Mark.RIGHT,MUTED,20),30,46);
                    touch(row,() -> {});
                } else row=(LinearLayout)view;
                String title=getItem(pos);
                List<Song> songs=library.lists.get(title);
                if(songs==null)return row;
                Art.cover((ImageView)((FrameLayout)row.getChildAt(0)).getChildAt(1),songs.isEmpty()?null:songs.get(0),160);
                LinearLayout info=(LinearLayout)row.getChildAt(2);
                ((TextView)info.getChildAt(0)).setText(title);
                ((TextView)info.getChildAt(2)).setText(songs.size()+" 首歌曲");
                boolean checked=chosenLists.contains(title);
                ((Icon)row.getChildAt(3)).set(selecting?(checked?Mark.CHECK:Mark.CIRCLE):Mark.RIGHT,checked?GREEN:MUTED);
                row.setOnClickListener(v -> {
                    if(selecting){if(!chosenLists.add(title))chosenLists.remove(title);selectionChanged();}
                    else {playlist=title;go(Page.DETAIL);}
                });
                row.setOnLongClickListener(v -> {chosenLists.add(title);beginSelection();return true;});
                return row;
            }
        };
        activeList.setAdapter(selectionAdapter);
        add(content,activeList,MATCH_PARENT,0,1);
        if(selecting)batchFooter();
    }

    private void detail() {
        if(selecting) {
            batchHeader();
            songs(new ArrayList<>(library.lists.get(playlist)),null);
            batchFooter(); return;
        }
        Icon options = button(Mark.MORE, "歌单选项", 24, INK, () -> {
            Sheet sheet = new Sheet(playlist);
            if(!library.lists.get(playlist).isEmpty())sheet.option(Mark.CHECK,"批量移除歌曲",this::beginSelection);
            sheet.option(Mark.EDIT, "重命名", () -> editList(playlist, null));
            sheet.option(Mark.TRASH, "删除歌单", () -> confirm("删除歌单「" + playlist + "」？已下载的文件会保留。", () -> {
                library.lists.remove(playlist);
                library.saveLists();
                go(Page.LISTS);
            }));
            sheet.show();
        });
        title("歌单详情", true, options);
        List<Song> saved = library.lists.get(playlist);
        if (saved == null) { go(Page.LISTS); return; }

        LinearLayout intro = row();
        pad(intro, 20, 20);
        FrameLayout art = cover(saved.isEmpty() ? null : saved.get(0), 16, 35, 280);
        art.setElevation(dp(3));
        add(intro, art, 100, 100);
        add(intro, new Space(this), 18, 1);
        LinearLayout info = column();
        info.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = label(playlist, 22, INK, true);
        name.setSingleLine(false);
        name.setMaxLines(2);
        add(info, name, MATCH_PARENT, WRAP_CONTENT);
        space(info, 6);
        long duration = 0;
        for (Song s : saved) duration += s.seconds;
        long minutes=(duration+30)/60;
        String length=minutes>=60?minutes/60+" 小时 "+minutes%60+" 分钟":minutes+" 分钟";
        add(info, label(saved.size() + " 首歌曲" + (duration > 0 ? "   ·   " + length : ""),
            13, MUTED, false), MATCH_PARENT, 24);
        add(intro, info, 0, WRAP_CONTENT, 1);
        add(content, intro, MATCH_PARENT, 122);

        if (saved.isEmpty()) empty(Mark.NOTE, "歌单还是空的", "去搜索", () -> openSearch(true));
        else {
            playAllBar(saved);
            songs(new ArrayList<>(saved), null);
        }
    }

    // ==================== Downloads Page ====================

    private void downloads() {
        if(selecting) {
            batchHeader();
            songs(batchTracks(),null);
            batchFooter(); return;
        }
        Icon searchBtn = button(Mark.SEARCH, "搜索歌曲", 22, INK, () -> openSearch(true));
        LinearLayout actions=row();
        add(actions,searchBtn,48,44);
        if(!library.downloads().isEmpty()) {
            TextView edit=center("管理",14,GREEN,true);
            touch(edit,this::beginSelection);
            add(actions,edit,52,44);
        }
        title("我的下载",false,actions);
        List<Song> all = library.downloads();
        if (all.isEmpty()) {
            empty(Mark.DOWN, "还没有下载的歌曲", "去搜索", () -> openSearch(true));
            return;
        }
        List<Song> done = all.stream().filter(s -> library.progress(s).status == Status.DONE).collect(Collectors.toList());
        renderedDownloadCount = done.size();
        if (!done.isEmpty()) playAllBar(done);
        TextView path = label("存储位置    Music / LenoMusic", 13, MUTED, false);
        pad(path, 20, 16);
        add(content, path, MATCH_PARENT, 34);
        songs(all, null);
    }

    // ==================== Search Page (All 5 Desktop Sources) ====================

    private void searchPage() {
        LinearLayout top = row();
        pad(top, 4, 8);
        add(top, button(Mark.BACK, "返回", 22, INK, this::onBackPressed), 42, 48);

        LinearLayout field = row();
        field.setBackground(roundStroke(WASH, LINE, dp(1), dp(18)));
        pad(field, 12, 0);
        add(field, new Icon(this, Mark.SEARCH, MUTED, 19), 22, 42);
        query = new EditText(this);
        query.setBackground(null);
        query.setSingleLine();
        query.setTextSize(16);
        query.setTextColor(INK);
        query.setHint("搜索歌曲、歌手");
        query.setHintTextColor(MUTED);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        query.setText(term);
        query.setSelection(term.length());
        pad(query, 8, 0);
        query.setOnEditorActionListener((v, id, event) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                search(v.getText().toString());
                return true;
            }
            return false;
        });
        add(field, query, 0, 46, 1);
        add(field, button(Mark.CLOSE, "清空", 18, MUTED, () -> {
            term = "";
            searchId++;
            results.clear();
            nextPages.clear();
            sourceTotals.clear();
            sourceMore.clear();
            heatScores.clear();
            failures.clear();
            filter = null;
            loadingMore = false;
            render(false);
            if (query != null) {
                query.requestFocus();
                getSystemService(InputMethodManager.class).showSoftInput(query, 0);
            }
        }), 38, 44);
        add(top, field, 0, 46, 1);

        TextView submit = center("搜索", 15, GREEN, true);
        touch(submit, () -> search(query.getText().toString()));
        add(top, submit, 54, 46);
        add(content, top, MATCH_PARENT, 64);

        if (term.isEmpty()) {
            JSONArray history = library.array("terms");
            if (history.length() > 0) {
                add(content, section("最近搜索", Mark.TRASH, "清空", () -> {
                    library.prefs.edit().remove("terms").apply();
                    render(false);
                }), MATCH_PARENT, 50);
                LinearLayout items = column();
                for (int i = 0; i < history.length(); i++) {
                    String old = history.optString(i);
                    LinearLayout row = row();
                    pad(row, 20, 20);
                    add(row, new Icon(this, Mark.HISTORY, MUTED, 17), 24, 40);
                    add(row, label("  " + old, 15, INK, false), 0, 46, 1);
                    touch(row, () -> search(old));
                    add(items, row, MATCH_PARENT, 46);
                }
                scroll(items);
            } else {
                empty(Mark.SEARCH, "同时搜索 网易云 / 酷我 / QQ / 酷狗 / 音乐库", null, null);
            }
            return;
        }

        // Horizontally scrollable filter chips + Heat/Default sort toggle
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipRow = row();
        pad(chipRow, 20, 20);
        sortChip = row();
        sortChip.setGravity(Gravity.CENTER);
        pad(sortChip, 12, 12);
        sortChipIcon = new Icon(this, Mark.FIRE, PURE_WHITE, 14);
        sortChipText = label("热度", 13, PURE_WHITE, true);
        add(sortChip, sortChipIcon, 16, 24);
        add(sortChip, new Space(this), 4, 1);
        add(sortChip, sortChipText, WRAP_CONTENT, 32);
        touch(sortChip, () -> {
            sortByHeat = !sortByHeat;
            updateSortChip();
            updateSearchResultsView();
        });
        updateSortChip();
        add(chipRow, sortChip, WRAP_CONTENT, 32);
        add(chipRow, new Space(this), 8, 1);
        addChip("ALL", null);
        for (Source s : ALL_SOURCES) addChip(s.name(), s);
        chipScroll.addView(chipRow);
        add(content, chipScroll, MATCH_PARENT, 46);

        searchCountBanner = label("", 12, DIM, false);
        pad(searchCountBanner, 20, 20);
        add(content, searchCountBanner, MATCH_PARENT, 24);

        searchResultsHost = column();
        add(content, searchResultsHost, MATCH_PARENT, 0, 1);

        // Persistent status header + ListView updated in-place as each source responds
        LinearLayout statusBox = column();
        statusBox.setGravity(Gravity.CENTER);
        searchSpinner = new ProgressBar(this);
        add(statusBox, searchSpinner, 32, 32);
        searchStatusText = center("正在搜索全部 5 个音源…", 14, MUTED, false);
        add(statusBox, searchStatusText, MATCH_PARENT, 46);
        add(searchResultsHost, statusBox, MATCH_PARENT, WRAP_CONTENT);

        activeList = makeListView();
        LinearLayout footerWrap = column();
        footerWrap.setPadding(dp(20), dp(10), dp(20), dp(22));
        loadMoreBtn = center("加载更多结果", 14, INK, true);
        loadMoreBtn.setBackground(roundStroke(WASH, LINE, dp(1), dp(22)));
        touch(loadMoreBtn, this::loadMoreSearch);
        add(footerWrap, loadMoreBtn, MATCH_PARENT, 44);
        activeList.addFooterView(footerWrap, null, false);
        loadMoreBtn.setVisibility(View.GONE);

        activeAdapter = new SongAdapter(new ArrayList<>());
        activeList.setAdapter(activeAdapter);
        add(searchResultsHost, activeList, MATCH_PARENT, 0, 1);

        updateSearchResultsView();
    }

    private void updateSortChip() {
        if (sortChip == null) return;
        sortChip.setBackground(sortByHeat ? accentPill(dp(18)) : roundStroke(WASH, LINE, dp(1), dp(18)));
        sortChipIcon.set(sortByHeat ? Mark.FIRE : Mark.ORDER, sortByHeat ? PURE_WHITE : MUTED);
        sortChipText.setText(sortByHeat ? "热度" : "综合");
        sortChipText.setTextColor(sortByHeat ? PURE_WHITE : MUTED);
    }

    private void addChip(String key, Source source) {
        TextView v = center(source == null ? "全部" : source.label, 13, MUTED, false);
        v.setMinWidth(dp(64));
        pad(v, 14, 14);
        v.setBackground(roundStroke(WASH, LINE, dp(1), dp(18)));
        touch(v, () -> {
            filter = source;
            updateChips();
            updateSearchResultsView();
        });
        chipViews.put(key, v);
        add(chipRow, v, WRAP_CONTENT, 32);
        add(chipRow, new Space(this), 8, 1);
    }

    private void updateChips() {
        for (Map.Entry<String, TextView> e : chipViews.entrySet()) {
            String key = e.getKey();
            TextView v = e.getValue();
            boolean on = ("ALL".equals(key) && filter == null)
                || (filter != null && filter.name().equals(key));
            String base;
            int count = 0;
            if ("ALL".equals(key)) {
                base = "全部";
                for (List<Song> l : results.values()) count += l.size();
            } else {
                Source s = Source.valueOf(key);
                base = s.label;
                List<Song> l = results.get(s);
                if (l != null) count = l.size();
            }
            v.setText(count > 0 ? base + " " + count : base);
            v.setTextColor(on ? PURE_WHITE : MUTED);
            v.setTypeface(Typeface.create("sans-serif", on ? Typeface.BOLD : Typeface.NORMAL));
            v.setBackground(on ? accentPill(dp(18)) : roundStroke(WASH, LINE, dp(1), dp(18)));
        }
    }

    private boolean canLoadMore() {
        if (filter != null) return Boolean.TRUE.equals(sourceMore.get(filter));
        for (Source s : ALL_SOURCES) if (Boolean.TRUE.equals(sourceMore.get(s))) return true;
        return false;
    }

    private void updateSearchResultsView() {
        if (page != Page.SEARCH || activeAdapter == null) return;
        updateChips();
        updateSortChip();

        List<Song> found = new ArrayList<>();
        if (filter == null) {
            int max = 0;
            for (Source s : ALL_SOURCES) {
                List<Song> list = results.get(s);
                if (list != null && list.size() > max) max = list.size();
            }
            for (int i = 0; i < max; i++) {
                for (Source s : ALL_SOURCES) {
                    List<Song> list = results.get(s);
                    if (list != null && i < list.size()) found.add(list.get(i));
                }
            }
        } else {
            List<Song> list = results.get(filter);
            if (list != null) found.addAll(list);
        }
        if (sortByHeat) {
            found.sort((a, b) -> {
                double sb = heatScores.getOrDefault(b, 0.0);
                double sa = heatScores.getOrDefault(a, 0.0);
                return Double.compare(sb, sa);
            });
        } else {
            found.sort(Comparator.comparing(song -> song.restricted));
        }

        boolean waiting = filter == null
            ? (results.size() + failures.size() < ALL_SOURCES.length)
            : (!results.containsKey(filter) && !failures.contains(filter));

        activeAdapter.setSongs(found);

        if (searchCountBanner != null) {
            int totalEst = 0;
            if (filter == null) {
                for (Source s : ALL_SOURCES) totalEst += Math.max(sourceTotals.getOrDefault(s, 0),
                    results.getOrDefault(s, Collections.emptyList()).size());
            } else {
                totalEst = Math.max(sourceTotals.getOrDefault(filter, 0),
                    results.getOrDefault(filter, Collections.emptyList()).size());
            }
            if (found.isEmpty()) searchCountBanner.setText("");
            else searchCountBanner.setText("已加载 " + found.size() + (totalEst > found.size() ? " / " + totalEst : "")
                + " 首  ·  " + (sortByHeat ? "按热度排序" : "按来源穿插"));
        }

        if (loadMoreBtn != null) {
            boolean more = !found.isEmpty() && canLoadMore();
            loadMoreBtn.setVisibility(more ? View.VISIBLE : View.GONE);
            loadMoreBtn.setText(loadingMore ? "正在加载更多…" : "加载更多结果");
            loadMoreBtn.setEnabled(!loadingMore);
            loadMoreBtn.setAlpha(loadingMore ? 0.6f : 1f);
        }

        View statusParent = (View) searchSpinner.getParent();
        if (!found.isEmpty()) {
            statusParent.setVisibility(View.GONE);
            activeList.setVisibility(View.VISIBLE);
        } else if (waiting) {
            activeList.setVisibility(View.GONE);
            statusParent.setVisibility(View.VISIBLE);
            searchSpinner.setVisibility(View.VISIBLE);
            searchStatusText.setText(filter == null ? "正在搜索全部 5 个音源…" : "正在搜索 " + filter.label + "…");
        } else {
            activeList.setVisibility(View.GONE);
            statusParent.setVisibility(View.VISIBLE);
            searchSpinner.setVisibility(View.GONE);
            boolean failed = filter == null ? !failures.isEmpty() : failures.contains(filter);
            searchStatusText.setText(failed ? "该音源暂时连接失败，可点此重试或切换音源" : "没有找到歌曲，换个关键词试试");
            if (failed) searchStatusText.setOnClickListener(v -> search(term));
            else searchStatusText.setOnClickListener(null);
        }
    }

    private void mergeSearchPage(Source source, Catalog.SearchPage pg, String q) {
        List<Song> bucket = results.computeIfAbsent(source, k -> new ArrayList<>());
        Set<Song> existing = new HashSet<>(bucket);
        int baseRank = bucket.size();
        for (int i = 0; i < pg.songs.size(); i++) {
            Song song = pg.songs.get(i);
            if (existing.add(song)) {
                bucket.add(song);
                heatScores.put(song, Catalog.popularityScore(song, baseRank + i, q));
            }
        }
        if (pg.total > 0) sourceTotals.put(source, pg.total);
        sourceMore.put(source, pg.hasMore && !pg.songs.isEmpty());
        nextPages.put(source, nextPages.getOrDefault(source, 0) + 1);
    }

    private void search(String raw) {
        String q = raw.trim();
        if (q.isEmpty()) { library.toast("请输入歌名或歌手"); return; }
        hideKeyboard();
        term = q;
        filter = null;
        loadingMore = false;
        int request = ++searchId;
        results.clear();
        nextPages.clear();
        sourceTotals.clear();
        sourceMore.clear();
        heatScores.clear();
        failures.clear();
        JSONArray old = library.array("terms"), updated = new JSONArray().put(q);
        for (int i = 0; i < old.length() && updated.length() < 10; i++) {
            if (!q.equals(old.optString(i))) updated.put(old.optString(i));
        }
        library.prefs.edit().putString("terms", updated.toString()).apply();
        render(false);
        for (Source source : ALL_SOURCES) {
            Catalog.searches.execute(() -> {
                Catalog.SearchPage pg = null;
                try { pg = Catalog.searchPage(source, q, 0); }
                catch (Exception error) { Log.w("Leno", "Source unavailable " + source, error); }
                Catalog.SearchPage data = pg;
                main.post(() -> {
                    if (request != searchId || isDestroyed()) return;
                    if (data == null) failures.add(source);
                    else mergeSearchPage(source, data, q);
                    if (page == Page.SEARCH) updateSearchResultsView();
                });
            });
        }
    }

    private void loadMoreSearch() {
        if (loadingMore || term.isEmpty()) return;
        List<Source> targets = new ArrayList<>();
        if (filter != null) {
            if (Boolean.TRUE.equals(sourceMore.get(filter))) targets.add(filter);
        } else {
            for (Source s : ALL_SOURCES) if (Boolean.TRUE.equals(sourceMore.get(s))) targets.add(s);
        }
        if (targets.isEmpty()) return;
        loadingMore = true;
        updateSearchResultsView();
        int request = searchId;
        String q = term;
        java.util.concurrent.atomic.AtomicInteger remaining = new java.util.concurrent.atomic.AtomicInteger(targets.size());
        for (Source source : targets) {
            int p = nextPages.getOrDefault(source, 1);
            Catalog.searches.execute(() -> {
                Catalog.SearchPage pg = null;
                try { pg = Catalog.searchPage(source, q, p); }
                catch (Exception error) { Log.w("Leno", "More page unavailable " + source, error); }
                Catalog.SearchPage data = pg;
                main.post(() -> {
                    if (request != searchId || isDestroyed()) return;
                    if (data == null) sourceMore.put(source, false);
                    else mergeSearchPage(source, data, q);
                    if (remaining.decrementAndGet() == 0) loadingMore = false;
                    if (page == Page.SEARCH) updateSearchResultsView();
                });
            });
        }
    }

    // ==================== Playlist Editing & Menus ====================

    private void editList(String before, Song song) {
        Sheet sheet = new Sheet(before == null ? "新建歌单" : "重命名歌单");
        EditText field = new EditText(this);
        field.setHint("给歌单起个名字");
        field.setText(before);
        field.setTextColor(INK);
        field.setHintTextColor(MUTED);
        field.setTextSize(16);
        field.setSingleLine();
        field.setSelectAllOnFocus(true);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        field.setBackground(round(WASH, dp(14)));
        pad(field, 16, 16);
        pad(sheet.body, 10, 10);
        add(sheet.body, field, MATCH_PARENT, 52);
        space(sheet.body, 16);
        TextView submit = center(before != null ? "保存" : song == null ? "创建歌单" : "创建并添加", 16, PURE_WHITE, true);
        submit.setBackground(accentPill(dp(24)));
        Runnable save = () -> {
            String title = field.getText().toString().trim();
            if (title.isEmpty()) { field.setError("请输入歌单名"); return; }
            if (library.lists.containsKey(title) && !title.equals(before)) { field.setError("歌单名已存在"); return; }
            List<Song> tracks = before == null ? new ArrayList<>() : library.lists.remove(before);
            if (song != null) tracks.add(song);
            library.lists.put(title, tracks);
            if (before != null) playlist = title;
            library.saveLists();
            sheet.dialog.dismiss();
            if (song != null) library.toast("已添加到「" + title + "」");
            if (page == Page.LISTS || page == Page.DETAIL) render(false);
        };
        touch(submit, save);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        field.setOnEditorActionListener((v, id, event) -> { save.run(); return true; });
        add(sheet.body, submit, MATCH_PARENT, 48);
        sheet.dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        field.requestFocus();
        sheet.show();
    }

    private void addTo(Song song) {
        Sheet sheet = new Sheet("添加到歌单");
        sheet.option(Mark.PLUS, "新建歌单", () -> editList(null, song));
        library.lists.forEach((title, songs) -> {
            boolean exists = songs.contains(song);
            sheet.option(exists ? Mark.CHECK : Mark.LIST, title + (exists ? "   ·   已添加" : ""), () -> {
                if (exists) { library.toast("这首歌已在歌单中"); return; }
                songs.add(song);
                library.saveLists();
                library.toast("已添加到「" + title + "」");
                if (page == Page.LISTS || page == Page.DETAIL) render(false);
            });
        });
        sheet.show();
    }

    private void playAll(List<Song> tracks) {
        if (tracks.isEmpty()) return;
        int start = player != null && player.mode() == PlayOrder.Mode.SHUFFLE
            ? java.util.concurrent.ThreadLocalRandom.current().nextInt(tracks.size()) : 0;
        play(tracks, tracks.get(start));
    }

    private static Mark modeIcon(PlayOrder.Mode mode) {
        switch (mode) {
            case SHUFFLE: return Mark.SHUFFLE;
            case LOOP: return Mark.REPEAT;
            case ONE: return Mark.REPEAT_ONE;
            default: return Mark.ORDER;
        }
    }

    private LinearLayout modeButton() {
        LinearLayout button = pill(Mark.ORDER, "顺序播放", false, () -> {
            if (player == null) return;
            Sheet sheet = new Sheet("播放模式");
            for (PlayOrder.Mode option : PlayOrder.Mode.values()) {
                sheet.option(modeIcon(option), option.label + (option == player.mode() ? "    ✓" : ""),
                    () -> { if (player != null) player.mode(option); });
            }
            sheet.show();
        });
        refreshMode(button);
        return button;
    }

    private void refreshMode(LinearLayout button) {
        if (button == null || player == null) return;
        PlayOrder.Mode mode = player.mode();
        ((Icon) button.getChildAt(0)).setMark(modeIcon(mode));
        ((TextView) button.getChildAt(2)).setText(mode.label);
        button.setContentDescription("播放模式，" + mode.label);
    }

    private void playAllBar(List<Song> tracks) {
        LinearLayout bar = row();
        pad(bar, 20, 20);
        add(bar, pill(Mark.PLAY, "播放全部", true, () -> playAll(tracks)), WRAP_CONTENT, 38);
        add(bar, new Space(this), 8, 1);
        listMode = modeButton();
        add(bar, listMode, WRAP_CONTENT, 38);
        TextView count = label(tracks.size() + " 首", 13, MUTED, false);
        count.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        if(page==Page.DETAIL) {
            count.setText("多选");
            count.setTextColor(GREEN);
            add(bar,new Space(this),0,1,1);
            touch(count,this::beginSelection);
            add(bar,count,44,44);
        } else add(bar, count, 0, 38, 1);
        add(content, bar, MATCH_PARENT, 54);
    }

    private void actionMenu(Song song) {
        Sheet sheet = new Sheet(song.name);
        sheet.option(Mark.ADD, "添加到歌单", () -> addTo(song));
        Status status = library.progress(song).status;
        if (status == Status.NONE || status == Status.FAILED) {
            sheet.option(Mark.DOWN, status == Status.NONE ? "下载歌曲" : "重新下载", () -> library.download(song));
        }
        if (page == Page.DETAIL) {
            String title = playlist;
            sheet.option(Mark.TRASH, "从歌单移除", () -> confirm("从「" + title + "」移除这首歌？", () -> {
                library.lists.get(title).remove(song);
                library.saveLists();
                render(false);
            }));
        }
        if (page == Page.DOWNLOADS && status != Status.STARTING) {
            String action = status == Status.DONE ? "删除本地文件" : status == Status.FAILED ? "移除记录" : "取消下载";
            sheet.option(Mark.TRASH, action, () -> confirm(action + "？", () -> library.removeDownload(song)));
        }
        sheet.show();
    }

    private void play(List<Song> tracks, Song song) {
        if (player == null) { library.toast("播放器正在启动"); return; }
        player.play(tracks, song, page == Page.DETAIL || page == Page.DOWNLOADS || page == Page.HISTORY || page == Page.DAILY);
    }

    // ==================== High-Performance ViewHolder List ====================

    private ListView makeListView() {
        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setVerticalScrollBarEnabled(false);
        lv.setSelector(android.R.color.transparent);
        lv.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        lv.setScrollingCacheEnabled(false);
        return lv;
    }

    private void songs(List<Song> tracks, View header) {
        activeList = makeListView();
        if (header != null) activeList.addHeaderView(header, null, false);
        activeAdapter = new SongAdapter(tracks);
        activeList.setAdapter(activeAdapter);
        add(content, activeList, MATCH_PARENT, 0, 1);
    }

    private static final class RowHolder {
        final LinearLayout root;
        final ImageView cover;
        final TextView title, subtitle;
        final Icon act1, act2;
        Song boundSong;

        RowHolder(LinearLayout root, ImageView cover, TextView title, TextView subtitle, Icon act1, Icon act2) {
            this.root = root;
            this.cover = cover;
            this.title = title;
            this.subtitle = subtitle;
            this.act1 = act1;
            this.act2 = act2;
        }
    }

    private final class SongAdapter extends BaseAdapter {
        private List<Song> tracks;
        private boolean flinging;

        SongAdapter(List<Song> tracks) {
            this.tracks = tracks;
            activeList.setOnScrollListener(new AbsListView.OnScrollListener(){
                @Override public void onScrollStateChanged(AbsListView view,int state){
                    flinging=state==SCROLL_STATE_FLING;
                    if(flinging)return;
                    for(int i=0;i<view.getChildCount();i++){
                        Object tag=view.getChildAt(i).getTag();
                        if(tag instanceof RowHolder){
                            RowHolder row=(RowHolder)tag;
                            Art.cover(row.cover,row.boundSong,160);
                        }
                    }
                }
                @Override public void onScroll(AbsListView view,int first,int visible,int total){}
            });
        }

        void setSongs(List<Song> next) {
            this.tracks = next;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return tracks.size(); }
        @Override public Song getItem(int pos) { return tracks.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override public View getView(int pos, View reuse, ViewGroup parent) {
            RowHolder h;
            if (reuse == null) {
                LinearLayout entry = row();
                entry.setLayoutParams(new AbsListView.LayoutParams(MATCH_PARENT, dp(70)));
                pad(entry, 20, 8);

                FrameLayout box = new FrameLayout(MainActivity.this);
                box.setBackground(round(PALE, dp(11)));
                box.setClipToOutline(true);
                box.addView(new Icon(MainActivity.this, Mark.NOTE, GREEN, 20));
                ImageView img = new ImageView(MainActivity.this);
                box.addView(img, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
                add(entry, box, 48, 48);

                add(entry, new Space(MainActivity.this), 13, 1);

                LinearLayout names = column();
                names.setGravity(Gravity.CENTER_VERTICAL);
                TextView t = label("", 16, INK, false);
                t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                TextView s = label("", 12, MUTED, false);
                add(names, t, MATCH_PARENT, WRAP_CONTENT);
                space(names, 4);
                add(names, s, MATCH_PARENT, WRAP_CONTENT);
                add(entry, names, 0, 64, 1);

                Icon a1 = new Icon(MainActivity.this, Mark.ADD, MUTED, 21);
                Icon a2 = new Icon(MainActivity.this, Mark.DOWN, MUTED, 21);
                touch(a1, () -> { /* rebound below */ });
                touch(a2, () -> { /* rebound below */ });
                add(entry, a1, 44, 46);
                add(entry, a2, 44, 46);

                h = new RowHolder(entry, img, t, s, a1, a2);
                touch(entry, () -> { /* rebound below */ });
                entry.setTag(h);
                reuse = entry;
            } else {
                h = (RowHolder) reuse.getTag();
            }

            Song song = getItem(pos);
            boolean recycled=!song.equals(h.boundSong);
            h.boundSong = song;
            boolean isCurrent = player != null && song.equals(player.current);
            Library.Progress job = library.progress(song);

            h.title.setText(song.name);
            h.title.setTextColor(isCurrent ? GREEN : INK);

            String sub = song.artist;
            if (page == Page.SEARCH) {
                if (sortByHeat && pos < 3) {
                    sub = "TOP " + (pos + 1) + "  ·  " + song.label() + "  ·  " + sub;
                    h.subtitle.setTextColor(pos == 0 ? GOLD : 0xffFF8CA0);
                } else {
                    sub = song.label() + "  ·  " + sub;
                    h.subtitle.setTextColor(MUTED);
                }
            } else {
                h.subtitle.setTextColor(MUTED);
                if (page == Page.DOWNLOADS) {
                    String src = library.downloadedSource(song);
                    switch (job.status) {
                        case DONE: sub += src.isEmpty() ? "  ·  已下载" : "  ·  " + src; break;
                        case FAILED: sub = "下载失败，点右侧重试"; break;
                        case RUNNING: sub = "正在下载  " + job.percent + "%"; break;
                        default: sub = "正在等待下载";
                    }
                }
            }
            h.subtitle.setText(sub);

            if(recycled) Art.cover(h.cover, flinging?null:song, 160);

            h.act1.setVisibility(selecting?View.GONE:View.VISIBLE);
            if(selecting) {
                boolean checked=chosenTracks.contains(song);
                h.act2.set(checked?Mark.CHECK:Mark.CIRCLE,checked?GREEN:MUTED);
                h.act2.setContentDescription(checked?"取消选择":"选择歌曲");
                View.OnClickListener toggle=v -> {
                    if(!chosenTracks.add(song)) chosenTracks.remove(song);
                    selectionChanged();
                };
                h.root.setOnClickListener(toggle);
                h.act2.setOnClickListener(toggle);
                h.root.setOnLongClickListener(null);
                return reuse;
            }
            if (page == Page.DETAIL || page == Page.DOWNLOADS) {
                if (page == Page.DOWNLOADS && job.status != Status.FAILED) {
                    h.act1.set(Mark.ADD, MUTED);
                    h.act1.setContentDescription("添加到歌单");
                    h.act1.setOnClickListener(v -> addTo(song));
                } else {
                    updateDownloadIcon(h.act1, song);
                    h.act1.setOnClickListener(v -> library.download(song));
                }
                h.act2.set(Mark.MORE, MUTED);
                h.act2.setContentDescription("歌曲选项");
                h.act2.setOnClickListener(v -> actionMenu(song));
            } else {
                h.act1.set(Mark.ADD, MUTED);
                h.act1.setContentDescription("添加到歌单");
                h.act1.setOnClickListener(v -> addTo(song));
                updateDownloadIcon(h.act2, song);
                h.act2.setOnClickListener(v -> library.download(song));
            }

            h.root.setOnClickListener(v -> {
                List<Song> queue = tracks;
                if (page == Page.DOWNLOADS) {
                    if (job.status != Status.DONE) { actionMenu(song); return; }
                    queue = tracks.stream().filter(s -> library.progress(s).status == Status.DONE).collect(Collectors.toList());
                }
                play(queue, song);
            });
            h.root.setOnLongClickListener(v -> {
                if(page==Page.DETAIL || (page==Page.DOWNLOADS && job.status!=Status.STARTING)) {
                    chosenTracks.add(song);beginSelection();
                } else actionMenu(song);
                return true;
            });
            return reuse;
        }
    }

    private void updateDownloadIcon(Icon icon, Song song) {
        Status state = library.progress(song).status;
        Mark mark;
        switch (state) {
            case DONE: mark = Mark.CHECK; break;
            case NONE: mark = Mark.DOWN; break;
            case FAILED: mark = Mark.RETRY; break;
            default: mark = Mark.PENDING;
        }
        icon.set(mark, state == Status.NONE ? MUTED : GREEN);
        icon.setContentDescription(state == Status.DONE ? "已下载" : state == Status.FAILED ? "重试下载" : "下载");
    }

    // ==================== Utilities ====================

    private void scroll(LinearLayout items) {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(items);
        add(content, scroll, MATCH_PARENT, 0, 1);
    }

    private void empty(Mark mark, String caption, String action, Runnable click) {
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER);
        Icon icon = new Icon(this, mark, GREEN, 32);
        icon.setBackground(round(PALE, dp(34)));
        add(box, icon, 68, 68);
        add(box, center(caption, 14, MUTED, false), MATCH_PARENT, 56);
        if (action != null) {
            Mark button = mark == Mark.LIST ? Mark.PLUS : Mark.SEARCH;
            add(box, pill(button, action, false, click), WRAP_CONTENT, 40);
        }
        space(box, 50);
        add(content, box, MATCH_PARENT, 0, 1);
    }

    private void downloadChanged() {
        if (page == Page.DOWNLOADS && !selecting && renderedDownloadCount !=
                library.downloads().stream().filter(s -> library.progress(s).status == Status.DONE).count()) {
            int position = activeList == null ? 0 : activeList.getFirstVisiblePosition();
            renderedDownloadCount = 0;
            render(false);
            if (activeList != null) activeList.setSelection(position);
            if (expanded && !seeking) updateFullPlayer();
            return;
        }
        if (activeAdapter != null) {
            if(page==Page.DOWNLOADS && selecting){activeAdapter.setSongs(batchTracks());selectionChanged();}
            else if (page == Page.DOWNLOADS && library.downloads().isEmpty()) render(false);
            else if (page == Page.DOWNLOADS) activeAdapter.setSongs(library.downloads());
            else activeAdapter.notifyDataSetChanged();
        } else if (page == Page.DOWNLOADS) {
            render(false);
        }
        if (expanded && !seeking) updateFullPlayer();
    }

    private static String time(int seconds) {
        return String.format(Locale.ROOT, "%d:%02d", Math.max(0, seconds) / 60, Math.max(0, seconds) % 60);
    }
}
