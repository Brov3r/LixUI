package com.lixui.text;

import com.lixui.geometry.Rect;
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
    private final Map<Rect, Font> regions = new IdentityHashMap<>();
    private final long pageBudget;
    private long used;
    private boolean shapeAll;

    DynamicAtlas(Font base, FontData primary, List<FontData> fallbacks, long pageBudget) {
        this.base = base;
        this.pageBudget = pageBudget;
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
        if (used == pageBudget) {
            return;
        }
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
            int bytes = page.atlas().pixels().length;
            if (bytes > pageBudget - used) {
                return;
            }
            used += bytes;
            for (int i = 0; i < count; i++) {
                Glyph glyph = page.glyph(requested[i]);
                extra.put(requested[i], glyph);
                sources.put(requested[i], face);
                if (!glyph.uv().isEmpty()) {
                    regions.put(glyph.uv(), page);
                }
            }
        }
    }

    synchronized Font page(Rect uv) {
        return regions.getOrDefault(uv, base);
    }

    synchronized boolean usesBaseAtlas(List<TextGlyph> run) {
        if (!regions.isEmpty()) {
            for (int i = 0; i < run.size(); i++) {
                if (regions.containsKey(run.get(i).uv())) {
                    return false;
                }
            }
        }
        return true;
    }

    synchronized long used() {
        return used;
    }

    DynamicAtlas restyle(Font styled) {
        DynamicAtlas result = new DynamicAtlas(styled, faces.getFirst().data,
                faces.stream().skip(1).map(face -> face.data).toList(), pageBudget);
        result.shapeAll = shapeAll;
        return result;
    }

    void enableFullShaping() {
        shapeAll = true;
    }

    boolean shapeAll() {
        return shapeAll;
    }

    Face face(String cluster) {
        for (Face face : faces) {
            if (face.supports(cluster)) {
                return face;
            }
        }
        return null;
    }

    synchronized Glyph nominal(Face face, int cp) {
        if (base.baked(cp) != null) {
            return face == faces.getFirst() ? base.baked(cp) : null;
        }
        Glyph value = glyph(cp);
        return sources.get(cp) == face ? value : null;
    }

    synchronized boolean prepare(Face face, int[] ids) {
        int[] missing = Arrays.stream(ids).filter(id -> id > 0 && !face.substitutions.containsKey(id))
                .distinct().toArray();
        for (int start = 0; start < missing.length; start += BLOCK) {
            int[] block = Arrays.copyOfRange(missing, start, Math.min(missing.length, start + BLOCK));
            Font page = Font.bake(face.data, base.pixelSize(), block, base.style(), 0, false, true);
            int bytes = page.atlas().pixels().length;
            if (bytes > pageBudget - used) {
                return false;
            }
            used += bytes;
            for (int id : block) {
                Glyph glyph = page.baked(id);
                face.substitutions.put(id, glyph);
                if (!glyph.uv().isEmpty()) {
                    regions.put(glyph.uv(), page);
                }
            }
        }
        return true;
    }

    synchronized Glyph substitution(Face face, int id) {
        return face.substitutions.get(id);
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

    static final class Face {
        private final FontData data;
        private final Map<Integer, Glyph> substitutions = new HashMap<>();
        private final STBTTFontinfo info = STBTTFontinfo.create();
        private final float scale;

        Face(FontData data, float size) {
            this.data = data;
            Font.initialize(info, data.buffer());
            scale = STBTruetype.stbtt_ScaleForPixelHeight(info, size);
        }

        boolean contains(int codepoint) {
            return index(codepoint) != 0;
        }

        private boolean supports(String cluster) {
            for (int i = 0; i < cluster.length(); ) {
                int cp = cluster.codePointAt(i);
                if (Character.getType(cp) != Character.FORMAT && cp != 0xFE0F && cp != 0xFE0E && !contains(cp)) {
                    return false;
                }
                i += Character.charCount(cp);
            }
            return true;
        }

        int index(int codepoint) {
            int index = STBTruetype.stbtt_FindGlyphIndex(info, codepoint);
            Reference.reachabilityFence(data);
            return index;
        }

        FontData data() {
            return data;
        }

        float scale() {
            return scale;
        }

        float kerning(int first, int second) {
            float value = STBTruetype.stbtt_GetCodepointKernAdvance(info, first, second) * scale;
            Reference.reachabilityFence(data);
            return value;
        }
    }
}
