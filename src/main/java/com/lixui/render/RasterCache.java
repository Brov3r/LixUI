package com.lixui.render;

import com.lixui.geometry.Rect;
import com.lixui.text.Font;
import com.lixui.text.Glyph;
import com.lixui.text.TextGlyph;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Keeps raster variants alive through submission; eviction happens only between frames. */
final class RasterCache {
    private static final long BUDGET = 32L << 20;
    private final Map<Texture, ImageData.VectorSource> vectors = new IdentityHashMap<>();
    private final Map<Rect, Key> fields = new IdentityHashMap<>();
    private final LinkedHashMap<Key, Variant> variants = new LinkedHashMap<>(16, 0.75f, true);
    private final RenderBackend backend;
    private long bytes;

    RasterCache(RenderBackend backend) {
        this.backend = backend;
    }

    void register(Texture texture, ImageData image) {
        ImageData.VectorSource source = ImageData.source(image);
        if (source != null) {
            vectors.put(texture, source);
        }
    }

    boolean vector(Texture texture) {
        return texture instanceof ImageAtlas.Region region ? region.vector() != null : vectors.containsKey(texture);
    }

    Texture vector(Texture texture, int width, int height) {
        if (texture.width() == width && texture.height() == height) {
            return texture;
        }
        Key key = new Key(texture, width, height);
        Variant variant = variants.get(key);
        if (variant == null) {
            var source = texture instanceof ImageAtlas.Region region ? region.vector() : vectors.get(texture);
            ImageData image = source.rasterize(width, height);
            Texture owner = texture instanceof ImageAtlas.Region region ? region.page() : texture;
            variant = new Variant(owner, backend.createTexture(image, texture.options()), Map.of());
            put(key, variant);
        }
        return variant.texture;
    }

    Variant font(Font font, TextGlyph glyph, float height) {
        Key key = new Key(font.atlas(glyph), 0, Float.floatToIntBits(height));
        Variant variant = variants.get(key);
        if (variant == null) {
            Font.RasterPage page = font.rasterPage(glyph, height);
            variant = new Variant(font, backend.createTexture(page.image()), page.replacements());
            put(key, variant);
        }
        return variant;
    }

    Variant field(Font font, List<TextGlyph> run, int start, int end) {
        TextGlyph first = run.get(start);
        Key key = fields.get(first.uv());
        if (key != null) {
            return variants.get(key);
        }
        // Pack newly encountered glyphs together without moving any previously issued UVs.
        var regions = new HashSet<Rect>();
        for (int i = start; i < end && regions.size() < 128; i++) {
            Rect uv = run.get(i).uv();
            if (!fields.containsKey(uv)) {
                regions.add(uv);
            }
        }
        Font.RasterPage page = font.msdfPage(first, regions);
        Variant variant = new Variant(font, backend.createTexture(page.image()), page.replacements());
        key = new Key(first.uv(), -1, 0);
        for (Rect uv : page.replacements().keySet()) {
            fields.put(uv, key);
        }
        put(key, variant);
        return variant;
    }

    private void put(Key key, Variant variant) {
        variants.put(key, variant);
        bytes += variant.bytes();
    }

    boolean trim() {
        boolean removed = false;
        while (bytes > BUDGET || variants.size() > 128) {
            var oldest = variants.pollFirstEntry();
            release(oldest.getKey(), oldest.getValue());
            removed = true;
        }
        return removed;
    }

    void remove(Object owner) {
        if (owner instanceof Texture texture) {
            vectors.remove(texture);
        }
        variants.entrySet().removeIf(entry -> {
            if (entry.getValue().owner != owner) {
                return false;
            }
            release(entry.getKey(), entry.getValue());
            return true;
        });
    }

    private void release(Key key, Variant variant) {
        if (key.width == -1) {
            for (Rect uv : variant.glyphs.keySet()) {
                fields.remove(uv);
            }
        }
        bytes -= variant.bytes();
        backend.destroyTexture(variant.texture);
    }

    private record Key(Object source, int width, int height) {
        /**
         * Compares source objects by identity so owners with equal payloads stay independent.
         *
         * @param other candidate key
         * @return true for the same source and size
         */
        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && source == key.source && width == key.width && height == key.height;
        }

        /**
         * Hashes the source identity and dimensions.
         *
         * @return hash consistent with identity comparison
         */
        @Override
        public int hashCode() {
            return (System.identityHashCode(source) * 31 + width) * 31 + height;
        }
    }

    record Variant(Object owner, Texture texture, Map<Rect, Glyph> glyphs) {
        long bytes() {
            return (long) texture.width() * texture.height() * 4;
        }
    }
}
