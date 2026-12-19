package com.lixui.text;

import com.lixui.geometry.Rect;

import java.text.Bidi;
import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Maps visual grapheme cells to the original UTF-16 offsets of a line. */
final class VisualLine {
    private final Cell[] cells;
    private final int start;
    private final int end;
    private final boolean rightToLeft;
    private final float[] positions;

    VisualLine(String text, int start, int end, Bidi bidi, Font font, DynamicAtlas shaping) {
        this.start = start;
        this.end = end;
        rightToLeft = !bidi.baseIsLeftToRight();
        positions = new float[end - start + 1];
        BreakIterator iterator = boundaries(text);
        List<Cell> logical = new ArrayList<>();
        for (int i = 0, next = iterator.next(); next != BreakIterator.DONE; i = next, next = iterator.next()) {
            int level = bidi.getLevelAt(i);
            String value = cluster(text, i, next, font);
            logical.add(new Cell(start + i, Math.min(start + next, end), value, level));
        }
        cells = logical.toArray(Cell[]::new);
        if (shaping != null) {
            HarfBuzzLayout.shape(cells, shaping);
        }
        if (!bidi.isLeftToRight() && cells.length > 0) {
            byte[] levels = new byte[cells.length];
            for (int i = 0; i < cells.length; i++) {
                levels[i] = (byte) cells[i].level;
            }
            Bidi.reorderVisually(levels, 0, cells, 0, cells.length);
        }
    }

    static boolean required(String text) {
        for (int i = 0; i < text.length(); i++) {
            char unit = text.charAt(i);
            if (unit < 0x300 || unit >= 0x400 && unit <= 0x482) {
                continue;
            }
            int kind = Character.getType(unit);
            byte direction = Character.getDirectionality(unit);
            if (kind == Character.NON_SPACING_MARK || kind == Character.COMBINING_SPACING_MARK
                    || kind == Character.ENCLOSING_MARK || kind == Character.FORMAT
                    || kind == Character.SURROGATE || direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT
                    || direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
                    || unit >= 0x1100 && unit <= 0x11FF) {
                return true;
            }
        }
        return false;
    }

    static BreakIterator boundaries(String text) {
        BreakIterator iterator = BreakIterator.getCharacterInstance(Locale.ROOT);
        iterator.setText(text);
        return iterator;
    }

    static String cluster(String text, int start, int end, Font font) {
        String raw = text.substring(start, end);
        if (raw.length() > 1) {
            String normalized = Normalizer.normalize(raw, Normalizer.Form.NFC);
            if (normalized.length() <= raw.length() && !raw.equals(normalized)
                    && normalized.codePoints().allMatch(cp -> font.glyph(cp) != null)) {
                return normalized;
            }
        }
        return raw;
    }

    private static String mirror(String value) {
        return switch (value) {
            case "(" -> ")";
            case ")" -> "(";
            case "[" -> "]";
            case "]" -> "[";
            case "{" -> "}";
            case "}" -> "{";
            case "<" -> ">";
            case ">" -> "<";
            default -> value;
        };
    }

    Cell[] cells() {
        return cells;
    }

    void resolvePositions() {
        // At a direction boundary the lower embedding level supplies the primary caret.
        int[] levels = new int[positions.length];
        for (Cell cell : cells) {
            if (cell.start >= end) {
                continue;
            }
            boolean rtl = (cell.level & 1) != 0;
            float leading = rtl ? cell.right : cell.left;
            float trailing = rtl ? cell.left : cell.right;
            for (int index = cell.start; index <= cell.end; index++) {
                int offset = index - start;
                if (levels[offset] == 0 || cell.level + 1 < levels[offset]) {
                    positions[offset] = index == cell.end ? trailing : leading;
                    levels[offset] = cell.level + 1;
                }
            }
        }
        // A trailing run in the opposite direction shares its inner boundary with
        // the previous run. Keep both paragraph endpoints reachable by arrow keys.
        if (cells.length > 0) {
            int first = 0;
            int last = cells.length - 1;
            while (first <= last && cells[first].start >= end) {
                first++;
            }
            while (last >= first && cells[last].start >= end) {
                last--;
            }
            if (first <= last) {
                positions[0] = rightToLeft ? cells[last].right : cells[first].left;
                positions[end - start] = rightToLeft ? cells[first].left : cells[last].right;
            }
        }
    }

    float position(int index) {
        return positions[Math.clamp(index, start, end) - start];
    }

    int closest(float x) {
        int best = start;
        float distance = Math.abs(x - position(start));
        for (Cell cell : cells) {
            float next = Math.abs(x - position(cell.end));
            if (next < distance) {
                best = cell.end;
                distance = next;
            }
        }
        return best;
    }

    int adjacent(int index, boolean right) {
        float origin = position(index);
        float distance = Float.POSITIVE_INFINITY;
        int best = index;
        for (int i = -1; i < cells.length; i++) {
            int candidate = i < 0 ? start : cells[i].end;
            float delta = (position(candidate) - origin) * (right ? 1 : -1);
            if (delta > 0 && delta < distance) {
                best = candidate;
                distance = delta;
            }
        }
        return best;
    }

    void select(List<Rect> output, TextLine line, float height, int from, int to) {
        float left = 0;
        float right = 0;
        boolean selected = false;
        for (Cell cell : cells) {
            if (cell.start < to && cell.end > from && cell.start < end) {
                if (!selected) {
                    left = cell.left;
                }
                selected = true;
                right = cell.right;
            } else if (selected) {
                output.add(new Rect(line.x() + Math.min(left, right), line.y(), Math.abs(right - left), height));
                selected = false;
            }
        }
        if (selected) {
            output.add(new Rect(line.x() + Math.min(left, right), line.y(), Math.abs(right - left), height));
        }
    }

    static final class Cell {
        private final int start;
        private final int end;
        private final String text;
        private final int level;
        private List<HarfBuzzLayout.Item> items;
        private float advance;
        private float left;
        private float right;

        Cell(int start, int end, String text, int level) {
            this.start = start;
            this.end = end;
            this.text = text;
            this.level = level;
        }

        String text() {
            return !shaped() && (level & 1) != 0 && text.length() == 1 ? mirror(text) : text;
        }

        String logicalText() {
            return text;
        }

        int level() {
            return level;
        }

        void shape(float width, List<HarfBuzzLayout.Item> glyphs) {
            advance = width;
            items = glyphs;
        }

        boolean shaped() {
            return items != null;
        }

        float advance() {
            return advance;
        }

        List<HarfBuzzLayout.Item> items() {
            return items;
        }

        int start() {
            return start;
        }

        void place(float before, float after) {
            left = before;
            right = after;
            // TextLayout now owns the quads. Navigation only needs cell ranges and positions.
            items = null;
        }
    }
}
