package io.leno.music;

import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;
import static io.leno.music.Art.*;

/** Virtualized lyrics with a short manual-scroll grace period and tap-to-seek. */
final class LyricView extends FrameLayout {
    private final Screen ui;
    private final ListView list;
    private final TextView status;
    private List<Lyrics.Line> lines=Collections.emptyList();
    private int highlighted=-1,position;
    private long followAt;
    private boolean needsScroll;
    private float downX, downY;
    private boolean verticalDrag;
    private final int touchSlop;
    private Song bound,provider;
    private Future<?> task;
    private final BaseAdapter adapter=new BaseAdapter() {
        @Override public int getCount(){return lines.size();}
        @Override public Lyrics.Line getItem(int index){return lines.get(index);}
        @Override public long getItemId(int index){return index;}
        @Override public View getView(int index,View recycled,ViewGroup parent){
            TextView text=(TextView)recycled;
            if (text==null) {
                text=ui.center("",16,MUTED,false);
                text.setSingleLine(false);
                text.setPadding(ui.dp(6),ui.dp(11),ui.dp(6),ui.dp(11));
                text.setMinimumHeight(ui.dp(48));
            }
            text.setText(getItem(index).text);
            style(text,index==highlighted);
            return text;
        }
    };
    LyricView(Screen ui,IntConsumer seek) {
        super(ui);
        this.ui=ui;
        touchSlop=ViewConfiguration.get(ui).getScaledTouchSlop();
        list=new ListView(ui);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        list.setClipToPadding(false);
        list.setPadding(0,ui.dp(24),0,ui.dp(24));
        list.setVerticalFadingEdgeEnabled(true);
        list.setFadingEdgeLength(ui.dp(24));
        list.setSelector(android.R.color.transparent);
        list.setAdapter(adapter);
        list.setOnTouchListener((v,e) -> {
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN) {
                downX=e.getRawX();
                downY=e.getRawY();
                verticalDrag=false;
            } else if(action==MotionEvent.ACTION_MOVE) {
                float dx=Math.abs(e.getRawX()-downX);
                float dy=Math.abs(e.getRawY()-downY);
                if(!verticalDrag && Math.max(dx,dy)>touchSlop) {
                    if(dy>dx*1.15f) {
                        verticalDrag=true;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                        followAt=android.os.SystemClock.uptimeMillis()+3500;
                        needsScroll=true;
                    } else if(dx>dy*1.15f) {
                        v.getParent().requestDisallowInterceptTouchEvent(false);
                    }
                } else if(verticalDrag) {
                    followAt=android.os.SystemClock.uptimeMillis()+3500;
                    needsScroll=true;
                }
            } else if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
                verticalDrag=false;
                v.getParent().requestDisallowInterceptTouchEvent(false);
            }
            return false;
        });
        list.setOnItemClickListener((p,v,i,id) -> {
            int ms=lines.get(i).ms;
            if(ms>=0){followAt=0; seek.accept(ms); sync(ms);}
        });
        addView(list);
        status=ui.center("正在加载歌词…",15,MUTED,false);
        addView(status);
    }
    private void style(TextView label,boolean current) {
        label.setTextColor(current?0xffFF6B86:0xff7E889D);
        label.setTextSize(current?18:15);
        label.setTypeface(current?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
    }
    void bind(Song song,Song actual) {
        if (song.equals(bound) && (actual==null || actual.equals(provider) || !lines.isEmpty())) return;
        dispose();
        bound=song;
        provider=actual;
        lines=Collections.emptyList();
        highlighted=-1; followAt=0;
        adapter.notifyDataSetChanged();
        status.setVisibility(VISIBLE);
        status.setText("正在加载歌词…");
        java.io.File cache=ui.getCacheDir();
        task=Catalog.io.submit(() -> {
            List<Lyrics.Line> fetched=Lyrics.load(cache,song,actual);
            if(Thread.currentThread().isInterrupted())return;
            ui.runOnUiThread(() -> {
                if(ui.isDestroyed() || !song.equals(bound) || !Objects.equals(provider,actual))return;
                lines=fetched;
                status.setText("暂无歌词");
                status.setVisibility(lines.isEmpty()?VISIBLE:GONE);
                adapter.notifyDataSetChanged();
                list.setSelection(0);
                needsScroll=true;
                sync(position);
            });
        });
    }
    void dispose() {
        if(task!=null)task.cancel(true);
        bound=null;
    }
    void sync(int ms) {
        position=ms;
        int next=Lyrics.current(lines,ms);
        if(next!=highlighted) {
            highlighted=next;
            for(int i=0;i<list.getChildCount();i++)
                style((TextView)list.getChildAt(i),list.getFirstVisiblePosition()+i==next);
            needsScroll=true;
        }
        if(needsScroll && next>=0 && getHeight()>0 && android.os.SystemClock.uptimeMillis()>=followAt){
            needsScroll=false;
            int top=Math.max(0,getHeight()/2-ui.dp(26));
            if(Math.abs(list.getFirstVisiblePosition()-next)>9) list.setSelectionFromTop(next,top);
            else list.smoothScrollToPositionFromTop(next,top,260);
        }
    }
}
