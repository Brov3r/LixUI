package com.lixui.render.command;

import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Paint;
import com.lixui.render.MeshVertex;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A triangle mesh primitive with a color per vertex.
 * The vertex list contains complete triangles, so its size is a non-zero multiple of three.
 */
public final class MeshCommand implements DrawCommand {
    private final List<MeshVertex> vertices;
    private final Rect bounds;
    private final Rect clip;
    private final Paint gradient;
    private final Transform transform;

    /**
     * Creates a mesh command and defensively copies the vertex list.
     *
     * @param vertices triangle vertices in submission order
     * @param bounds axis-aligned bounds of the mesh
     * @param clip clipping rectangle that applies to this command
     * @throws NullPointerException if any argument or vertex is null
     * @throws IllegalArgumentException if the vertex count is not a non-zero multiple of three
     */
    public MeshCommand(List<MeshVertex> vertices, Rect bounds, Rect clip) {
        this(List.copyOf(vertices), bounds, clip, null, Transform.IDENTITY);
    }

    /**
     * Creates a mesh command that takes ownership of the vertex list without copying it.
     * The caller must not modify the list after this call; the renderer reuses its own per-frame
     * buffers through this factory.
     *
     * @param vertices triangle vertices in submission order, owned by the command
     * @param bounds axis-aligned bounds of the mesh
     * @param clip clipping rectangle that applies to this command
     * @return a command that wraps the supplied list
     * @throws NullPointerException if any argument or vertex is null
     * @throws IllegalArgumentException if the vertex count is not a non-zero multiple of three
     */
    public static MeshCommand owned(List<MeshVertex> vertices, Rect bounds, Rect clip) {
        return new MeshCommand(vertices, bounds, clip, null, Transform.IDENTITY);
    }

    /**
     * Takes ownership of local geometry for per-fragment gradient evaluation.
     *
     * @param vertices immutable triangle data in local coordinates
     * @param bounds local geometry bounds
     * @param clip viewport clipping rectangle
     * @param gradient gradient sampled before transformation, or null for vertex colors
     * @param transform mapping from local to viewport coordinates
     * @throws IllegalArgumentException for incomplete triangles or a solid gradient argument
     * @throws NullPointerException if a required argument is null
     */
    public MeshCommand(List<MeshVertex> vertices, Rect bounds, Rect clip, Paint gradient, Transform transform) {
        this.vertices = Collections.unmodifiableList(vertices);
        this.bounds = Objects.requireNonNull(bounds, "bounds");
        this.clip = Objects.requireNonNull(clip, "clip");
        this.gradient = gradient;
        this.transform = Objects.requireNonNull(transform, "transform");
        if (gradient instanceof Paint.Solid) {
            throw new IllegalArgumentException("Expected a gradient.");
        }
        if (this.vertices.isEmpty() || this.vertices.size() % 3 != 0) {
            throw new IllegalArgumentException("Mesh vertices must contain complete triangles.");
        }
    }

    /**
     * Returns the local gradient applied to the mesh.
     *
     * @return gradient paint, or null when vertex colors supply the fill
     */
    public Paint gradient() {
        return gradient;
    }

    /**
     * Returns the mapping applied after sampling the paint.
     *
     * @return local-to-viewport transformation
     */
    public Transform transform() {
        return transform;
    }

    /**
     * Returns the vertices in submission order.
     *
     * @return an unmodifiable vertex list
     */
    public List<MeshVertex> vertices() {
        return vertices;
    }

    /**
     * Returns the axis-aligned bounds of the mesh.
     *
     * @return the mesh bounds
     */
    @Override
    public Rect bounds() {
        return bounds;
    }

    /**
     * Returns the clipping rectangle captured when the command was submitted.
     *
     * @return the active clipping rectangle
     */
    @Override
    public Rect clip() {
        return clip;
    }
}
