package com.lixui.text;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Size;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.ObjIntConsumer;

/**
 * A wrapped and optionally truncated text block relative to its top-left origin.
 * The layout stores visible glyphs and line ranges, and exposes caret and selection geometry for
 * editable controls.
 */
public final class TextLayout {
    private final Font font;
    private final String text;
    private final TextStyle style;
    private final Size size;
    private final float lineHeight;
    private final List<TextGlyph> glyphs;
    private final List<TextLine> lines;
    private final float[] advances;
    private final VisualLine[] visual;
    private final int[] sources;
    private final int[] firstGlyph;
    private final boolean[] unordered;
    private final float maxWidth;
    private final float minTop;
    private final float maxBottom;

    TextLayout(Font font, String text, TextStyle style, Size size, float lineHeight,
               List<TextGlyph> glyphs, List<TextLine> lines, float[] advances,
               int[] sources, int[] firstGlyph, VisualLine[] visual) {
        this.font = Objects.requireNonNull(font, "font");
        this.text = Objects.requireNonNull(text, "text");
        this.style = Objects.requireNonNull(style, "style");
        this.size = Objects.requireNonNull(size, "size");
        this.lineHeight = lineHeight;
        this.glyphs = List.copyOf(glyphs);
        this.lines = List.copyOf(lines);
        this.advances = advances;
        this.visual = visual;
        this.sources = sources;
        this.firstGlyph = firstGlyph;
        unordered = new boolean[lines.size()];
        float width = 0;
        float top = 0;
        float bottom = 0;
        for (int row = 0; row < lines.size(); row++) {
            float previous = Float.NEGATIVE_INFINITY;
            float y = lines.get(row).y();
            for (int index = firstGlyph[row]; index < firstGlyph[row + 1]; index++) {
                Rect bounds = glyphs.get(index).bounds();
                if (bounds.x() < previous) {
                    unordered[row] = true;
                }
                previous = bounds.x();
                width = Math.max(width, bounds.width());
                top = Math.min(top, bounds.y() - y);
                bottom = Math.max(bottom, bounds.bottom() - y);
            }
        }
        maxWidth = width;
        minTop = top;
        maxBottom = bottom;
    }

    /**
     * Returns the font whose atlas supplies the glyphs.
     *
     * @return the font used for this layout
     */
    public Font font() {
        return font;
    }

    /**
     * Visits glyphs intersecting a block-local rectangle in drawing order.
     *
     * @param area visible region before pixel snapping, or null to visit all glyphs
     * @param visitor receives each glyph and its UTF-16 source index, or the truncation
     *                index for an inserted ellipsis
     * @throws NullPointerException if the visitor is null
     */
    public void forEachGlyph(Rect area, ObjIntConsumer<TextGlyph> visitor) {
        Objects.requireNonNull(visitor, "visitor");
        if (area == null) {
            for (int index = 0; index < glyphs.size(); index++) {
                visitor.accept(glyphs.get(index), sources[index]);
            }
            return;
        }
        if (area.isEmpty() || glyphs.isEmpty()) {
            return;
        }
        int last = lineAtY(area.bottom() - minTop);
        for (int row = lineAtY(area.y() - maxBottom); row <= last; row++) {
            int start = firstGlyph[row];
            int end = firstGlyph[row + 1];
            // Negative spacing and overhanging glyphs can reverse drawing order along X.
            if (!unordered[row]) {
                int high = end;
                while (start < high) {
                    int mid = (start + high) >>> 1;
                    if (glyphs.get(mid).bounds().x() < area.x() - maxWidth) {
                        start = mid + 1;
                    } else {
                        high = mid;
                    }
                }
            }
            for (int index = start; index < end; index++) {
                TextGlyph glyph = glyphs.get(index);
                Rect bounds = glyph.bounds();
                if (!unordered[row] && bounds.x() >= area.right()) {
                    break;
                }
                if (bounds.x() < area.right() && bounds.right() > area.x()
                        && bounds.y() < area.bottom() && bounds.bottom() > area.y()) {
                    visitor.accept(glyph, sources[index]);
                }
            }
        }
    }

    /**
     * Returns the source text.
     *
     * @return the laid-out text
     */
    public String text() {
        return text;
    }

    /**
     * Returns the layout style.
     *
     * @return the text style used for this layout
     */
    public TextStyle style() {
        return style;
    }

    /**
     * Returns a mutable snapshot of the block size. Changes do not affect the cached layout.
     *
     * @return the width and height in logical UI units
     */
    public Size size() {
        return new Size(size.width(), size.height());
    }

    /**
     * Returns the resolved distance between baselines.
     *
     * @return the positive line height in logical UI units
     */
    public float lineHeight() {
        return lineHeight;
    }

    /**
     * Returns positioned glyph quads relative to the block origin.
     *
     * @return an immutable glyph list in drawing order
     */
    public List<TextGlyph> glyphs() {
        return glyphs;
    }

    /**
     * Returns laid-out line ranges relative to the block origin.
     *
     * @return an immutable line list in visual order
     */
    public List<TextLine> lines() {
        return lines;
    }

    /**
     * Returns the caret position for a UTF-16 text index.
     * The result is relative to the block origin.
     *
     * @param index UTF-16 index in the source text
     * @return the caret point at the top of the corresponding line
     */
    public Point caretPosition(int index) {
        int row = lineAt(index);
        TextLine line = lines.get(row);
        float x = line.x() + (visual != null && visual[row] != null
                ? visual[row].position(index) : caretX(line, index));
        return new Point(x, line.y());
    }

    /**
     * Returns the closest UTF-16 text index for a point in block-local coordinates.
     *
     * @param x horizontal position relative to the block origin
     * @param y vertical position relative to the block origin
     * @return the closest text index
     */
    public int caretIndexAt(float x, float y) {
        int row = lineAtY(y);
        TextLine line = lines.get(row);
        if (visual != null && visual[row] != null) {
            return visual[row].closest(x - line.x());
        }
        int bestIndex = line.start();
        float bestDistance = Math.abs(x - line.x());
        int index = line.start();
        while (index < line.end()) {
            int codepoint = text.codePointAt(index);
            index += Character.charCount(codepoint);
            float distance = Math.abs(x - (line.x() + advances[index - 1]));
            if (distance < bestDistance) {
                bestDistance = distance;
                bestIndex = index;
            }
        }
        return bestIndex;
    }

    /**
     * Finds the adjacent visual caret on the same line, keeping grapheme clusters intact.
     *
     * @param index source UTF-16 caret offset
     * @param right true to move towards increasing screen X
     * @return the adjacent offset or the current offset at a visual edge
     */
    public int adjacentCaret(int index, boolean right) {
        int row = lineAt(index);
        TextLine line = lines.get(row);
        int offset = Math.clamp(index, line.start(), line.end());
        if (visual != null && visual[row] != null) {
            return visual[row].adjacent(offset, right);
        }
        return right ? Math.min(line.end(), offset + 1) : Math.max(line.start(), offset - 1);
    }

    /**
     * Returns selection rectangles between two UTF-16 text indexes.
     * Rectangles are relative to the block origin and may span multiple lines.
     *
     * @param start selection start index
     * @param end selection end index
     * @return an immutable list of selection rectangles
     */
    public List<Rect> selectionRects(int start, int end) {
        int from = Math.max(0, Math.min(start, end));
        int to = Math.min(text.length(), Math.max(start, end));
        if (from >= to) {
            return List.of();
        }
        List<Rect> rects = new ArrayList<>();
        for (int row = lineAt(from); row < lines.size(); row++) {
            TextLine line = lines.get(row);
            if (line.start() >= to) {
                break;
            }
            int lineStart = Math.max(from, line.start());
            int lineEnd = Math.min(to, line.end());
            if (lineStart >= lineEnd) {
                continue;
            }
            if (visual != null && visual[row] != null) {
                visual[row].select(rects, line, lineHeight, lineStart, lineEnd);
                continue;
            }
            float first = line.x() + caretX(line, lineStart);
            float second = line.x() + caretX(line, lineEnd);
            rects.add(new Rect(Math.min(first, second), line.y(),
                    Math.abs(second - first), lineHeight));
        }
        return List.copyOf(rects);
    }

    private int lineAt(int index) {
        int low = 0;
        int high = lines.size();
        while (low + 1 < high) {
            int mid = (low + high) >>> 1;
            if (lines.get(mid).start() <= index) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return low;
    }

    /**
     * Finds the visual row containing a vertical position.
     *
     * @param y vertical coordinate relative to the block origin
     * @return the row index clamped to the first and last visible rows
     */
    public int lineAtY(float y) {
        int low = 0;
        int high = lines.size();
        while (low + 1 < high) {
            int mid = (low + high) >>> 1;
            if (lines.get(mid).y() <= y) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return low;
    }

    private float caretX(TextLine line, int index) {
        int end = Math.min(index, line.end());
        return end <= line.start() ? 0 : advances[end - 1];
    }
}
