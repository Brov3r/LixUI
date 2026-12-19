package com.lixui.backend;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.GradientStop;
import com.lixui.graphics.Paint;
import com.lixui.render.RenderManager;

import java.util.List;

/** Compares multi-pass and mesh gradients against CPU samples on opaque black. */
public final class GradientScenario {
    private static final Color RED = Color.rgb(255, 0, 0);
    private static final Color BLUE = Color.rgb(0, 0, 255);
    private static final Paint LINEAR = Paint.linear(new Point(0, 0), new Point(64, 0),
            new GradientStop(0, BLUE), new GradientStop(0, RED),
            new GradientStop(0.25f, Color.TRANSPARENT), new GradientStop(0.5f, RED),
            new GradientStop(0.5f, BLUE), new GradientStop(0.51f, Color.WHITE),
            new GradientStop(0.75f, BLUE), new GradientStop(1, RED));
    private static final Paint RADIAL = Paint.radial(new Point(32, 32), 30,
            new GradientStop(0, Color.WHITE), new GradientStop(0.3f, RED),
            new GradientStop(0.5f, RED), new GradientStop(0.5f, BLUE),
            new GradientStop(1, Color.TRANSPARENT));

    private GradientScenario() {
    }

    /**
     * Draws a polygon with an interior highlight and a reflected eight-stop gradient.
     *
     * @param renderer active frame renderer
     */
    public static void draw(RenderManager renderer) {
        renderer.rect(new Rect(0, 0, 64, 64), Color.BLACK);
        renderer.withOpacity(0.5f, () -> renderer.withTransform(new Transform(-1, 0, 64, 0, 1, 0),
                () -> renderer.fillRect(new Rect(0, 0, 64, 12), LINEAR)));
        renderer.fillPolygon(List.of(new Point(0, 12), new Point(64, 12),
                new Point(64, 52), new Point(0, 52)), RADIAL);
        renderer.fillRect(new Rect(0, 52, 64, 12), Paint.linear(new Point(0, 0), new Point(64, 0),
                new GradientStop(0, RED), new GradientStop(1, Color.TRANSPARENT)));
    }

    /**
     * Verifies interiors and hard transitions, including each pass boundary.
     *
     * @param pixel pixel readback assertion
     */
    public static void verify(MaskScenario.Pixel pixel) {
        for (int x = 1; x < 63; x++) {
            Color linear = LINEAR.colorAt(new Point(63.5f - x, 6.5f));
            pixel.check(x, 6, Color.mix(Color.BLACK, linear.withAlpha(1), linear.a() * 0.5f), 2);
            Color radial = RADIAL.colorAt(new Point(x + 0.5f, 32.5f));
            pixel.check(x, 32, Color.mix(Color.BLACK, radial.withAlpha(1), radial.a()), 2);
        }
        pixel.check(31, 58, Color.rgb(129, 0, 0), 2);
    }
}
