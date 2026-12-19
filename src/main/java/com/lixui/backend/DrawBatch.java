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
import com.lixui.render.command.BlurCommand;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.ImageCommand;
import com.lixui.render.command.MaskBeginCommand;
import com.lixui.render.command.MaskEndCommand;
import com.lixui.render.command.MaskTextureBeginCommand;
import com.lixui.render.command.MaskTextureEndCommand;
import com.lixui.render.command.MeshCommand;
import com.lixui.render.command.RectContourCommand;
import com.lixui.render.command.RoundedRectCommand;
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
 * @param vertexCount number of vertices or packed instances
 * @param clip logical scissor region
 * @param texture sampled image, including the fallback for untextured shapes
 * @param stencilRef stencil value required before the operation
 * @param stencilMask bits used for both comparison and writing
 * @param action stencil operation for this run
 * @param paint gradient parameters, or null for vertex colors
 * @param firstStop first gradient stop sampled in this pass
 * @param instanced true for one packed input record per quad
 * @param blur true to use the blur and shadow shader
 */
public record DrawBatch<T extends Texture>(int firstVertex, int vertexCount, Rect clip, T texture,
                                           int stencilRef, int stencilMask, MaskAction action, Paint paint,
                                           int firstStop, boolean instanced, boolean blur) {
    /**
     * Creates a triangle batch using a separate record per vertex.
     *
     * @param firstVertex first buffer record
     * @param vertexCount count of triangle vertices
     * @param clip scissor rectangle
     * @param texture sampled texture
     * @param stencilRef reference for the stencil test
     * @param stencilMask active stencil bits
     * @param action stencil operation
     * @param paint optional gradient
     * @param firstStop gradient pass offset
     */
    public DrawBatch(int firstVertex, int vertexCount, Rect clip, T texture, int stencilRef,
                     int stencilMask, MaskAction action, Paint paint, int firstStop) {
        this(firstVertex, vertexCount, clip, texture, stencilRef, stencilMask, action, paint, firstStop, false, false);
    }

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
        int roots = 0;
        boolean deep = false;
        for (DrawCommand command : commands) {
            MaskAction action = CommandClassifier.maskAction(command);
            if (action != MaskAction.POP) {
                count += CommandClassifier.vertexCount(command);
            }
            if (action == MaskAction.PUSH) {
                if (depth == 0) {
                    roots++;
                }
                depth++;
                deep |= depth > FULL_STENCIL;
            } else if (action == MaskAction.POP) {
                depth--;
            }
        }
        return Math.toIntExact((count + (deep || roots > 1 ? 6 : 0)) * FLOATS_PER_VERTEX);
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
        collect(commands, viewport, white, resolve, vertices, batches, false);
    }

    /**
     * Collects ordered geometry, optionally packing quad runs and combining stencil restores.
     *
     * @param <T> backend texture type
     * @param commands ordered primitives
     * @param viewport physical and logical target size
     * @param white fallback texture
     * @param resolve texture validation callback
     * @param vertices writable frame buffer
     * @param batches output runs
     * @param optimized true when the backend supports instances and stencil replacement
     */
    public static <T extends Texture> void collect(List<DrawCommand> commands, Viewport viewport, T white,
                                                   Function<Texture, T> resolve, FloatBuffer vertices,
                                                   List<DrawBatch<T>> batches, boolean optimized) {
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
        boolean instanced = false;
        boolean blur = false;
        int first = 0;
        for (int index = 0; index < commands.size(); index++) {
            DrawCommand command = commands.get(index);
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
                    emit(batches, first, end, clip, texture, depth, paint, instanced, blur);
                }
                first = end;
                clip = null;
                instanced = false;
                blur = false;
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
            boolean packed = optimized && canInstance(command)
                    && (instanced || longRun(commands, index, command));
            boolean nextBlur = command instanceof BlurCommand;
            if (blur != nextBlur || instanced != packed || !nextClip.equals(clip) || texture != nextTexture
                    || !Objects.equals(paint, nextPaint) || ShaderPaint.stopCount(paint) > 4) {
                int end = vertices.position() / FLOATS_PER_VERTEX;
                if (end > first) {
                    emit(batches, first, end, clip, texture, depth, paint, instanced, blur);
                }
                first = end;
                clip = nextClip;
                texture = nextTexture;
                paint = nextPaint;
                instanced = packed;
                blur = nextBlur;
            }
            if (instanced) {
                instance(command, viewport, sink);
            } else {
                append(command, viewport, sink);
            }
        }
        int end = vertices.position() / FLOATS_PER_VERTEX;
        if (end > first) {
            emit(batches, first, end, clip, texture, depth, paint, instanced, blur);
        }
        if (deep) {
            Rect screen = new Rect(0, 0, viewport.logicalWidth(), viewport.logicalHeight());
            QuadGeometry.append(screen, 0, Color.WHITE, FULL_UV, Transform.IDENTITY, false, viewport, sink);
            new DeepMaskStack<>(screen, white, end).remap(batches);
        } else if (optimized) {
            combineRestores(batches);
            if (combineSiblings(batches, white, end)) {
                Rect screen = new Rect(0, 0, viewport.logicalWidth(), viewport.logicalHeight());
                QuadGeometry.append(screen, 0, Color.WHITE, FULL_UV, Transform.IDENTITY, false, viewport, sink);
            }
        }
    }

    // Consecutive independent masks can use distinct stencil ranges. Only the last one needs
    // to clear the union, even if the masks overlap or a texture has transparent holes.
    private static <T extends Texture> boolean combineSiblings(List<DrawBatch<T>> batches, T white, int quad) {
        int write = 0;
        boolean clear = false;
        for (int i = 0; i < batches.size(); ) {
            int limit = siblingEnd(batches, i, FULL_STENCIL);
            if (limit == i || siblingEnd(batches, limit, FULL_STENCIL - batches.get(limit - 2).stencilRef) == limit) {
                batches.set(write++, batches.get(i++));
                continue;
            }
            int base = 0;
            Rect union = batches.get(i).clip;
            do {
                DrawBatch<T> root = batches.get(i);
                Rect area = root.clip;
                float x = Math.min(union.x(), area.x());
                float y = Math.min(union.y(), area.y());
                union = new Rect(x, y, Math.max(union.right(), area.right()) - x,
                        Math.max(union.bottom(), area.bottom()) - y);
                int depth = batches.get(limit - 2).stencilRef;
                for (int j = i; j < limit - 1; j++) {
                    DrawBatch<T> b = batches.get(j);
                    boolean replace = base > 0 && j == i;
                    batches.set(write++, base == 0 ? b : new DrawBatch<>(b.firstVertex, b.vertexCount, b.clip,
                            b.texture, base + (replace ? 1 : b.stencilRef), FULL_STENCIL,
                            replace ? MaskAction.REPLACE : b.action, b.paint, b.firstStop, b.instanced, b.blur));
                }
                base += depth;
                i = limit;
                limit = siblingEnd(batches, i, FULL_STENCIL - base);
            }
            while (limit > i);
            batches.set(write++, new DrawBatch<>(quad, 6, union, white, 0, FULL_STENCIL, MaskAction.RESTORE, null, 0));
            clear = true;
        }
        if (write < batches.size()) {
            batches.subList(write, batches.size()).clear();
        }
        return clear;
    }

    private static <T extends Texture> int siblingEnd(List<DrawBatch<T>> batches, int start, int remaining) {
        if (start >= batches.size() || batches.get(start).action != MaskAction.PUSH
                || batches.get(start).stencilRef != 0) {
            return start;
        }
        int i = start;
        while (i < batches.size() && batches.get(i).action == MaskAction.PUSH) {
            i++;
        }
        int depth = i - start;
        if (depth > remaining || i == batches.size() || batches.get(i).action != MaskAction.DRAW) {
            return start;
        }
        while (i < batches.size() && batches.get(i).action == MaskAction.DRAW) {
            i++;
        }
        if (i < batches.size()) {
            DrawBatch<T> end = batches.get(i);
            if (end.action == MaskAction.RESTORE && end.stencilRef == 0
                    || end.action == MaskAction.POP && end.stencilRef == 1) {
                return i + 1;
            }
        }
        return start;
    }

    private static <T extends Texture> void combineRestores(List<DrawBatch<T>> batches) {
        int write = 0;
        for (int i = 0; i < batches.size(); i++) {
            DrawBatch<T> batch = batches.get(i);
            if (batch.action == MaskAction.POP && i + 1 < batches.size()
                    && batches.get(i + 1).action == MaskAction.POP) {
                // Every deeper sample lies inside the outermost popped mask. Replace only
                // values above the surviving parent, preserving untouched lower stencil levels.
                do {
                    batch = batches.get(++i);
                }
                while (i + 1 < batches.size() && batches.get(i + 1).action == MaskAction.POP);
                batch = new DrawBatch<>(batch.firstVertex, batch.vertexCount, batch.clip, batch.texture,
                        batch.stencilRef - 1, FULL_STENCIL, MaskAction.RESTORE, null, 0);
            }
            if (write != i) {
                batches.set(write, batch);
            }
            write++;
        }
        if (write < batches.size()) {
            batches.subList(write, batches.size()).clear();
        }
    }

    private static boolean canInstance(DrawCommand command) {
        if (command instanceof RoundedRectCommand) {
            return true;
        }
        Transform pose;
        if (command instanceof TextCommand text) {
            if (text.msdf()) {
                return false;
            }
            pose = text.transform();
        } else if (command instanceof ImageCommand image && image.radius() == 0) {
            pose = image.transform();
        } else {
            return false;
        }
        return pose.m00() == 1 && pose.m11() == 1 && pose.m10() == 0 && pose.m01() == 0;
    }

    private static boolean longRun(List<DrawCommand> commands, int index, DrawCommand first) {
        if (first instanceof TextCommand text && text.glyphs().size() >= 4) {
            return true;
        }
        for (int i = 1; i < 4; i++) {
            if (index + i >= commands.size()) {
                return false;
            }
            DrawCommand next = commands.get(index + i);
            if (next.getClass() != first.getClass() || !canInstance(next) || !next.clip().equals(first.clip())) {
                return false;
            }
        }
        return true;
    }

    private static void instance(DrawCommand command, Viewport viewport, QuadGeometry.VertexSink sink) {
        if (command instanceof TextCommand text) {
            for (int i = 0; i < text.glyphs().size(); i++) {
                var glyph = text.glyphs().get(i);
                textureInstance(glyph.bounds(), glyph.uv(), text.transform(), text.colors().get(i), sink);
            }
        } else if (command instanceof ImageCommand image) {
            textureInstance(image.bounds(), image.uv(), image.transform(), image.color(), sink);
        } else {
            Rect rect = command.bounds();
            Color color = command.color();
            float w = rect.width() / 2;
            float h = rect.height() / 2;
            // Radius -1 already denotes ellipses; -2 selects textures, -3 and below solid shapes.
            sink.vertex(rect.x() + w, rect.y() + h, w + 1 / viewport.scaleX(), h + 1 / viewport.scaleY(),
                    w, h, -3 - command.radius(), color.r(), color.g(), color.b(), color.a(), 0, 0);
        }
    }

    private static void textureInstance(Rect rect, Rect uv, Transform pose, Color tint, QuadGeometry.VertexSink sink) {
        sink.vertex(rect.x() + pose.m02(), rect.y() + pose.m12(), rect.width(), rect.height(),
                uv.width(), uv.height(), -2, tint.r(), tint.g(), tint.b(), tint.a(), uv.x(), uv.y());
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
            if (command instanceof MaskBeginCommand mesh && previous instanceof MaskTextureBeginCommand image
                    && mesh.clip().equals(image.clip()) && coversTexture(mesh.vertices(), image)) {
                return true;
            }
        }
        return false;
    }

    private static boolean coversTexture(List<MeshVertex> mesh, MaskTextureBeginCommand image) {
        if (mesh.size() != 6) {
            return false;
        }
        if (mesh instanceof TransformedMask mask) {
            if (!mask.transform().equals(image.transform())) {
                return false;
            }
            mesh = mask.local();
        } else if (!image.transform().isIdentity()) {
            return false;
        }
        Rect bounds = image.bounds();
        for (int i = 0; i < 6; i++) {
            MeshVertex vertex = mesh.get(i);
            float x = i == 0 || i == 3 || i == 5 ? bounds.x() : bounds.right();
            float y = i == 0 || i == 1 || i == 3 ? bounds.y() : bounds.bottom();
            if (vertex.x() != x || vertex.y() != y || vertex.color().a() != 1) {
                return false;
            }
        }
        return true;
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
                                                  Rect clip, T texture, int reference, Paint paint,
                                                  boolean instanced, boolean blur) {
        int count = ShaderPaint.compact(paint) ? 0 : ShaderPaint.stopCount(paint);
        int offset = 0;
        do {
            batches.add(new DrawBatch<>(first, end - first, clip, texture, reference,
                    FULL_STENCIL, MaskAction.DRAW, paint, offset, instanced, blur));
            offset += 3;
        }
        while (offset < count - 1);
    }

    private static void append(DrawCommand command, Viewport viewport, QuadGeometry.VertexSink sink) {
        switch (command) {
            case BlurCommand blur -> appendBlur(blur, viewport, sink);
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
                    QuadGeometry.append(glyph.bounds(), text.msdf() ? -1.5f : 0, text.colors().get(i), glyph.uv(),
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
                if (!CommandClassifier.hollow(contour) || !appendBorder(contour, viewport, writer)) {
                    QuadGeometry.append(contour.bounds(), contour.radius(), contour.color(), contour.bounds(),
                            contour.transform(), true, viewport, writer);
                }
            }
            default -> QuadGeometry.append(command.bounds(), command.radius(), command.color(), FULL_UV,
                    Transform.IDENTITY, true, viewport, sink);
        }
    }

    private static void appendBlur(BlurCommand blur, Viewport viewport, QuadGeometry.VertexSink sink) {
        Rect bounds = blur.bounds();
        float sigma = blur.sigma();
        // Shadows use negative half-width and store sigma in U. Images use the unused red channel.
        if (blur.texture() == null) {
            float pad = 3 * sigma;
            Rect outer = new Rect(bounds.x() - pad, bounds.y() - pad,
                    bounds.width() + 2 * pad, bounds.height() + 2 * pad);
            QuadGeometry.append(outer, blur.radius(), blur.color(), FULL_UV, blur.transform(), false, viewport,
                    (x, y, lx, ly, hw, hh, radius, r, g, b, a, u, v) ->
                            sink.vertex(x, y, lx, ly, -bounds.width() / 2, bounds.height() / 2,
                                    radius, r, g, b, a, sigma, 0));
        } else {
            QuadGeometry.append(bounds, blur.radius(), blur.color(), FULL_UV, blur.transform(), true, viewport,
                    (x, y, lx, ly, hw, hh, radius, r, g, b, a, u, v) ->
                            sink.vertex(x, y, lx, ly, hw, hh, radius, sigma, g, b, a,
                                    blur.background() ? x / viewport.logicalWidth() : u,
                                    blur.background() ? y / viewport.logicalHeight() : v));
        }
    }

    private static boolean appendBorder(RectContourCommand contour, Viewport viewport, QuadGeometry.VertexSink sink) {
        Rect rect = contour.bounds();
        float px = 1 / viewport.scaleX();
        float py = 1 / viewport.scaleY();
        float inset = Math.max(contour.radius(), contour.width()) + 2 * Math.max(px, py);
        if (4 * inset > Math.min(rect.width(), rect.height())) {
            return false;
        }
        float x0 = rect.x() - px;
        float x1 = rect.x() + inset;
        float x2 = rect.right() - inset;
        float x3 = rect.right() + px;
        float y0 = rect.y() - py;
        float y1 = rect.y() + inset;
        float y2 = rect.bottom() - inset;
        float y3 = rect.bottom() + py;
        // The hole is entirely inside the transparent interior, even at rounded corners.
        strip(contour, x0, y0, x3, y1, sink);
        strip(contour, x0, y1, x1, y2, sink);
        strip(contour, x2, y1, x3, y2, sink);
        strip(contour, x0, y2, x3, y3, sink);
        return true;
    }

    private static void strip(RectContourCommand contour, float left, float top, float right, float bottom,
                              QuadGeometry.VertexSink sink) {
        corner(contour, left, top, sink);
        corner(contour, right, top, sink);
        corner(contour, right, bottom, sink);
        corner(contour, left, top, sink);
        corner(contour, right, bottom, sink);
        corner(contour, left, bottom, sink);
    }

    private static void corner(RectContourCommand contour, float x, float y, QuadGeometry.VertexSink sink) {
        Rect rect = contour.bounds();
        float hw = rect.width() / 2;
        float hh = rect.height() / 2;
        Color c = contour.color();
        sink.vertex(x + contour.transform().m02(), y + contour.transform().m12(),
                x - rect.x() - hw, y - rect.y() - hh, hw, hh, contour.radius(), c.r(), c.g(), c.b(), c.a(), x, y);
    }

    private static void mesh(List<MeshVertex> vertices, Transform transform, QuadGeometry.VertexSink sink) {
        for (int index = 0; index < vertices.size(); index++) {
            MeshVertex vertex = vertices.get(index);
            Color color = vertex.color();
            float x = vertex.x();
            float y = vertex.y();
            sink.vertex((float) ((double) transform.m00() * x + (double) transform.m01() * y + transform.m02()),
                    (float) ((double) transform.m10() * x + (double) transform.m11() * y + transform.m12()),
                    0, 0, MESH_HALF_SIZE, MESH_HALF_SIZE, 0,
                    color.r(), color.g(), color.b(), color.a(), x, y);
        }
    }
}
