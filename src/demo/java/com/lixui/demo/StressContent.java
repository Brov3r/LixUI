package com.lixui.demo;

import com.lixui.animation.Easing;
import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.GradientStop;
import com.lixui.graphics.Paint;
import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.platform.CustomCursor;
import com.lixui.render.ImageData;
import com.lixui.render.RenderManager;
import com.lixui.render.Texture;
import com.lixui.widget.FrameInfo;
import com.lixui.widget.Widget;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.container.TabPanel;
import com.lixui.widget.container.Table;
import com.lixui.widget.control.InputCode;
import com.lixui.widget.layout.Box;
import com.lixui.widget.overlay.ContextMenu;
import com.lixui.widget.overlay.ModalDialog;
import com.lixui.widget.overlay.ToastManager;

import java.util.ArrayList;
import java.util.List;

/** Keeps all five benchmark workloads active alongside interactive or scripted demo pages. */
final class StressContent extends Widget {
    private static final int DEPTH = 300;
    private static final Rect TILE = new Rect(-23, -22, 46, 44);
    private static final Point CENTER = new Point(0, 0);
    private static final Paint SPECTRUM = Paint.linear(new Point(-23, 0), new Point(23, 0),
            new GradientStop(0, Color.hex("#42DBDD")), new GradientStop(0.27f, Color.hex("#5590FF")),
            new GradientStop(0.5f, Color.hex("#A390FF")), new GradientStop(0.5f, Color.hex("#FF8FB6")),
            new GradientStop(0.8f, Color.hex("#FF9C56")), new GradientStop(1, Color.hex("#FFE18A")));
    private final InputState input;
    private final ToastManager toasts;
    private final List<Runnable> pages = new ArrayList<>();
    private final DemoScrollPage text;
    private final DemoScrollPage controls;
    private final DemoScrollPage mixed;
    private final DemoScrollPage graphics;
    private final BenchmarkDataContent data = new BenchmarkDataContent(10_000);
    private final InputCode code = new InputCode("    int n = 123; // stress\n".repeat(1024));
    private final ModalDialog dialog = new ModalDialog();
    private final ContextMenu menu = new ContextMenu();
    private final float[] phases = new float[1_000];
    private Texture mask;
    private int tick;
    private double nextAnimation;

    StressContent(InputState input, TabPanel tabs, ToastManager toasts, int widgets) {
        this.input = input;
        this.toasts = toasts;
        int controlCount = widgets * 5 / 19;
        int smallCount = widgets * 2 / 19;
        text = scrolling(BenchmarkScenario.TEXT, widgets - controlCount - 2 * smallCount);
        controls = scrolling(BenchmarkScenario.CONTROLS, controlCount);
        mixed = scrolling(BenchmarkScenario.MIXED, smallCount);
        graphics = scrolling(BenchmarkScenario.GRAPHICS, smallCount);
        for (TabPanel.Tab tab : tabs.tabs()) {
            if (tab.content() instanceof TabPanel group) {
                for (TabPanel.Tab page : group.tabs()) {
                    pages.add(() -> {
                        tabs.select(tab);
                        group.select(page);
                    });
                }
            } else {
                pages.add(() -> tabs.select(tab));
            }
        }
        data.list().setItemCount(1_000_000);
        data.table().setSortingEnabled(true);
        data.table().setManualSortInvalidation(true);
        data.table().setSort(2, Table.SortOrder.ASCENDING);
        dialog.setTitle("Frame stress");
        dialog.setMessage("Restoring focus and pointer capture");
        dialog.addAction("Close", dialog::close);
        menu.addItem("Select all", code::selectAll);
        code.setTooltipText("1,024 lines of highlighted code");
        code.setCustomCursor(new CustomCursor(cursorImage(), 8, 8));
        add(text).add(controls).add(mixed).add(graphics).add(data).add(code);
    }

    private static DemoScrollPage scrolling(BenchmarkScenario scenario, int count) {
        Widget content = scenario.createStress(count);
        content.setVirtualized(true);
        if (content instanceof Box box) {
            box.setIndexedHitTesting(true);
        }
        DemoScrollPage page = new DemoScrollPage(content);
        // The stress rows keep their dimensions as the viewport scrolls.
        page.setLayoutCached(true);
        return page;
    }

    private static ImageData cursorImage() {
        byte[] pixels = new byte[16 * 16 * 4];
        for (int i = 0; i < 256; i++) {
            if (i % 16 == 8 || i / 16 == 8) {
                pixels[i * 4 + 1] = -1;
                pixels[i * 4 + 2] = -1;
                pixels[i * 4 + 3] = -1;
            }
        }
        return new ImageData(16, 16, pixels);
    }

    /** Uploads a small alpha mask for the animated tiles. */
    @Override
    protected void onAttached() {
        mask = context().createTexture(new ImageData(2, 2, new byte[]{
                -1, -1, -1, -1, 0, 0, 0, 0, -1, -1, -1, -1, -1, -1, -1, -1
        }));
    }

    /** Releases the mask when the workload is removed. */
    @Override
    protected void onDetached() {
        if (mask != null) {
            context().destroyTexture(mask);
            mask = null;
        }
    }

    /** Reserves both sides of the demo window for interactive stress panels. */
    @Override
    protected void onLayout() {
        float side = Math.max(130, (bounds().width() - 650) / 2);
        float height = Math.max(300, bounds().height() - 146);
        float right = bounds().width() - side - 8;
        text.layout(new Rect(8, 64, side, height * 0.34f));
        controls.layout(new Rect(8, 68 + height * 0.34f, side, height * 0.33f));
        mixed.layout(new Rect(8, 72 + height * 0.67f, side, height * 0.33f));
        data.layout(new Rect(right, 64, side, 264));
        graphics.layout(new Rect(right, 332, side, Math.max(72, height - 408)));
        code.layout(new Rect(right, height - 72, side, 144));
    }

    float advance(WidgetManager manager, float deltaSeconds) {
        boolean scripted = input != null;
        if (scripted && tick % 6 == 0) {
            pages.get(tick / 6 % pages.size()).run();
        }
        if (scripted ? tick % 120 == 0 : manager.frame().elapsedSeconds() >= nextAnimation) {
            nextAnimation = manager.frame().elapsedSeconds() + 2;
            for (int i = 0; i < phases.length; i++) {
                int index = i;
                manager.animator().animate(0, 1, 2, Easing.EASE_IN_OUT, t -> phases[index] = t);
            }
        }
        if (!scripted) {
            return deltaSeconds;
        }
        float offset = (tick * 47L) % 80_000;
        text.setScroll(0, offset);
        mixed.setScroll(0, offset * 0.5f);
        controls.setScroll(0, offset);
        graphics.setScroll(0, offset * 0.25f);
        data.table().setScroll(0, offset);
        data.list().setScrollY((tick * 7919L) % 20_000_000);
        code.setCaretIndex((int) (tick * 97L % Math.max(1, code.rawText().length())));
        for (int move = 0; move < 24; move++) {
            input.pointerMoved(16 + (tick * 37 + move) % 240, 80 + (tick * 23 + move) % 490);
        }
        switch (tick % 72) {
            case 1 -> toasts.show("Stress frame " + tick);
            case 8 -> {
                manager.focus(code);
                input.charTyped('X');
                input.keyPressed(Key.BACKSPACE, Modifiers.NONE, false);
                input.keyReleased(Key.BACKSPACE, Modifiers.NONE);
            }
            case 16 -> input.pointerPressed(60, 110, MouseButton.LEFT, Modifiers.NONE);
            case 20 -> input.pointerReleased(120, 162, MouseButton.LEFT, Modifiers.NONE);
            case 28 -> menu.open(context(), 42, 140);
            case 32 -> menu.close();
            case 48 -> dialog.show(context());
            case 52 -> dialog.close();
            case 60 -> input.pointerMoved(bounds().width() - 92, bounds().height() - 150);
            default -> input.pointerScrolled(108, 108, 0, -1);
        }
        tick++;
        return 1f / 60;
    }

    /**
     * Exercises rotated multi-stop paints inside mixed mask stacks.
     *
     * @param renderer frame renderer
     * @param frame current simulation time
     */
    @Override
    protected void onDraw(RenderManager renderer, FrameInfo frame) {
        float y = bounds().height() - 34;
        renderer.pushClip(new Rect(0, y - 32, bounds().width(), 64));
        for (int index = 0; index < 64; index++) {
            float t = (float) frame.elapsedSeconds() + index * 0.31f;
            float x = (index + 0.5f) * bounds().width() / 64;
            Transform pose = Transform.rotationXYZ(t, t * 0.8f, t * 0.4f).translate(x, y);
            renderer.pushTransform(pose);
            int levels = index == 0 ? DEPTH : 4;
            for (int i = 0; i < levels; i++) {
                switch (i % 4) {
                    case 0 -> renderer.pushMaskRoundedRect(TILE, 7);
                    case 1 -> renderer.pushMaskEllipse(CENTER, 24, 21);
                    case 2 -> renderer.pushMaskTexture(mask, TILE);
                    default -> renderer.pushMaskRect(TILE);
                }
            }
            renderer.withOpacity(0.6f + 0.4f * phases[index], () -> renderer.fillRect(TILE, SPECTRUM));
            for (int i = 0; i < levels; i++) {
                renderer.popMask();
            }
            renderer.popTransform();
        }
        renderer.popClip();
    }
}
