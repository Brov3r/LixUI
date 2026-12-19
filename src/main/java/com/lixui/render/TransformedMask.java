package com.lixui.render;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;

import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;

/** Immutable viewport vertices backed by a shared local stencil mesh and its transform. */
public final class TransformedMask extends AbstractList<MeshVertex> implements RandomAccess {
    private final List<MeshVertex> local;
    private final Transform transform;
    private final Rect bounds;

    TransformedMask(List<MeshVertex> vertices, Transform transform) {
        this.local = List.copyOf(vertices);
        this.transform = transform;
        float left = Float.POSITIVE_INFINITY;
        float top = Float.POSITIVE_INFINITY;
        float right = Float.NEGATIVE_INFINITY;
        float bottom = Float.NEGATIVE_INFINITY;
        for (MeshVertex vertex : local) {
            Point point = transform.apply(vertex.x(), vertex.y());
            left = Math.min(left, point.x());
            top = Math.min(top, point.y());
            right = Math.max(right, point.x());
            bottom = Math.max(bottom, point.y());
        }
        bounds = local.isEmpty() ? Rect.EMPTY : new Rect(left, top, right - left, bottom - top);
    }

    Rect bounds() {
        return bounds;
    }

    /**
     * Returns the shared mesh before positioning.
     *
     * @return immutable local triangle vertices
     */
    public List<MeshVertex> local() {
        return local;
    }

    /**
     * Maps local vertices into viewport coordinates.
     *
     * @return transform captured when the mask was pushed
     */
    public Transform transform() {
        return transform;
    }

    /**
     * Returns a vertex in viewport coordinates.
     *
     * @param index vertex index in submission order
     * @return positioned vertex with its original color
     * @throws IndexOutOfBoundsException if the index is outside the mesh
     */
    @Override
    public MeshVertex get(int index) {
        MeshVertex vertex = local.get(index);
        Point point = transform.apply(vertex.x(), vertex.y());
        return new MeshVertex(point.x(), point.y(), vertex.color());
    }

    /**
     * Returns the size of the positioned mesh.
     *
     * @return number of triangle vertices
     */
    @Override
    public int size() {
        return local.size();
    }
}
