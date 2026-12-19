package com.lixui.backend;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.render.DrawList;
import com.lixui.render.ImageData;
import com.lixui.render.MeshVertex;
import com.lixui.render.RenderManager;
import com.lixui.render.Texture;
import com.lixui.render.TextureOptions;

import java.util.List;

/** Shared pixel checks for stencil masks in a 64 by 64 logical region. */
public final class MaskScenario {
    private static final Rect SCREEN = new Rect(0, 0, 64, 64);
    private static final Color RED = Color.rgb(255, 0, 0);
    private static final Color GREEN = Color.rgb(0, 255, 0);
    private static final Color BLUE = Color.rgb(0, 0, 255);

    private MaskScenario() {
    }

    /** A pixel assertion supplied by the backend readback fixture. */
    @FunctionalInterface
    public interface Pixel {
        /**
         * Checks the color at a position measured from the top left.
         *
         * @param x horizontal pixel coordinate
         * @param y vertical pixel coordinate
         * @param expected expected opaque color
         * @param tolerance allowed per-channel rounding error in bytes
         */
        void check(int x, int y, Color expected, int tolerance);
    }

    /**
     * Draws a frame where the only mask has no triangles.
     *
     * @param renderer renderer recording the frame
     */
    public static void empty(RenderManager renderer) {
        renderer.rect(SCREEN, Color.BLACK);
        renderer.pushMaskPolygon(List.of(new Point(1, 1), new Point(2, 2), new Point(3, 3)));
        renderer.rect(SCREEN, Color.WHITE);
        renderer.popMask();
    }

    /**
     * Builds a stack using the last available stencil value with overlapping triangles.
     *
     * @return a frame that exercises both the overlap and its restoration
     */
    public static DrawList overlapping() {
        DrawList list = new DrawList(SCREEN);
        list.rect(SCREEN, Color.BLACK);
        MeshVertex a = new MeshVertex(0, 0, Color.WHITE);
        MeshVertex b = new MeshVertex(64, 0, Color.WHITE);
        MeshVertex c = new MeshVertex(0, 64, Color.WHITE);
        MeshVertex d = new MeshVertex(64, 64, Color.WHITE);
        List<MeshVertex> square = List.of(a, b, c, b, d, c);
        for (int i = 0; i < 254; i++) {
            list.pushMask(square);
        }
        list.pushMask(List.of(a, b, c, a, b, d));
        list.rect(SCREEN, RED);
        list.popMask();
        list.rect(new Rect(0, 12, 64, 4), GREEN);
        for (int i = 0; i < 254; i++) {
            list.popMask();
        }
        list.rect(new Rect(0, 20, 64, 4), BLUE);
        return list;
    }

    /**
     * Checks both triangles, their overlap and the parent and unmasked draws.
     *
     * @param pixel backend pixel assertion
     */
    public static void verifyOverlapping(Pixel pixel) {
        pixel.check(32, 8, RED, 1);
        pixel.check(4, 36, RED, 1);
        pixel.check(58, 36, RED, 1);
        pixel.check(32, 48, Color.BLACK, 1);
        pixel.check(32, 14, GREEN, 1);
        pixel.check(32, 22, BLUE, 1);
    }

    /**
     * Combines a rounded panel, ellipse, concave polygon and rotated alpha mask.
     *
     * @param renderer renderer recording the frame
     */
    public static void mixed(RenderManager renderer) {
        Texture texture = renderer.createTexture(new ImageData(4, 1, new byte[]{
                0, 0, 0, 0, 0, 0, 0, 1, -1, -1, -1, 0, -1, -1, -1, -1
        }), TextureOptions.PIXEL_ART);
        renderer.rect(SCREEN, Color.BLACK);
        renderer.pushMaskRoundedRect(new Rect(4, 4, 56, 56), 12);
        renderer.rect(SCREEN, RED);
        renderer.pushMaskEllipse(new Point(32, 32), 24, 22);
        renderer.rect(SCREEN, GREEN);
        renderer.pushMaskPolygon(List.of(new Point(12, 12), new Point(12, 52),
                new Point(32, 52), new Point(32, 32), new Point(52, 32), new Point(52, 12)));
        renderer.rect(SCREEN, BLUE);
        renderer.pushClip(new Rect(0, 0, 40, 64));
        renderer.withTransform(new Transform(0, -1, 56, 1, 0, 8), () ->
                renderer.pushMaskTexture(texture, new Rect(0, 0, 48, 48), new Rect(0.25f, 0, 0.5f, 1)));
        renderer.popClip();
        renderer.rect(SCREEN, Color.WHITE);
        renderer.pushClip(new Rect(50, 0, 14, 64));
        renderer.popMask();
        renderer.popClip();
        renderer.pushMaskRect(new Rect(18, 19, 6, 6));
        renderer.rect(SCREEN, RED);
        renderer.popMask();
        renderer.popMask();
        renderer.pushMaskRect(Rect.EMPTY);
        renderer.pushMaskTexture(texture, SCREEN);
        renderer.rect(SCREEN, Color.BLACK);
        renderer.popMask();
        renderer.popMask();
        renderer.popMask();
        renderer.rect(new Rect(29, 29, 6, 6), RED);
        renderer.popMask();
        renderer.rect(new Rect(0, 0, 3, 3), Color.WHITE);
        renderer.withTransform(new Transform(4096, 0, 48, 0, 4096, 48), () -> {
            float unit = 1f / 4096;
            renderer.pushMaskEllipse(new Point(8 * unit, 8 * unit), 8 * unit, 8 * unit);
            renderer.pushMaskRect(new Rect(0, 0, 8 * unit, 16 * unit));
        });
        renderer.rect(SCREEN, BLUE);
        renderer.popMask();
        renderer.popMask();
    }

    /**
     * Checks each intersection and the content restored after popping child masks.
     *
     * @param pixel backend pixel assertion
     */
    public static void verifyMixed(Pixel pixel) {
        pixel.check(1, 1, Color.WHITE, 1);
        pixel.check(5, 5, Color.BLACK, 1);
        pixel.check(32, 6, RED, 1);
        pixel.check(13, 13, RED, 1);
        pixel.check(42, 42, GREEN, 1);
        pixel.check(20, 42, BLUE, 1);
        pixel.check(44, 24, BLUE, 1);
        pixel.check(31, 20, Color.WHITE, 1);
        pixel.check(20, 21, RED, 1);
        pixel.check(32, 32, RED, 1);
        pixel.check(52, 56, BLUE, 1);
        pixel.check(58, 56, Color.BLACK, 1);
        pixel.check(49, 62, Color.BLACK, 1);
    }

    /**
     * Crosses the eight-bit limit twice and paints after unwinding through multiple boundaries.
     *
     * @param renderer renderer recording the frame
     */
    public static void deep(RenderManager renderer) {
        Texture texture = renderer.createTexture(new ImageData(2, 1, new byte[]{
                -1, -1, -1, -1, 0, 0, 0, 0
        }), TextureOptions.PIXEL_ART);
        renderer.rect(SCREEN, Color.BLACK);
        for (int depth = 1; depth <= 520; depth++) {
            switch (depth) {
                case 1 -> renderer.pushMaskRoundedRect(new Rect(4, 0, 60, 64), 4);
                case 128 -> renderer.withTransform(new Transform(-1, 0, 64, 0, 1, 0), () ->
                        renderer.pushMaskTexture(texture, new Rect(0, 0, 104, 64)));
                case 255 -> renderer.pushMaskPolygon(List.of(new Point(20, 0), new Point(64, 0),
                        new Point(64, 64), new Point(20, 64)));
                case 256 -> {
                    renderer.pushClip(new Rect(28, 0, 36, 64));
                    renderer.pushMaskRoundedRect(SCREEN, 3);
                    renderer.popClip();
                }
                case 512 -> renderer.pushMaskEllipse(new Point(58, 8), 22, 16);
                // Vary the geometry so identical-mask elimination cannot bypass stencil compaction.
                default -> renderer.pushMaskRect(new Rect(0, 0, 64 + depth, 64));
            }
        }
        renderer.rect(new Rect(0, 4, 64, 8), RED);
        for (int depth = 519; depth >= 0; depth--) {
            renderer.popMask();
            switch (depth) {
                case 256 -> renderer.rect(new Rect(0, 12, 64, 8), GREEN);
                case 255 -> renderer.rect(new Rect(0, 20, 64, 8), BLUE);
                case 254 -> renderer.rect(new Rect(0, 28, 64, 8), Color.WHITE);
                case 127 -> {
                    renderer.pushMaskRect(new Rect(0, 0, 48, 64));
                    renderer.rect(new Rect(0, 36, 64, 8), GREEN);
                    renderer.popMask();
                }
                case 0 -> renderer.rect(new Rect(0, 44, 64, 8), RED);
                default -> {
                    continue;
                }
            }
        }
        for (int index = 0; index < 320; index++) {
            renderer.pushMaskRect(new Rect(8 + index % 8, 52, 4, 8));
            renderer.rect(new Rect(0, 52, 64, 8), BLUE);
            renderer.popMask();
        }
    }

    /**
     * Checks the inside and outside of each surviving mask.
     *
     * @param pixel backend pixel assertion
     */
    public static void verifyDeep(Pixel pixel) {
        for (int x : new int[]{2, 6, 10, 14, 18, 22, 26, 30, 34, 38, 50, 62}) {
            pixel.check(x, 8, x >= 36 ? RED : Color.BLACK, 1);
            pixel.check(x, 16, x >= 28 ? GREEN : Color.BLACK, 1);
            pixel.check(x, 24, x >= 20 ? BLUE : Color.BLACK, 1);
            pixel.check(x, 32, x >= 12 ? Color.WHITE : Color.BLACK, 1);
            pixel.check(x, 40, x >= 4 && x < 48 ? GREEN : Color.BLACK, 1);
            pixel.check(x, 48, RED, 1);
            pixel.check(x, 56, x >= 8 && x < 19 ? BLUE : Color.BLACK, 1);
        }
    }
}
