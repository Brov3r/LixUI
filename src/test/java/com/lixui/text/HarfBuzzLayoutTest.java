package com.lixui.text;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HarfBuzzLayoutTest {
    @Test
    void defaultFontsGrowOnDemandWhileExplicitCoverageStaysFixed() {
        FontData data = SystemFonts.findDefault().orElseThrow();
        Font dynamic = Font.load(data, 18);
        Font fixed = Font.load(data, 18, Font.defaultCodepoints());
        assertTrue(dynamic.isDynamic());
        assertFalse(fixed.isDynamic());
        assertEquals(fixed.atlasBytes(), dynamic.atlasBytes());
        var oldSize = fixed.measure("AV Привет");
        var newSize = dynamic.measure("AV Привет");
        assertEquals(oldSize.width(), newSize.width());
        assertEquals(oldSize.height(), newSize.height());
        assertEquals(1, dynamic.layout("Ω", 0, 0).size());
        assertTrue(dynamic.atlasBytes() > fixed.atlasBytes());
        assertTrue(dynamic.usesBaseAtlas(dynamic.layout("AV", 0, 0)));
        assertFalse(dynamic.usesBaseAtlas(dynamic.layout("AΩ", 0, 0)));
        assertTrue(fixed.layout("Ω", 0, 0).isEmpty());
    }

    @Test
    void arabicJoiningRetainsVisualOrderLigatureCaretsAndScaledOutlines() {
        FontData data = SystemFonts.find("Arial").or(() -> SystemFonts.find("DejaVu Sans")).orElseThrow();
        Font font = Font.loadDynamic(data, 24, List.of());
        assertEquals(4, font.preload("سلام"));
        TextLayout layout = font.layoutBlockRelative("سلام", TextStyle.DEFAULT);
        List<Integer> sources = new ArrayList<>();
        layout.forEachGlyph(null, (glyph, index) -> sources.add(index));
        assertEquals(List.of(3, 1, 0), sources);
        assertTrue(layout.caretPosition(1).x() > layout.caretPosition(2).x());
        assertTrue(layout.caretPosition(2).x() > layout.caretPosition(3).x());
        assertEquals(2, layout.caretIndexAt(layout.caretPosition(2).x(), 0));
        assertEquals(0, layout.caretPosition(4).x());
        assertSame(layout, font.layoutBlockRelative("سلام", TextStyle.DEFAULT));
        var ligature = layout.glyphs().get(1);
        assertTrue(font.rasterPage(ligature, 48).replacements().get(ligature.uv()).width() > 0);
        var measured = font.measure("سلام");
        assertEquals(layout.lines().getFirst().width(), measured.width());
        assertEquals(font.lineHeight(), measured.height());
        measured.set(0, 0);
        assertTrue(layout.size().width() > 0);
        var wrap = new TextStyle(layout.size().width() + 0.1f, 0, 0, TextOverflow.CLIP,
                HorizontalAlignment.LEFT, VerticalAlignment.TOP);
        assertEquals(List.of(4, 9), font.layoutBlockRelative("سلام سلام", wrap).lines()
                .stream().map(TextLine::end).toList());
    }

    @Test
    void fullShapingHandlesTabsCombiningMarksAndLongRunsWithoutNativeStackGrowth() {
        Font font = Font.loadShaped(SystemFonts.findDefault().orElseThrow(), 18, List.of(), 4L << 20);
        TextLayout layout = font.layoutBlockRelative("Cafe\u0301\tfile", TextStyle.DEFAULT);
        assertEquals(layout.caretPosition(3), layout.caretPosition(4));
        assertTrue(layout.caretPosition(6).x() > layout.caretPosition(5).x());
        assertFalse(layout.selectionRects(6, 8).isEmpty());
        assertEquals(20000, font.layout("a".repeat(20000), 0, 0).size());
        assertTrue(font.styled(FontStyle.BOLD).measure("office").width() > 0);
    }
}
