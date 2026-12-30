package io.leno.music;

import java.util.*;

/** Queue indices stay independent of the displayed list. */
final class PlayOrder {
    enum Mode {
        ORDER("顺序播放"), SHUFFLE("随机播放"), LOOP("列表循环"), ONE("单曲循环");
        final String label;
        Mode(String label) { this.label = label; }
        static Mode read(String name) {
            try { return valueOf(name); } catch (IllegalArgumentException e) { return ORDER; }
        }
    }
    Mode mode = Mode.ORDER;
    private int size, index;
    private final List<Integer> bag = new ArrayList<>();
    private final Deque<Integer> history = new ArrayDeque<>(), forward = new ArrayDeque<>();

    void reset(int size, int index, Mode mode) {
        this.size = size;
        this.index = index;
        this.mode = mode;
        history.clear();
        forward.clear();
        bag.clear();
        if (mode == Mode.SHUFFLE) refill(false);
    }

    private void refill(boolean includeCurrent) {
        for (int i = 0; i < size; i++) if (includeCurrent || i != index) bag.add(i);
        Collections.shuffle(bag);
        if (bag.size() > 1 && bag.get(bag.size()-1) == index) Collections.swap(bag, 0, bag.size()-1);
    }

    // step 0 = natural end. Manual skips always move, even in repeat-one mode.
    int move(int step) {
        if (size == 0) return -1;
        if (mode == Mode.SHUFFLE && size > 1) {
            if (step < 0) {
                if (history.isEmpty()) return index;
                forward.push(index);
                return index = history.pop();
            }
            if (history.size() >= size) history.removeLast();
            history.push(index);
            if (!forward.isEmpty()) return index = forward.pop();
            if (bag.isEmpty()) refill(true);
            return index = bag.remove(bag.size()-1);
        }
        if (step == 0) {
            if (mode == Mode.ONE) return index;
            if (mode == Mode.ORDER && index == size-1) return -1;
            step = 1;
        }
        return index = Math.floorMod(index + step, size);
    }
}
