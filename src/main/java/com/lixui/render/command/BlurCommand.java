package com.lixui.render.command;

import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.render.Texture;

import java.util.Objects;

/**
 * A blurred image, viewport snapshot or soft rounded shadow.
 *
 * @param bounds destination before adding the shadow falloff
 * @param radius corner radius in local units
 * @param sigma standard deviation in source texels or local shadow units
 * @param texture standalone source texture, or null for a shadow
 * @param background true to sample the viewport instead of fitting the source to the bounds
 * @param color shadow color or white with the image opacity
 * @param clip active viewport clip
 * @param transform local-to-viewport transformation
 */
public record BlurCommand(Rect bounds, float radius, float sigma, Texture texture, boolean background,
                          Color color, Rect clip, Transform transform) implements DrawCommand {
    /**
     * Creates a blur, clamping the radius to half the smaller dimension.
     *
     * @param bounds local shape bounds
     * @param radius non-negative corner radius
     * @param sigma positive blur width
     * @param texture source, or null for a shadow
     * @param background whether the image spans the viewport
     * @param color shadow color or white with the image opacity
     * @param clip active clip
     * @param transform local transformation
     * @throws IllegalArgumentException if the radius or blur width is invalid
     * @throws NullPointerException if a required argument is missing
     */
    public BlurCommand {
        Objects.requireNonNull(color);
        Objects.requireNonNull(clip);
        Objects.requireNonNull(transform);
        if (background) {
            Objects.requireNonNull(texture);
        }
        if (!Float.isFinite(radius) || radius < 0 || !Float.isFinite(sigma) || sigma <= 0) {
            throw new IllegalArgumentException("Expected a non-negative radius and a positive sigma.");
        }
        radius = Math.min(radius, Math.min(bounds.width(), bounds.height()) / 2);
    }
}
