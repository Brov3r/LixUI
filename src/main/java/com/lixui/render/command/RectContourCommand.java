package com.lixui.render.command;

import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.Paint;

import java.util.Objects;

/**
 * An analytic rounded rectangle with an optional inner cutout and arbitrary gradient stops.
 *
 * @param bounds outer bounds in local coordinates
 * @param radius outer corner radius
 * @param width inward stroke width, or zero for a fill
 * @param paint paint sampled in local coordinates
 * @param clip viewport clipping rectangle
 * @param transform local-to-viewport transformation
 */
public record RectContourCommand(Rect bounds, float radius, float width, Paint paint, Rect clip,
                                 Transform transform) implements DrawCommand {
    /**
     * Creates a contour, clamping the outer radius to the bounds.
     *
     * @param bounds local outer rectangle
     * @param radius non-negative outer corner radius
     * @param width non-negative inset of the inner contour, or zero to fill
     * @param paint solid color or gradient
     * @param clip viewport clipping rectangle
     * @param transform mapping to the viewport
     * @throws IllegalArgumentException if the width or radius is negative or non-finite
     * @throws NullPointerException if a reference argument is null
     */
    public RectContourCommand {
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(paint, "paint");
        Objects.requireNonNull(clip, "clip");
        Objects.requireNonNull(transform, "transform");
        if (!Float.isFinite(radius) || radius < 0 || !Float.isFinite(width) || width < 0) {
            throw new IllegalArgumentException("Invalid rectangle radius or width.");
        }
        radius = Math.min(radius, Math.min(bounds.width(), bounds.height()) / 2);
    }

    /**
     * Returns the solid contour color or white for a gradient.
     *
     * @return the straight-alpha vertex color
     */
    @Override
    public Color color() {
        return paint instanceof Paint.Solid solid ? solid.color() : Color.WHITE;
    }
}
