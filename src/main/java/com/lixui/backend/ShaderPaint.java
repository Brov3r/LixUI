package com.lixui.backend;

import com.lixui.graphics.Color;
import com.lixui.graphics.GradientStop;
import com.lixui.graphics.Paint;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.MeshCommand;
import com.lixui.render.command.RectContourCommand;
import com.lixui.render.command.ShapeCommand;

import java.nio.FloatBuffer;
import java.util.List;
import java.util.Objects;

/**
 * Packs the shared OpenGL and Vulkan gradient parameters into seven four-float vectors.
 */
public final class ShaderPaint {
    /** Number of floats in the portable gradient parameter block. */
    public static final int FLOAT_COUNT = 28;

    private ShaderPaint() {
    }

    /**
     * Returns the gradient that must be shared by commands in a batch.
     *
     * @param command command being batched
     * @return the analytic gradient, or null for texture and vertex-color rendering
     * @throws NullPointerException if the command is null
     */
    public static Paint gradient(DrawCommand command) {
        Objects.requireNonNull(command, "command");
        if (command instanceof MeshCommand mesh) {
            return mesh.gradient();
        }
        if (command instanceof RectContourCommand contour) {
            return contour.paint() instanceof Paint.Solid ? null : contour.paint();
        }
        return command instanceof ShapeCommand shape && !(shape.paint() instanceof Paint.Solid)
                ? shape.paint() : null;
    }

    /**
     * Writes geometry, four colors, stop offsets, and paint type/count at the buffer position.
     * The buffer position advances by {@link #FLOAT_COUNT}.
     *
     * @param paint supported analytic paint, or null for texture and vertex colors
     * @param target buffer with space for the parameter block
     * @throws NullPointerException if the buffer is null
     * @throws IllegalArgumentException if the gradient has more than four stops
     */
    public static void write(Paint paint, FloatBuffer target) {
        if (paint != null && !ShapeCommand.supportsPaint(paint)) {
            throw new IllegalArgumentException("Analytic gradients support at most four stops.");
        }
        write(paint, 0, target);
    }

    static int stopCount(Paint paint) {
        if (paint instanceof Paint.LinearGradient linear) {
            return linear.stops().size();
        }
        return paint instanceof Paint.RadialGradient radial ? radial.stops().size() : 0;
    }

    /**
     * Packs a gradient interval with up to four premultiplied stops.
     * Neighboring intervals share one stop and cover disjoint sets of fragments.
     *
     * @param paint gradient or null for a textured or solid draw
     * @param firstStop first stop of this interval
     * @param target writable parameter buffer
     * @throws IllegalArgumentException if the interval is outside the gradient
     * @throws NullPointerException if the target is null
     */
    public static void write(Paint paint, int firstStop, FloatBuffer target) {
        Objects.requireNonNull(target, "target");
        if (firstStop < 0 || firstStop > Math.max(0, stopCount(paint) - 2)) {
            throw new IllegalArgumentException("Invalid first gradient stop.");
        }
        int start = target.position();
        for (int index = 0; index < FLOAT_COUNT; index++) {
            target.put(0);
        }
        List<GradientStop> stops;
        if (paint instanceof Paint.LinearGradient gradient) {
            target.put(start, gradient.start().x()).put(start + 1, gradient.start().y());
            target.put(start + 2, gradient.end().x()).put(start + 3, gradient.end().y());
            target.put(start + 24, 1);
            stops = gradient.stops();
        } else if (paint instanceof Paint.RadialGradient gradient) {
            target.put(start, gradient.center().x()).put(start + 1, gradient.center().y());
            target.put(start + 2, gradient.radius());
            target.put(start + 24, 2);
            stops = gradient.stops();
        } else {
            return;
        }
        int count = Math.min(4, stops.size() - firstStop);
        target.put(start + 25, count);
        target.put(start + 26, firstStop == 0 ? 0 : 1);
        target.put(start + 27, firstStop + count == stops.size() ? 0 : 1);
        for (int index = 0; index < count; index++) {
            GradientStop stop = stops.get(firstStop + index);
            Color color = stop.color();
            int offset = start + 4 + index * 4;
            target.put(offset, color.r() * color.a()).put(offset + 1, color.g() * color.a());
            target.put(offset + 2, color.b() * color.a()).put(offset + 3, color.a());
            target.put(start + 20 + index, stop.offset());
        }
    }
}
