package com.lixui.widget.control;

import java.util.ArrayList;
import java.util.List;

/** Projects hidden block interiors to one ellipsis, preserving raw edit and clipboard indices. */
final class CodeFolds {
    private record Range(int start, int end, int lines) {
    }

    private final List<Range> ranges = new ArrayList<>();
    private String source;
    private String display;

    boolean active(String raw) {
        return raw == source && !ranges.isEmpty();
    }

    void clear() {
        ranges.clear();
        source = null;
        display = null;
    }

    boolean toggle(String raw, int start, int end) {
        if (source != raw) {
            clear();
            source = raw;
        }
        int lines = (int) raw.substring(start, end).chars().filter(c -> c == '\n').count();
        if (lines == 0) {
            return false;
        }
        Range range = new Range(start, end, lines);
        if (!ranges.remove(range)) {
            ranges.removeIf(old -> old.start < end && old.end > start);
            ranges.add(range);
            ranges.sort((a, b) -> Integer.compare(a.start, b.start));
        }
        StringBuilder text = new StringBuilder();
        int offset = 0;
        for (Range fold : ranges) {
            text.append(raw, offset, fold.start).append('…');
            offset = fold.end;
        }
        display = text.append(raw, offset, raw.length()).toString();
        return true;
    }

    String display() {
        return display;
    }

    int toDisplay(int index) {
        int removed = 0;
        for (Range fold : ranges) {
            if (index <= fold.start) {
                break;
            }
            if (index < fold.end) {
                return fold.start - removed;
            }
            removed += fold.end - fold.start - 1;
        }
        return index - removed;
    }

    int toRaw(int index) {
        for (Range fold : ranges) {
            if (index <= fold.start) {
                break;
            }
            index += fold.end - fold.start - 1;
        }
        return index;
    }

    int hiddenLinesBefore(int index) {
        int count = 0;
        for (Range fold : ranges) {
            if (fold.end > index) {
                break;
            }
            count += fold.lines;
        }
        return count;
    }
}
