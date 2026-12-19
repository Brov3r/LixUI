package com.lixui.text;

import com.lixui.geometry.Rect;
import com.lixui.render.ImageData;
import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTruetype;

import java.lang.ref.Reference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Immutable pages keep previously returned glyph UVs valid as new scripts are encountered. */
final class DynamicAtlas {
    private static final int BLOCK = 128;
    private final Font base;
    private final List<Face> faces = new ArrayList<>();
    private final BitSet loaded = new BitSet();
    private final Map<Integer, Glyph> extra = new HashMap<>();
    private final Map<Integer, Face> sources = new HashMap<>();
    private final Map<Rect, ImageData> regions = new IdentityHashMap<>();

    DynamicAtlas(Font base, FontData primary, List<FontData> fallbacks) {
        this.base = base;
        faces.add(new Face(primary, base.pixelSize()));
        for (FontData data : fallbacks) {
            faces.add(new Face(data, base.pixelSize()));
        }
    }

    synchronized Glyph glyph(int codepoint) {
        if (!Character.isValidCodePoint(codepoint) || Character.getType(codepoint) == Character.SURROGATE) {
            return null;
        }
        int block = codepoint / BLOCK;
        if (!loaded.get(block)) {
            load(block * BLOCK);
            loaded.set(block);
        }
        return extra.get(codepoint);
    }

    private void load(int start) {
        int[] requested = new int[BLOCK];
        for (Face face : faces) {
            int count = 0;
            for (int cp = start; cp < start + BLOCK; cp++) {
                if (base.baked(cp) == null && !extra.containsKey(cp) && face.contains(cp)) {
                    requested[count++] = cp;
                }
            }
            if (count == 0) {
                continue;
            }
            // Kerning is queried directly on the face so it also works across page boundaries.
            Font page = Font.bake(face.data, base.pixelSize(), Arrays.copyOf(requested, count),
                    base.style(), base.letterSpacing(), false);
            for (int i = 0; i < count; i++) {
                Glyph glyph = page.glyph(requested[i]);
                extra.put(requested[i], glyph);
                sources.put(requested[i], face);
                if (!glyph.uv().isEmpty()) {
                    regions.put(glyph.uv(), page.atlas());
                }
            }
        }
    }

    synchronized ImageData image(Rect uv) {
        return regions.getOrDefault(uv, base.atlas());
    }

    synchronized float kerning(int first, int second) {
        Face a = source(first);
        Face b = source(second);
        return a != null && a == b ? a.kerning(first, second) : 0;
    }

    private Face source(int codepoint) {
        if (base.baked(codepoint) != null) {
            return faces.getFirst();
        }
        return glyph(codepoint) == null ? null : sources.get(codepoint);
    }

    private static final class Face {
        private final FontData data;
        private final STBTTFontinfo info = STBTTFontinfo.create();
        private final float scale;

        Face(FontData data, float size) {
            this.data = data;
            Font.initialize(info, data.buffer());
            scale = STBTruetype.stbtt_ScaleForPixelHeight(info, size);
        }

        boolean contains(int codepoint) {
            boolean present = STBTruetype.stbtt_FindGlyphIndex(info, codepoint) != 0;
            Reference.reachabilityFence(data);
            return present;
        }

        float kerning(int first, int second) {
            float value = STBTruetype.stbtt_GetCodepointKernAdvance(info, first, second) * scale;
            Reference.reachabilityFence(data);
            return value;
        }
    }
}
