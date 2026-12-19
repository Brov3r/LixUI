package com.lixui.backend;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.Paint;
import com.lixui.render.MeshVertex;
import com.lixui.render.Texture;
import com.lixui.render.Viewport;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.ImageCommand;
import com.lixui.render.command.MaskBeginCommand;
import com.lixui.render.command.MaskEndCommand;
import com.lixui.render.command.MaskTextureBeginCommand;
import com.lixui.render.command.MaskTextureEndCommand;
import com.lixui.render.command.MeshCommand;
import com.lixui.render.command.ShapeCommand;
import com.lixui.render.command.TextCommand;

import java.nio.FloatBuffer;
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
            count += CommandClassifier.vertexCount(command);
            MaskAction action = CommandClassifier.maskAction(command);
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
        MaskAction action = MaskAction.DRAW;
        int reference = 0;
        int depth = 0;
        int hidden = 0;
        boolean deep = false;
        int first = 0;
        for (DrawCommand command : commands) {
            MaskAction nextAction = CommandClassifier.maskAction(command);
            if (nextAction == MaskAction.PUSH
                    && (hidden > 0 || command.bounds().isEmpty() || command.clip().isEmpty())) {
                hidden++;
                continue;
            }
            if (hidden > 0) {
                if (nextAction == MaskAction.POP) {
                    hidden--;
                }
                continue;
            }
            T nextTexture = resolve.apply(CommandClassifier.textureOf(command, white));
            Paint nextPaint = ShaderPaint.gradient(command);
            if (!command.clip().equals(clip) || texture != nextTexture || depth != reference
                    || nextAction != action || !Objects.equals(paint, nextPaint) || ShaderPaint.stopCount(paint) > 4) {
                int end = vertices.position() / FLOATS_PER_VERTEX;
                if (end > first) {
                    emit(batches, first, end, clip, texture, reference, action, paint);
                }
                first = end;
                clip = command.clip();
                texture = nextTexture;
                paint = nextPaint;
                reference = depth;
                action = nextAction;
            }
            append(command, viewport, sink);
            if (action == MaskAction.PUSH) {
                depth++;
                deep |= depth > FULL_STENCIL;
            } else if (action == MaskAction.POP) {
                depth--;
            }
        }
        int end = vertices.position() / FLOATS_PER_VERTEX;
        if (end > first) {
            emit(batches, first, end, clip, texture, reference, action, paint);
        }
        if (deep) {
            Rect screen = new Rect(0, 0, viewport.logicalWidth(), viewport.logicalHeight());
            QuadGeometry.append(screen, 0, Color.WHITE, FULL_UV, Transform.IDENTITY, false, viewport, sink);
            new DeepMaskStack<>(screen, white, end).remap(batches);
        }
    }

    private static <T extends Texture> void emit(List<DrawBatch<T>> batches, int first, int end,
                                                  Rect clip, T texture, int reference, MaskAction action, Paint paint) {
        int count = ShaderPaint.stopCount(paint);
        int offset = 0;
        do {
            batches.add(new DrawBatch<>(first, end - first, clip, texture, reference,
                    FULL_STENCIL, action, paint, offset));
            offset += 3;
        }
        while (offset < count - 1);
    }

    private static void append(DrawCommand command, Viewport viewport, QuadGeometry.VertexSink sink) {
        switch (command) {
            case MaskBeginCommand mask -> mesh(mask.vertices(), Transform.IDENTITY, sink);
            case MaskEndCommand mask -> mesh(mask.vertices(), Transform.IDENTITY, sink);
            case MeshCommand mesh -> mesh(mesh.vertices(), mesh.transform(), sink);
            case MaskTextureBeginCommand mask -> QuadGeometry.append(mask.bounds(), 0, Color.WHITE,
                    mask.uv(), mask.transform(), false, viewport, sink);
            case MaskTextureEndCommand mask -> QuadGeometry.append(mask.bounds(), 0, Color.WHITE,
                    mask.uv(), mask.transform(), false, viewport, sink);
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
