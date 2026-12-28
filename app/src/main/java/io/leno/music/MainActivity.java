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
    private enum Page { LISTS, DETAIL, DOWNLOADS, SEARCH, HISTORY }

    private static final DecelerateInterpolator EASE = new DecelerateInterpolator(2f);
    private static final Source[] ALL_SOURCES = {
        Source.NETEASE, Source.KUWO, Source.QQ, Source.KUGOU, Source.YINYUEKU
    };

    private Page page = Page.LISTS;
    private String playlist = "", term = "";
    private Library library;
    private Playback player;
    private int searchId;
    private boolean bound, expanded, active, seeking;
    private Source filter;
    private final Map<Source, List<Song>> results = new EnumMap<>(Source.class);
    private final Set<Source> failures = EnumSet.noneOf(Source.class);
    private final Handler main = new Handler(Looper.getMainLooper());

    // Persistent layout containers (never destroyed on tab/player changes)
    private FrameLayout rootFrame;
    private LinearLayout mainShell, content, mini, tabs;
    private View tabIndicator;
    private LinearLayout tabLists, tabDownloads;
    private Icon tabListsIcon, tabDownloadsIcon;
    private TextView tabListsText, tabDownloadsText;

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
        add(mainShell, mini, MATCH_PARENT, WRAP_CONTENT);
        mini.setVisibility(View.GONE);

        buildTabs();
        add(mainShell, tabs, MATCH_PARENT, 66);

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
            if (page == Page.DETAIL && !library.lists.containsKey(playlist)) page = Page.LISTS;
        }
        bound = bindService(new Intent(this, Playback.class), connection, BIND_AUTO_CREATE);
        updateTabs(false);
        render(false);
        if (page == Page.SEARCH && !term.isEmpty()) search(term);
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
        if (player != null) player.changed = null;
        if (bound) unbindService(connection);
        super.onDestroy();
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!active) return;
            if (library.busy()) library.refresh();
            if (player != null && player.current != null && !seeking) {
                int position = player.position();
                int dur = Math.max(1, player.duration());
                if (expanded) {
                    fullProgress.setMax(dur);
                    fullProgress.setProgress(position);
                    fullElapsed.setText(time(position / 1000));
                    fullTotal.setText(time(dur / 1000));
                }
                if (mini.getVisibility() == View.VISIBLE) {
                    miniProgress.setMax(dur);
                    miniProgress.setProgress(position);
                }
            }
            main.postDelayed(this, 350);
        }
    };

    // ==================== Persistent Chrome ====================

    private void buildTabs() {
        tabs = column();
        tabs.setBackgroundColor(WHITE);
        View divider = new View(this);
        divider.setBackgroundColor(LINE);
        add(tabs, divider, MATCH_PARENT, 1);

        FrameLayout holder = new FrameLayout(this);
        LinearLayout row = row();

        tabLists = column();
        space(tabLists, 7);
        tabListsIcon = new Icon(this, Mark.LIST, GREEN, 22);
        add(tabLists, tabListsIcon, 56, 30);
        tabListsText = center("歌单", 12, GREEN, true);
        add(tabLists, tabListsText, MATCH_PARENT, 22);
        touch(tabLists, () -> { if (page != Page.LISTS) go(Page.LISTS); });
        add(row, tabLists, 0, MATCH_PARENT, 1);

        tabDownloads = column();
        space(tabDownloads, 7);
        tabDownloadsIcon = new Icon(this, Mark.DOWN, MUTED, 22);
        add(tabDownloads, tabDownloadsIcon, 56, 30);
        tabDownloadsText = center("下载", 12, MUTED, false);
        add(tabDownloads, tabDownloadsText, MATCH_PARENT, 22);
        touch(tabDownloads, () -> { if (page != Page.DOWNLOADS) go(Page.DOWNLOADS); });
        add(row, tabDownloads, 0, MATCH_PARENT, 1);

        // Animated sliding pill behind the active tab icon
        tabIndicator = new View(this);
        tabIndicator.setBackground(round(PALE, dp(16)));
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(58), dp(30));
        ip.topMargin = dp(7);
        ip.gravity = Gravity.TOP | Gravity.START;
        holder.addView(tabIndicator, ip);
        holder.addView(row, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        add(tabs, holder, MATCH_PARENT, 65);
        tabs.post(() -> updateTabs(false));
    }

    private void updateTabs(boolean animate) {
        boolean onDownloads = page == Page.DOWNLOADS;
        tabListsIcon.setColor(onDownloads ? MUTED : GREEN);
        tabListsText.setTextColor(onDownloads ? MUTED : GREEN);
        tabListsText.setTypeface(Typeface.create("sans-serif", onDownloads ? Typeface.NORMAL : Typeface.BOLD));

        tabDownloadsIcon.setColor(onDownloads ? GREEN : MUTED);
        tabDownloadsText.setTextColor(onDownloads ? GREEN : MUTED);
        tabDownloadsText.setTypeface(Typeface.create("sans-serif", onDownloads ? Typeface.BOLD : Typeface.NORMAL));

        if (tabs.getWidth() <= 0) return;
        float half = tabs.getWidth() / 2f;
        float pillW = dp(58);
        float targetX = (onDownloads ? half + (half - pillW) / 2f : (half - pillW) / 2f);
        if (animate) {
            tabIndicator.animate().translationX(targetX).setDuration(220).setInterpolator(EASE).start();
        } else {
            tabIndicator.animate().cancel();
            tabIndicator.setTranslationX(targetX);
        }
    }

    private void buildMiniPlayer() {
        mini = column();
        mini.setBackgroundColor(WHITE);
        miniProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        miniProgress.setProgressDrawable(createProgressDrawable());
        add(mini, miniProgress, MATCH_PARENT, 2);

        LinearLayout bar = row();
        pad(bar, 16, 10);

        FrameLayout art = new FrameLayout(this);
        art.setBackground(round(PALE, dp(21)));
        art.setClipToOutline(true);
        art.addView(new Icon(this, Mark.NOTE, GREEN, 18));
        miniCoverImg = new ImageView(this);
        art.addView(miniCoverImg, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        add(bar, art, 42, 42);

        add(bar, new Space(this), 12, 1);
        LinearLayout info = column();
        info.setGravity(Gravity.CENTER_VERTICAL);
        miniTitle = label("", 15, INK, true);
        miniSub = label("", 12, MUTED, false);
        add(info, miniTitle, MATCH_PARENT, WRAP_CONTENT);
        space(info, 3);
        add(info, miniSub, MATCH_PARENT, WRAP_CONTENT);
        add(bar, info, 0, 58, 1);

        miniToggle = button(Mark.PLAY, "播放", 21, GREEN, () -> { if (player != null) player.toggle(); });
        add(bar, miniToggle, 46, 46);
        add(bar, button(Mark.NEXT, "下一首", 20, INK, () -> { if (player != null) player.skip(1); }), 46, 46);
        touch(bar, () -> { hideKeyboard(); setExpanded(true); });
        add(mini, bar, MATCH_PARENT, 60);
    }

    private android.graphics.drawable.LayerDrawable createProgressDrawable() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(WASH);
        GradientDrawable fg = new GradientDrawable();
        fg.setColor(GREEN);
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
        fullOverlay.setBackgroundColor(PAPER);
        fullOverlay.setClickable(true);

        LinearLayout top = row();
        pad(top, 8, 8);
        add(top, button(Mark.COLLAPSE, "收起", 22, INK, () -> setExpanded(false)), 48, 48);
        add(top, center("正在播放", 16, INK, true), 0, 52, 1);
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
        add(body, art, size, size);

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
        fullToggle = button(Mark.PLAY, "播放", 30, WHITE, () -> {
            if (player != null) player.toggle();
        });
        fullToggle.setBackground(round(GREEN, dp(36)));
        add(controls, fullToggle, 70, 70);
        add(controls, button(Mark.NEXT, "下一首", 26, INK, () -> {
            if (player != null) player.skip(1);
        }), 0, 58, 1.4f);
        fullDownload = button(Mark.DOWN, "下载", 22, MUTED, () -> {
            if (player != null && player.current != null) library.download(player.current);
        });
        add(controls, fullDownload, 0, 54, 1);
        add(body, controls, MATCH_PARENT, 84);
        add(body, center("顺序播放", 13, MUTED, false), MATCH_PARENT, 46);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);
        add(fullOverlay, scroll, MATCH_PARENT, 0, 1);
    }

    private void setExpanded(boolean open) {
        if (open && (player == null || player.current == null)) return;
        if (expanded == open) return;
        expanded = open;
        fullOverlay.animate().cancel();
        float distance = Math.max(rootFrame.getHeight(), dp(500)) * 0.22f;
        if (open) {
            updateFullPlayer();
            fullOverlay.setVisibility(View.VISIBLE);
            fullOverlay.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            fullOverlay.setTranslationY(distance);
            fullOverlay.setAlpha(0f);
            fullOverlay.animate().translationY(0f).alpha(1f).setDuration(260).setInterpolator(EASE)
                .withEndAction(() -> fullOverlay.setLayerType(View.LAYER_TYPE_NONE, null)).start();
        } else {
            fullOverlay.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            fullOverlay.animate().translationY(distance).alpha(0f).setDuration(210).setInterpolator(EASE)
                .withEndAction(() -> {
                    fullOverlay.setVisibility(View.GONE);
                    fullOverlay.setLayerType(View.LAYER_TYPE_NONE, null);
                }).start();
        }
    }

    private void playerChanged() {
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
        miniToggle.set(mark, GREEN);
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
        fullToggle.set(playingOrLoading ? Mark.PAUSE : Mark.PLAY, WHITE);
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
        if (expanded) setExpanded(false);
        boolean animate = target != page;
        page = target;
        updateTabs(true);
        render(animate);
    }

    @Override public void onBackPressed() {
        if (expanded) { setExpanded(false); return; }
        switch (page) {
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
        query = null;
        searchResultsHost = null;
        chipRow = null;
        chipViews.clear();
        searchStatusText = null;
        searchSpinner = null;

        switch (page) {
            case LISTS: playlists(); break;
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
            content.setAlpha(0f);
            content.setTranslationY(dp(12));
            content.animate().alpha(1f).translationY(0f).setDuration(190).setInterpolator(EASE).start();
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
        box.setBackground(round(WASH, dp(16)));
        add(box, new Icon(this, Mark.SEARCH, MUTED, 19), 22, 42);
        add(box, label("  搜索歌曲、歌手（5 大音源）", 14, MUTED, false), 0, 42, 1);
        touch(box, () -> openSearch(true));
        add(holder, box, MATCH_PARENT, 46);
        return holder;
    }

    // ==================== Playlists Page (Main Home) ====================

    private void playlists() {
        LinearLayout top = row();
        pad(top, 20, 10);
        add(top, new Icon(this, Mark.LOGO, GREEN, 26), 28, 44);
        add(top, new Space(this), 9, 1);
        TextView brand = label("我的歌单", 25, INK, true);
        add(top, brand, 0, 60, 1);
        add(top, button(Mark.HISTORY, "最近播放", 22, INK, () -> go(Page.HISTORY)), 44, 44);
        if (!library.lists.isEmpty()) {
            add(top, new Space(this), 4, 1);
            add(top, pill(Mark.PLUS, "新建", false, () -> editList(null, null)), WRAP_CONTENT, 38);
        }
        add(content, top, MATCH_PARENT, 62);

        add(content, searchBarTrigger(), MATCH_PARENT, 52);
        space(content, 6);

        if (library.lists.isEmpty()) {
            empty(Mark.LIST, "搜索喜欢的歌曲，收进你的歌单", "新建歌单", () -> editList(null, null));
            return;
        }
        LinearLayout items = column();
        library.lists.forEach((title, songs) -> {
            LinearLayout entry = row();
            pad(entry, 20, 16);
            add(entry, cover(songs.isEmpty() ? null : songs.get(0), 13, 24, 160), 60, 60);
            add(entry, new Space(this), 14, 1);
            add(entry, pair(title, songs.size() + " 首歌曲", 17), 0, 66, 1);
            add(entry, new Icon(this, Mark.RIGHT, MUTED, 18), 24, 46);
            touch(entry, () -> { playlist = title; go(Page.DETAIL); });
            add(items, entry, MATCH_PARENT, 80);
        });
        scroll(items);
    }

    private void detail() {
        Icon options = button(Mark.MORE, "歌单选项", 24, INK, () -> {
            Sheet sheet = new Sheet(playlist);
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
        int duration = 0;
        for (Song s : saved) duration += s.seconds;
        add(info, label(saved.size() + " 首歌曲" + (duration > 0 ? "   ·   " + (duration + 30) / 60 + " 分钟" : ""),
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
        Icon searchBtn = button(Mark.SEARCH, "搜索歌曲", 22, INK, () -> openSearch(true));
        title("我的下载", false, searchBtn);
        List<Song> all = library.downloads();
        if (all.isEmpty()) {
            empty(Mark.DOWN, "还没有下载的歌曲", "去搜索", () -> openSearch(true));
            return;
        }
        List<Song> done = all.stream().filter(s -> library.progress(s).status == Status.DONE).collect(Collectors.toList());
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
        field.setBackground(round(WASH, dp(16)));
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
            failures.clear();
            filter = null;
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

        // Horizontally scrollable filter chips for all 5 sources
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipRow = row();
        pad(chipRow, 20, 20);
        addChip("ALL", null);
        for (Source s : ALL_SOURCES) addChip(s.name(), s);
        chipScroll.addView(chipRow);
        add(content, chipScroll, MATCH_PARENT, 48);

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
        activeAdapter = new SongAdapter(new ArrayList<>());
        activeList.setAdapter(activeAdapter);
        add(searchResultsHost, activeList, MATCH_PARENT, 0, 1);

        updateSearchResultsView();
    }

    private void addChip(String key, Source source) {
        TextView v = center(source == null ? "全部" : source.label, 13, MUTED, false);
        v.setMinWidth(dp(64));
        pad(v, 14, 14);
        v.setBackground(round(WASH, dp(18)));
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
            v.setTextColor(on ? WHITE : MUTED);
            v.setTypeface(Typeface.create("sans-serif", on ? Typeface.BOLD : Typeface.NORMAL));
            v.setBackground(round(on ? GREEN : WASH, dp(18)));
        }
    }

    private void updateSearchResultsView() {
        if (page != Page.SEARCH || activeAdapter == null) return;
        updateChips();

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
        found.sort(Comparator.comparing(song -> song.restricted));

        boolean waiting = filter == null
            ? (results.size() + failures.size() < ALL_SOURCES.length)
            : (!results.containsKey(filter) && !failures.contains(filter));

        activeAdapter.setSongs(found);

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

    private void search(String raw) {
        String q = raw.trim();
        if (q.isEmpty()) { library.toast("请输入歌名或歌手"); return; }
        hideKeyboard();
        term = q;
        filter = null;
        int request = ++searchId;
        results.clear();
        failures.clear();
        JSONArray old = library.array("terms"), updated = new JSONArray().put(q);
        for (int i = 0; i < old.length() && updated.length() < 10; i++) {
            if (!q.equals(old.optString(i))) updated.put(old.optString(i));
        }
        library.prefs.edit().putString("terms", updated.toString()).apply();
        render(false);
        for (Source source : ALL_SOURCES) {
            Catalog.searches.execute(() -> {
                List<Song> matches = null;
                try { matches = Catalog.search(source, q); }
                catch (Exception error) { Log.w("Leno", "Source unavailable " + source, error); }
                List<Song> data = matches;
                main.post(() -> {
                    if (request != searchId || isDestroyed()) return;
                    if (data == null) failures.add(source);
                    else results.put(source, data);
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
        TextView submit = center(before != null ? "保存" : song == null ? "创建歌单" : "创建并添加", 16, WHITE, true);
        submit.setBackground(round(GREEN, dp(24)));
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

    private void playAllBar(List<Song> tracks) {
        LinearLayout bar = row();
        pad(bar, 20, 20);
        add(bar, pill(Mark.PLAY, "播放全部", true, () -> play(tracks, tracks.get(0))), WRAP_CONTENT, 38);
        TextView count = label(page == Page.DETAIL ? "顺序播放" : "顺序播放  ·  " + tracks.size() + " 首", 13, MUTED, false);
        count.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        add(bar, count, 0, 38, 1);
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
        player.play(tracks, song, page == Page.DETAIL || page == Page.DOWNLOADS || page == Page.HISTORY);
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

        SongAdapter(List<Song> tracks) { this.tracks = tracks; }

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
            h.boundSong = song;
            boolean isCurrent = player != null && song.equals(player.current);
            Library.Progress job = library.progress(song);

            h.title.setText(song.name);
            h.title.setTextColor(isCurrent ? GREEN : INK);

            String sub = song.artist;
            if (page == Page.SEARCH) {
                sub = song.label() + "  ·  " + sub;
            } else if (page == Page.DOWNLOADS) {
                String src = library.downloadedSource(song);
                switch (job.status) {
                    case DONE: sub += src.isEmpty() ? "  ·  已下载" : "  ·  " + src; break;
                    case FAILED: sub = "下载失败，点右侧重试"; break;
                    case RUNNING: sub = "正在下载  " + job.percent + "%"; break;
                    default: sub = "正在等待下载";
                }
            }
            h.subtitle.setText(sub);

            Art.cover(h.cover, song, 160);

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
            h.root.setOnLongClickListener(v -> { actionMenu(song); return true; });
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
        if (activeAdapter != null) {
            if (page == Page.DOWNLOADS) activeAdapter.setSongs(library.downloads());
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
