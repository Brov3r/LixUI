package com.lixui.render;

import com.lixui.geometry.Rect;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One immutable texture shared by named images. Each region has a one-texel duplicate border
 * for linear filtering. Release the backing texture once, never the individual regions.
 */
public final class ImageAtlas {
    private static final int LIMIT = 4096;
    private final Map<String, Texture> regions = new HashMap<>();
    private final Texture texture;

    /**
     * Packs and uploads images in descending height order.
     *
     * @param renderer owning renderer
     * @param images named raster images or SVG icons at the intended pixel size
     * @throws IllegalArgumentException if the collection is empty or exceeds one 4096-pixel page
     * @throws NullPointerException if a key, image or renderer is null
     */
    public ImageAtlas(RenderManager renderer, Map<String, ImageData> images) {
        var entries = new ArrayList<>(Map.copyOf(images).entrySet());
        entries.sort(Comparator.comparingInt(entry -> -entry.getValue().height()));
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("Empty atlas.");
        }
        int width = 1;
        long area = 0;
        for (var entry : entries) {
            ImageData image = entry.getValue();
            width = Math.max(width, image.width() + 2);
            area += (long) (image.width() + 2) * (image.height() + 2);
        }
        if (width > LIMIT || area > LIMIT * LIMIT) {
            throw new IllegalArgumentException("Atlas is too large.");
        }
        width = Math.max(width, (int) Math.ceil(Math.sqrt(area)));
        Map<String, Rect> slots = new HashMap<>();
        int x = 0;
        int y = 0;
        int row = 0;
        for (var entry : entries) {
            ImageData image = entry.getValue();
            if (x + image.width() + 2 > width) {
                y += row;
                row = 0;
                x = 0;
            }
            row = Math.max(row, image.height() + 2);
            slots.put(entry.getKey(), new Rect(x + 1, y + 1, image.width(), image.height()));
            x += image.width() + 2;
        }
        int height = y + row;
        if (height > LIMIT) {
            throw new IllegalArgumentException("Atlas is too tall.");
        }
        byte[] pixels = new byte[width * height * 4];
        for (var entry : entries) {
            ImageData image = entry.getValue();
            Rect slot = slots.get(entry.getKey());
            for (int j = -1; j <= image.height(); j++) {
                int source = Math.clamp(j, 0, image.height() - 1) * image.width() * 4;
                int target = (((int) slot.y() + j) * width + (int) slot.x()) * 4;
                int bytes = image.width() * 4;
                System.arraycopy(image.pixels(), source, pixels, target, bytes);
                System.arraycopy(image.pixels(), source, pixels, target - 4, 4);
                System.arraycopy(image.pixels(), source + bytes - 4, pixels, target + bytes, 4);
            }
        }
        texture = renderer.createTexture(new ImageData(width, height, pixels));
        for (var entry : entries) {
            ImageData image = entry.getValue();
            Rect slot = slots.get(entry.getKey());
            Rect uv = new Rect(slot.x() / width, slot.y() / height, slot.width() / width, slot.height() / height);
            regions.put(entry.getKey(), new Region(texture, image.width(), image.height(), uv,
                    ImageData.source(image)));
        }
    }

    /**
     * Returns the shared texture for lifetime management.
     *
     * @return texture owning all regions
     */
    public Texture texture() {
        return texture;
    }

    /**
     * Looks up an image for use with widgets and drawing commands.
     *
     * @param name image key
     * @return texture view with the original dimensions
     * @throws NullPointerException if the name is null
     * @throws IllegalArgumentException if the name is absent
     */
    public Texture region(String name) {
        Texture region = regions.get(Objects.requireNonNull(name));
        if (region == null) {
            throw new IllegalArgumentException("Unknown image: " + name);
        }
        return region;
    }

    record Region(Texture page, int width, int height, Rect uv, ImageData.VectorSource vector) implements Texture {
        Rect map(Rect local) {
            if (local.x() == 0 && local.y() == 0 && local.width() == 1 && local.height() == 1) {
                return uv;
            }
            return new Rect(uv.x() + local.x() * uv.width(), uv.y() + local.y() * uv.height(),
                    local.width() * uv.width(), local.height() * uv.height());
        }
    }
}
