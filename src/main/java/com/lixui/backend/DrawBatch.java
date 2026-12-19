package com.lixui.backend;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.Paint;
import com.lixui.render.MeshVertex;
import com.lixui.render.TransformedMask;
import com.lixui.render.Texture;
import com.lixui.render.Viewport;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.ImageCommand;
import com.lixui.render.command.MaskBeginCommand;
import com.lixui.render.command.MaskEndCommand;
import com.lixui.render.command.MaskTextureBeginCommand;
import com.lixui.render.command.MaskTextureEndCommand;
import com.lixui.render.command.MeshCommand;
import com.lixui.render.command.RectContourCommand;
import com.lixui.render.command.ShapeCommand;
import com.lixui.render.command.TextCommand;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * A contiguous run of vertices that share the same drawing state.
 *
 * @param <T> backend texture type
 * @param firstVertex zero-based offset into the frame geometry
 * @param vertexCount number of triangle vertices
 * @param clip logical scissor region
 * @param texture sampled image, including the fallback for untextured shapes
 * @param stencilRef stencil value required before the operation
 * @param stencilMask bits used for both comparison and writing
 * @param action stencil operation for this run
 * @param paint gradient parameters, or null for vertex colors
 * @param firstStop first gradient stop sampled in this pass
 */
public record DrawBatch<T extends Texture>(int firstVertex, int vertexCount, Rect clip, T texture,
                                           int stencilRef, int stencilMask, MaskAction action, Paint paint,
                                           int firstStop) {
    /** Number of interleaved floats consumed by the vertex shaders. */
    public static final int FLOATS_PER_VERTEX = 13;
    static final int FULL_STENCIL = 0xFF;
    private static final Rect FULL_UV = new Rect(0, 0, 1, 1);
    private static final float MESH_HALF_SIZE = 1_000_000f;

    /**
     * Computes the storage required for a frame.
     *
     * @param commands ordered drawing commands
     * @return required float count
     * @throws ArithmeticException if the geometry exceeds the addressable buffer size
     */
    public static int requiredFloats(List<DrawCommand> commands) {
        long count = 0;
        int depth = 0;
        boolean deep = false;
        for (DrawCommand command : commands) {
            MaskAction action = CommandClassifier.maskAction(command);
            if (action != MaskAction.POP) {
                count += CommandClassifier.vertexCount(command);
            }
            if (action == MaskAction.PUSH) {
                depth++;
                deep |= depth > FULL_STENCIL;
            } else if (action == MaskAction.POP) {
                depth--;
            }
        }
        return Math.toIntExact((count + (deep ? 6 : 0)) * FLOATS_PER_VERTEX);
    }

    /**
     * Replaces the frame geometry and batches in submission order.
     *
     * @param <T> backend texture type
     * @param commands ordered drawing commands
     * @param viewport target dimensions for edge feathering
     * @param white fallback texture for solid geometry
     * @param resolve validates and resolves backend texture handles
     * @param vertices writable storage sized by {@link #requiredFloats(List)}
     * @param batches destination for merged runs
     */
    public static <T extends Texture> void collect(List<DrawCommand> commands, Viewport viewport, T white,
                                                   Function<Texture, T> resolve, FloatBuffer vertices,
                                                   List<DrawBatch<T>> batches) {
        batches.clear();
        vertices.clear();
        QuadGeometry.VertexSink sink = (x, y, lx, ly, hw, hh, radius, r, g, b, a, u, v) ->
                vertices.put(x).put(y).put(lx).put(ly).put(hw).put(hh).put(radius)
                        .put(r).put(g).put(b).put(a).put(u).put(v);
        Rect clip = null;
        T texture = null;
        Paint paint = null;
        List<DrawBatch<T>> masks = new ArrayList<>();
        List<DrawCommand> scopes = new ArrayList<>();
        List<Integer> redundant = new ArrayList<>();
        int depth = 0;
        int hidden = 0;
        boolean deep = false;
        int first = 0;
        for (DrawCommand command : commands) {
            MaskAction nextAction = CommandClassifier.maskAction(command);
            if (hidden > 0) {
                if (nextAction == MaskAction.PUSH) {
                    hidden++;
                } else if (nextAction == MaskAction.POP) {
                    hidden--;
                }
                continue;
            }
            if (nextAction != MaskAction.DRAW) {
                int end = vertices.position() / FLOATS_PER_VERTEX;
                if (end > first) {
                    emit(batches, first, end, clip, texture, depth, paint);
                }
                first = end;
                clip = null;
                if (nextAction == MaskAction.POP) {
                    if (!redundant.isEmpty() && redundant.getLast() == depth) {
                        redundant.removeLast();
                    } else {
                        scopes.removeLast();
                        DrawBatch<T> mask = masks.removeLast();
                        // A pop must cover the exact samples written by its push.
                        batches.add(new DrawBatch<>(mask.firstVertex(), mask.vertexCount(), mask.clip(),
                                mask.texture(), depth--, FULL_STENCIL, MaskAction.POP, null, 0));
                    }
                    continue;
                }
                if (command.bounds().isEmpty() || command.clip().isEmpty()) {
                    hidden = 1;
                    continue;
                }
                T maskTexture = resolve.apply(CommandClassifier.textureOf(command, white));
                if (alreadyMasked(command, scopes)) {
                    redundant.add(depth);
                    continue;
                }
                Rect area = maskArea(command, viewport);
                if (!masks.isEmpty()) {
                    area = area.intersect(masks.getLast().clip());
                }
                if (area.isEmpty()) {
                    hidden = 1;
                    continue;
                }
                append(command, viewport, sink);
                first = vertices.position() / FLOATS_PER_VERTEX;
                DrawBatch<T> mask = new DrawBatch<>(end, first - end, area, maskTexture,
                        depth++, FULL_STENCIL, MaskAction.PUSH, null, 0);
                deep |= depth > FULL_STENCIL;
                scopes.add(command);
                masks.add(mask);
                batches.add(mask);
                continue;
            }
            T nextTexture = resolve.apply(CommandClassifier.textureOf(command, white));
            Paint nextPaint = ShaderPaint.gradient(command);
            Rect nextClip = masks.isEmpty() ? command.clip() : masks.getLast().clip().intersect(command.clip());
            if (!nextClip.equals(clip) || texture != nextTexture
                    || !Objects.equals(paint, nextPaint) || ShaderPaint.stopCount(paint) > 4) {
                int end = vertices.position() / FLOATS_PER_VERTEX;
                if (end > first) {
                    emit(batches, first, end, clip, texture, depth, paint);
                }
                first = end;
                clip = nextClip;
                texture = nextTexture;
                paint = nextPaint;
            }
            append(command, viewport, sink);
        }
        int end = vertices.position() / FLOATS_PER_VERTEX;
        if (end > first) {
            emit(batches, first, end, clip, texture, depth, paint);
        }
        if (deep) {
            Rect screen = new Rect(0, 0, viewport.logicalWidth(), viewport.logicalHeight());
            QuadGeometry.append(screen, 0, Color.WHITE, FULL_UV, Transform.IDENTITY, false, viewport, sink);
            new DeepMaskStack<>(screen, white, end).remap(batches);
        }
    }

    private static boolean alreadyMasked(DrawCommand command, List<DrawCommand> scopes) {
        // Bound the search even for thousands of distinct ancestors.
        int limit = Math.max(0, scopes.size() - 8);
        for (int i = scopes.size() - 1; i >= limit; i--) {
            DrawCommand previous = scopes.get(i);
            if (command instanceof MaskBeginCommand a && previous instanceof MaskBeginCommand b
                    && a.vertices() == b.vertices() && a.clip().equals(b.clip())) {
                return true;
            }
            if (command instanceof MaskTextureBeginCommand a && previous instanceof MaskTextureBeginCommand b
                    && a.texture() == b.texture() && a.equals(b)) {
                return true;
            }
        }
        return false;
    }

    private static Rect maskArea(DrawCommand command, Viewport viewport) {
        Rect bounds = command.bounds();
        float left = bounds.x();
        float right = bounds.right();
        float top = bounds.y();
        float bottom = bounds.bottom();
        if (command instanceof MaskTextureBeginCommand mask && !mask.transform().isIdentity()) {
            Transform transform = mask.transform();
            Point a = transform.apply(left, top);
            Point b = transform.apply(right, top);
            Point c = transform.apply(right, bottom);
            Point d = transform.apply(left, bottom);
            left = Math.min(Math.min(a.x(), b.x()), Math.min(c.x(), d.x()));
            right = Math.max(Math.max(a.x(), b.x()), Math.max(c.x(), d.x()));
            top = Math.min(Math.min(a.y(), b.y()), Math.min(c.y(), d.y()));
            bottom = Math.max(Math.max(a.y(), b.y()), Math.max(c.y(), d.y()));
        }
        // Preserve the outer pixel of a fractional clip, including MSAA samples.
        float dx = 1 / viewport.scaleX();
        float dy = 1 / viewport.scaleY();
        Rect clip = command.clip();
        left = Math.max(left - dx, (float) Math.floor(clip.x() * viewport.scaleX()) / viewport.scaleX());
        top = Math.max(top - dy, (float) Math.floor(clip.y() * viewport.scaleY()) / viewport.scaleY());
        right = Math.min(right + dx, (float) Math.ceil(clip.right() * viewport.scaleX()) / viewport.scaleX());
        bottom = Math.min(bottom + dy, (float) Math.ceil(clip.bottom() * viewport.scaleY()) / viewport.scaleY());
        return right <= left || bottom <= top ? Rect.EMPTY : new Rect(left, top, right - left, bottom - top);
    }

    private static <T extends Texture> void emit(List<DrawBatch<T>> batches, int first, int end,
                                                  Rect clip, T texture, int reference, Paint paint) {
        int count = ShaderPaint.stopCount(paint);
        int offset = 0;
        do {
            batches.add(new DrawBatch<>(first, end - first, clip, texture, reference,
                    FULL_STENCIL, MaskAction.DRAW, paint, offset));
            offset += 3;
        }
        while (offset < count - 1);
    }

    private static void append(DrawCommand command, Viewport viewport, QuadGeometry.VertexSink sink) {
        switch (command) {
            case MaskBeginCommand mask -> {
                if (mask.vertices() instanceof TransformedMask positioned) {
                    mesh(positioned.local(), positioned.transform(), sink);
                } else {
                    mesh(mask.vertices(), Transform.IDENTITY, sink);
                }
            }
            case MaskEndCommand ignored -> throw new IllegalStateException("Mask pop reuses its push.");
            case MeshCommand mesh -> mesh(mesh.vertices(), mesh.transform(), sink);
            case MaskTextureBeginCommand mask -> QuadGeometry.append(mask.bounds(), 0, Color.WHITE,
                    mask.uv(), mask.transform(), false, viewport, sink);
            case MaskTextureEndCommand ignored -> throw new IllegalStateException("Mask pop reuses its push.");
            case TextCommand text -> {
                for (int i = 0; i < text.glyphs().size(); i++) {
                    var glyph = text.glyphs().get(i);
                    QuadGeometry.append(glyph.bounds(), 0, text.colors().get(i), glyph.uv(),
                            text.transform(), false, viewport, sink);
                }
            }
            case ImageCommand image -> QuadGeometry.append(image.bounds(), image.radius(), image.color(),
                    image.uv(), image.transform(), image.radius() > 0, viewport, sink);
            case ShapeCommand shape -> QuadGeometry.append(shape.bounds(), shape.ellipse() ? -1 : shape.radius(),
                    shape.color(), shape.bounds(), shape.transform(), true, viewport, sink);
            case RectContourCommand contour -> {
                boolean solid = contour.paint() instanceof Paint.Solid;
                float width = contour.width();
                // Negative half-width marks a stroke. Store its inset in the unused UV or color
                // channel so contours can share the existing vertex layout and gradient batches.
                QuadGeometry.VertexSink writer = width == 0 ? sink : (x, y, lx, ly, hw, hh, radius, r, g, b, a, u, v) ->
                        sink.vertex(x, y, lx, ly, -hw, hh, radius, solid ? r : width, g, b, a, solid ? width : u, v);
                QuadGeometry.append(contour.bounds(), contour.radius(), contour.color(), contour.bounds(),
                        contour.transform(), true, viewport, writer);
            }
            default -> QuadGeometry.append(command.bounds(), command.radius(), command.color(), FULL_UV,
                    Transform.IDENTITY, true, viewport, sink);
        }
    }

    private static void mesh(List<MeshVertex> vertices, Transform transform, QuadGeometry.VertexSink sink) {
        for (MeshVertex vertex : vertices) {
            Color color = vertex.color();
            float x = vertex.x();
            float y = vertex.y();
            Point point = transform.isIdentity() ? null : transform.apply(x, y);
            sink.vertex(point == null ? x : point.x(), point == null ? y : point.y(),
                    0, 0, MESH_HALF_SIZE, MESH_HALF_SIZE, 0,
                    color.r(), color.g(), color.b(), color.a(), x, y);
        }
    }
}
