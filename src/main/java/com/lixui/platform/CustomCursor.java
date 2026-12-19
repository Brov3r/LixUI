package com.lixui.platform;

import com.lixui.render.ImageData;

import java.util.Objects;

/**
 * An immutable snapshot of an RGBA cursor and its click position in image pixels.
 */
public final class CustomCursor {
    private final ImageData image;
    private final int hotspotX;
    private final int hotspotY;

    /**
     * Copies the pixels and checks that the hotspot lies inside the image.
     *
     * @param image decoded image with its final cursor dimensions
     * @param hotspotX zero-based column of the click position
     * @param hotspotY zero-based row of the click position
     * @throws NullPointerException if the image is null
     * @throws IllegalArgumentException if the hotspot lies outside the image
     */
    public CustomCursor(ImageData image, int hotspotX, int hotspotY) {
        Objects.requireNonNull(image, "image");
        if (hotspotX < 0 || hotspotY < 0 || hotspotX >= image.width() || hotspotY >= image.height()) {
            throw new IllegalArgumentException("The cursor hotspot must be inside the image.");
        }
        this.image = copy(image);
        this.hotspotX = hotspotX;
        this.hotspotY = hotspotY;
    }

    /**
     * Returns an independent copy suitable for a native cursor upload.
     *
     * @return a copy of the cursor pixels and dimensions
     */
    public ImageData image() {
        return copy(image);
    }

    /**
     * Returns the horizontal click position.
     *
     * @return column measured from the left edge in pixels
     */
    public int hotspotX() {
        return hotspotX;
    }

    /**
     * Returns the vertical click position.
     *
     * @return row measured from the top edge in pixels
     */
    public int hotspotY() {
        return hotspotY;
    }

    private static ImageData copy(ImageData data) {
        return new ImageData(data.width(), data.height(), data.pixels().clone());
    }
}
