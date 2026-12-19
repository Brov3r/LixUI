package com.lixui.backend;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.graphics.Color;
import com.lixui.graphics.GradientStop;
import com.lixui.graphics.Paint;
import com.lixui.render.RenderManager;

/** Pixel checks for analytic rounded rectangles on an opaque black background. */
public final class ContourScenario {
    private ContourScenario() {
    }

    /**
     * Draws a multi-pass gradient, translucent stroke and subpixel strip.
     *
     * @param renderer renderer recording a frame at unit scale
     */
    public static void draw(RenderManager renderer) {
        Paint gradient = Paint.linear(new Point(0, 0), new Point(64, 0),
                new GradientStop(0, Color.WHITE), new GradientStop(0.25f, Color.WHITE),
                new GradientStop(0.5f, Color.WHITE), new GradientStop(0.75f, Color.WHITE),
                new GradientStop(1, Color.WHITE));
        renderer.rect(new Rect(0, 0, 64, 64), Color.BLACK);
        renderer.fillRoundedRect(new Rect(4, 2.25f, 56, 12), 4, gradient);
        renderer.strokeRoundedRect(new Rect(10, 25, 44, 20), 2, 12,
                Paint.solid(Color.rgba(255, 255, 255, 128)));
        renderer.strokeRoundedRect(new Rect(16, 55, 40, 6), 2, 2, gradient);
        renderer.roundedRect(new Rect(10, 63.375f, 44, 0.25f), 0, Color.WHITE);
        renderer.strokeRoundedRect(Rect.EMPTY, 1, 2, gradient);
    }

    /**
     * Checks edge coverage, the inner cutout and the absence of repeated alpha blending.
     *
     * @param pixel GPU readback assertion
     */
    public static void verify(MaskScenario.Pixel pixel) {
        pixel.check(20, 2, Color.rgb(191, 191, 191), 2);
        pixel.check(50, 2, Color.rgb(191, 191, 191), 2);
        for (int y = 24; y < 31; y++) {
            for (int x = 9; x < 17; x++) {
                pixel.check(x, y, Color.rgb(128, 128, 128), 2);
            }
        }
        pixel.check(32, 35, Color.BLACK, 1);
        pixel.check(50, 55, Color.WHITE, 1);
        pixel.check(50, 58, Color.BLACK, 1);
        pixel.check(20, 63, Color.rgb(64, 64, 64), 2);
    }
}
