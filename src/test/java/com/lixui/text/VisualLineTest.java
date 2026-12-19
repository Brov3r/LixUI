package com.lixui.text;

import com.lixui.geometry.Rect;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.render.ImageData;
import com.lixui.widget.control.Input;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VisualLineTest {
    private static Font font() {
        Map<Integer, Glyph> glyphs = new HashMap<>();
        "ABéאבג👩💻".codePoints().forEach(cp ->
                glyphs.put(cp, new Glyph(cp, new Rect(0, 0, 1, 1), 0, -8, 8, 10, 10)));
        return new Font(new ImageData(1, 1, new byte[4]), 12, 9, -3, 12, 0,
                FontStyle.REGULAR, glyphs, Map.of());
    }

    @Test
    void reordersGlyphsWithoutReorderingSourceOffsetsOrMergingDisjointSelections() {
        TextLayout layout = font().layoutBlockRelative("AאבגB", TextStyle.DEFAULT);
        List<Integer> order = new ArrayList<>();
        layout.forEachGlyph(null, (glyph, source) -> order.add(source));
        assertEquals(List.of(0, 3, 2, 1, 4), order);
        assertEquals(List.of(new Rect(0, 0, 10, 12), new Rect(30, 0, 10, 12)),
                layout.selectionRects(0, 2));
        assertEquals(2, layout.caretIndexAt(30, 0));
        assertEquals(3, layout.adjacentCaret(2, false));
        assertEquals(2, layout.adjacentCaret(3, true));
    }

    @Test
    void keepsTheFinalCaretReachableAfterAnOppositeDirectionRun() {
        TextLayout layout = font().layoutBlockRelative("Aאבג", TextStyle.DEFAULT);
        assertEquals(40, layout.caretPosition(4).x());
        assertEquals(4, layout.caretIndexAt(40, 0));
        assertEquals(4, layout.adjacentCaret(2, true));
        TextLayout reverse = font().layoutBlockRelative("אבAB", TextStyle.DEFAULT);
        assertEquals(0, reverse.caretPosition(4).x());
        assertEquals(4, reverse.caretIndexAt(0, 0));
    }

    @Test
    void movesVisuallyThroughRightToLeftText() {
        Font font = font();
        TextLayout layout = font.layoutBlockRelative("אבג", TextStyle.DEFAULT);
        assertEquals(30, layout.caretPosition(0).x());
        assertEquals(0, layout.caretPosition(3).x());
        assertEquals(3, layout.caretIndexAt(0, 0));
        class Field extends Input {
            void right() {
                onKeyPressed(Key.RIGHT, Modifiers.NONE, false);
            }
        }
        Field field = new Field();
        field.setFont(font);
        field.setText("אבג");
        field.right();
        assertEquals(2, field.caretIndex());
    }

    @Test
    void wrapsAndTruncatesOnlyAtGraphemeBoundaries() {
        Font font = font();
        TextStyle wrap = new TextStyle(10, 0, 0, TextOverflow.CLIP,
                HorizontalAlignment.LEFT, VerticalAlignment.TOP);
        TextLayout layout = font.layoutBlockRelative("Ae\u0301👩‍💻B", wrap);
        assertEquals(List.of(1, 3, 8, 9), layout.lines().stream().map(TextLine::end).toList());
        assertEquals(layout.caretPosition(1), layout.caretPosition(2));
        assertEquals(10, font.measure("e\u0301").width());
        assertEquals(3, layout.caretIndexAt(6, 25));
        assertEquals(8, layout.caretIndexAt(17, 25));
        Input input = new Input("A👩‍💻B");
        input.setCaretIndex(4);
        assertEquals(1, input.caretIndex());
        input.setMaxLength(3);
        assertEquals("A", input.text());
    }
}
