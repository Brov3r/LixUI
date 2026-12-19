package com.lixui.text;

import org.lwjgl.util.harfbuzz.HarfBuzz;
import org.slf4j.LoggerFactory;

import java.lang.Character.UnicodeScript;
import java.lang.ref.Reference;
import java.util.ArrayList;
import java.util.List;

/** Shapes logical, single-face script runs before the visual bidi reordering step. */
final class HarfBuzzLayout {
    private HarfBuzzLayout() {
    }

    record Item(Glyph glyph, int source, float x, float y) {
    }

    private static final class Support {
        private static final boolean AVAILABLE = load();

        private static boolean load() {
            try {
                return HarfBuzz.hb_version_string() != null;
            } catch (LinkageError unavailable) {
                LoggerFactory.getLogger(HarfBuzzLayout.class).warn("HarfBuzz unavailable; using basic text layout.",
                        unavailable);
                return false;
            }
        }
    }

    static boolean available() {
        return Support.AVAILABLE;
    }

    static boolean required(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x300 && c < 0x370 || c >= 0x590 && c <= 0x1CFF || c >= 0xA800 && c <= 0xAAFF
                    || c == 0x200D || Character.isHighSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    static void shape(VisualLine.Cell[] cells, DynamicAtlas atlas) {
        for (int start = 0; start < cells.length; ) {
            VisualLine.Cell first = cells[start];
            DynamicAtlas.Face face = atlas.face(first.logicalText());
            if (face == null || Character.isISOControl(first.logicalText().codePointAt(0))) {
                start++;
                continue;
            }
            UnicodeScript script = script(first);
            int end = start + 1;
            while (end < cells.length && cells[end].level() == first.level()) {
                VisualLine.Cell cell = cells[end];
                String value = cell.logicalText();
                UnicodeScript next = script(cell);
                if (Character.isISOControl(value.codePointAt(0)) || atlas.face(value) != face
                        || script != null && next != null && script != next) {
                    break;
                }
                if (script == null) {
                    script = next;
                }
                end++;
            }
            run(cells, start, end, face, atlas);
            start = end;
        }
    }

    private static UnicodeScript script(VisualLine.Cell cell) {
        UnicodeScript script = UnicodeScript.of(cell.logicalText().codePointAt(0));
        return script == UnicodeScript.COMMON || script == UnicodeScript.INHERITED ? null : script;
    }

    private static void run(VisualLine.Cell[] cells, int start, int end, DynamicAtlas.Face face, DynamicAtlas atlas) {
        long blob = HarfBuzz.hb_blob_create(face.data().buffer(), HarfBuzz.HB_MEMORY_MODE_READONLY, 0, null);
        long nativeFace = HarfBuzz.hb_face_create(blob, 0);
        long nativeFont = HarfBuzz.hb_font_create(nativeFace);
        long buffer = HarfBuzz.hb_buffer_create();
        try {
            boolean rtl = (cells[start].level() & 1) != 0;
            HarfBuzz.hb_buffer_set_direction(buffer, rtl ? HarfBuzz.HB_DIRECTION_RTL : HarfBuzz.HB_DIRECTION_LTR);
            HarfBuzz.hb_buffer_set_content_type(buffer, HarfBuzz.HB_BUFFER_CONTENT_TYPE_UNICODE);
            // Cell indices survive normalization, supplementary characters and many-to-one substitutions.
            for (int i = start; i < end; i++) {
                String value = cells[i].logicalText();
                for (int j = 0; j < value.length(); ) {
                    int cp = value.codePointAt(j);
                    HarfBuzz.hb_buffer_add(buffer, cp, i);
                    j += Character.charCount(cp);
                }
            }
            HarfBuzz.hb_buffer_guess_segment_properties(buffer);
            HarfBuzz.hb_shape(nativeFont, buffer, null);
            var infos = HarfBuzz.hb_buffer_get_glyph_infos(buffer);
            var positions = HarfBuzz.hb_buffer_get_glyph_positions(buffer);
            if (infos == null || positions == null) {
                return;
            }
            Glyph[] glyphs = new Glyph[infos.remaining()];
            int[] ids = null;
            for (int i = 0; i < glyphs.length; i++) {
                var info = infos.get(i);
                int cp = cells[info.cluster()].logicalText().codePointAt(0);
                if (info.codepoint() == 0) {
                    return;
                }
                if (face.index(cp) == info.codepoint()) {
                    glyphs[i] = atlas.nominal(face, cp);
                }
                if (glyphs[i] == null) {
                    if (ids == null) {
                        ids = new int[glyphs.length];
                    }
                    ids[i] = info.codepoint();
                }
            }
            if (ids != null && !atlas.prepare(face, ids)) {
                return;
            }
            int upper = end;
            for (int i = 0; i < glyphs.length; ) {
                int cluster = infos.get(i).cluster();
                List<Item> items = new ArrayList<>(1);
                float pen = 0;
                do {
                    var position = positions.get(i);
                    Glyph glyph = glyphs[i] != null ? glyphs[i] : atlas.substitution(face, ids[i]);
                    items.add(new Item(glyph, cells[cluster].start(), pen + position.x_offset() * face.scale(),
                            -position.y_offset() * face.scale()));
                    pen += position.x_advance() * face.scale();
                    i++;
                }
                while (i < glyphs.length && infos.get(i).cluster() == cluster);
                int limit = rtl ? upper : i == glyphs.length ? end : infos.get(i).cluster();
                // Preserve an editable caret stop for each grapheme inside a ligature.
                for (int j = cluster; j < limit; j++) {
                    cells[j].shape(pen / (limit - cluster), j == (rtl ? limit - 1 : cluster) ? items : List.of());
                }
                upper = cluster;
            }
        } finally {
            HarfBuzz.hb_buffer_destroy(buffer);
            HarfBuzz.hb_font_destroy(nativeFont);
            HarfBuzz.hb_face_destroy(nativeFace);
            HarfBuzz.hb_blob_destroy(blob);
            Reference.reachabilityFence(face);
        }
    }
}
