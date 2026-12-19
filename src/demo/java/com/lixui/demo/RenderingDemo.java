package com.lixui.demo;

import com.lixui.binding.Property;
import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.Paint;
import com.lixui.input.Key;
import com.lixui.render.ImageData;
import com.lixui.render.RenderManager;
import com.lixui.render.Texture;
import com.lixui.text.Font;
import com.lixui.text.FontStyle;
import com.lixui.text.SystemFonts;
import com.lixui.text.TextDecoration;
import com.lixui.widget.ClickEvent;
import com.lixui.widget.Command;
import com.lixui.widget.FrameInfo;
import com.lixui.widget.KeyChord;
import com.lixui.widget.Widget;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.CheckBox;
import com.lixui.widget.control.Label;
import com.lixui.widget.control.Slider;
import com.lixui.widget.layout.HBox;
import com.lixui.widget.layout.VBox;

import java.util.concurrent.ForkJoinPool;

/** Interactive examples for typography, texture filtering, bindings and drawing caches. */
final class RenderingDemo {
    private static final String SAMPLE = "LixUI   Привет   Αθήνα   日本語   ✓";
    private final Property<Float> zoom = Property.of(1.5f);
    private final Property<Float> blur = Property.of(2f);
    private final TypeSample type = new TypeSample();
    private final Effects effects = new Effects();
    private final Tiles tiles = new Tiles();

    void setIcon(Texture icon) {
        type.icon = icon;
        type.invalidatePaint();
    }

    Widget page(WidgetManager manager) {
        return page(manager, null);
    }

    Widget page(WidgetManager manager, Runnable rotation) {
        VBox page = new VBox();
        page.setGap(8);
        page.setPadding(10);
        type.setSize(0, 174);
        type.setClipToBounds(true);
        type.setPaintCached(true);
        type.bind("zoom", zoom, scale -> type.invalidatePaint());
        HBox heading = new HBox();
        heading.setGap(12);
        heading.setCrossAlignment(HBox.CrossAlignment.CENTER);
        CheckBox msdf = new CheckBox("MSDF");
        msdf.setChecked(true);
        msdf.setOnChange(enabled -> {
            manager.renderer().setMsdfEnabled(enabled);
            type.invalidatePaint();
        });
        heading.add(heading("HarfBuzz  /  SVG")).add(msdf);
        if (rotation != null) {
            Button turn = new Button("Rotate X / Y / Z");
            turn.setOnAction(rotation);
            heading.add(turn);
        }
        page.add(heading)
                .add(slider("Zoom", zoom, 0.75f, 2.5f, 0.125f))
                .add(type);
        Label status = new Label("Load Unicode glyphs and an SVG on worker threads.");
        Button load = new Button("Load assets");
        load.setOnAction(() -> {
            load.setEnabled(false);
            status.setText("Finding fallback fonts and baking glyphs...");
            var context = manager.context();
            var workers = ForkJoinPool.commonPool();
            var font = context.loadFontAsync(workers, () -> {
                var primary = SystemFonts.findDefault().orElseThrow();
                Font result = Font.loadDynamic(primary, 18, SystemFonts.fallbacksFor(primary, SAMPLE), 8L << 20);
                result.preload(SAMPLE);
                return result;
            });
            var icon = context.loadTextureAsync(workers, () -> {
                var image = ImageData.fromResource("/assets/icons/lightning.svg", 32, 32);
                image.whiten();
                return image;
            });
            font.thenAcceptBoth(icon, (face, texture) -> {
                status.setFont(face);
                status.setText(SAMPLE + "    " + face.atlasBytes() / 1024 + " KiB");
                load.setIcon(texture);
                load.setText("Loaded");
            }).exceptionally(error -> {
                status.setText("Could not load the sample: " + error.getMessage());
                return null;
            });
        });
        page.add(load).add(status);
        effects.setSize(0, 132);
        effects.setClipToBounds(true);
        page.add(heading("Background blur, Gaussian blur and soft shadow"))
                .add(slider("Sigma", blur, 0.5f, 4, 0.25f)).add(effects);
        Command reset = manager.commands().register("demo.render.reset", () -> {
            zoom.set(1.5f);
            blur.set(2f);
        });
        reset.setLabel("Reset sliders (Ctrl+R)");
        reset.setShortcut(KeyChord.ctrl(Key.R));
        Button button = new Button();
        button.setCommand(reset);
        Label trace = new Label("Click Reset to trace the event.");
        HBox actions = new HBox();
        actions.setGap(10);
        actions.setCrossAlignment(HBox.CrossAlignment.CENTER);
        actions.onCapture(ClickEvent.class, event -> trace.setText(event.phase().name()));
        button.on(ClickEvent.class, event -> trace.setText(trace.text() + " > " + event.phase()));
        actions.on(ClickEvent.class, event -> trace.setText(trace.text() + " > " + event.phase()));
        actions.add(button).add(trace);
        page.add(actions).add(heading("GPU instances and subtree caching"));
        VBox group = new VBox();
        tiles.setSize(0, 108);
        group.add(tiles);
        group.setSubtreeCached(true);
        CheckBox cache = new CheckBox("Cache the grid");
        cache.setChecked(true);
        cache.setOnChange(group::setSubtreeCached);
        Button change = new Button("Change colors");
        change.setOnAction(() -> {
            tiles.phase++;
            tiles.invalidatePaint();
        });
        HBox controls = new HBox();
        controls.setGap(12);
        controls.add(cache).add(change);
        page.add(controls).add(group).add(tiles.count);
        return new DemoScrollPage(page);
    }

    private static Label heading(String title) {
        Label label = new Label(title);
        label.setFontStyle(FontStyle.BOLD);
        label.setMeasureCached(true);
        return label;
    }

    private static Widget slider(String name, Property<Float> value, float min, float max, float step) {
        Slider slider = new Slider();
        slider.setRange(min, max);
        slider.setStep(step);
        slider.setShowRangeLabels(false);
        slider.setGrow(1);
        slider.bindValue(value);
        Label label = new Label();
        label.bind("caption", value, number -> label.setText(name + ": " + number));
        HBox row = new HBox();
        row.setGap(14);
        row.add(label).add(slider);
        return row;
    }

    private final class TypeSample extends Widget {
        private Texture icon;
        private Font shaped;

        /**
         * Shows a shared atlas icon and four font faces with aligned decorations.
         *
         * @param renderer current renderer
         * @param frame frame timing
         */
        @Override
        protected void onDraw(RenderManager renderer, FrameInfo frame) {
            if (font() == null || icon == null) {
                return;
            }
            float scale = zoom.get();
            Color color = context().theme().text();
            if (shaped == null) {
                var data = SystemFonts.find("Arial").or(() -> SystemFonts.find("DejaVu Sans"))
                        .or(SystemFonts::findDefault).orElseThrow();
                shaped = context().createShapedFont(data, 24, SystemFonts.fallbacksFor(data, "سلام"), 4L << 20);
            }
            renderer.withTransform(Transform.scaling(scale, scale), () ->
                    renderer.text(shaped, "office   سلام   Café", 0, 0, color));
            renderer.withTransform(Transform.scaling(scale, scale).translate(0, 27 * scale), () -> {
                renderer.image(icon, new Rect(0, 7, 32, 32), 0, new Rect(0, 0, 1, 1), color);
                run(renderer, FontStyle.REGULAR, "Regular", 40, 0, TextDecoration.NONE);
                run(renderer, FontStyle.BOLD, "Bold", 116, 0, TextDecoration.UNDERLINE);
                run(renderer, FontStyle.ITALIC, "Italic", 40, 23, TextDecoration.STRIKETHROUGH);
                run(renderer, FontStyle.BOLD_ITALIC, "Bold italic", 116, 23,
                        TextDecoration.UNDERLINE_AND_STRIKETHROUGH);
            });
        }

        private void run(RenderManager renderer, FontStyle style, String text, float x, float y,
                         TextDecoration decoration) {
            Font face = renderer.styledFont(font(), style);
            Color color = context().theme().text();
            renderer.text(face, text, x, y, color);
            renderer.textDecoration(face, decoration, x, y + face.ascent(), face.measure(text).width(), color);
        }
    }

    private final class Effects extends Widget {
        private Texture scene;

        /**
         * Draws the same pattern as a viewport background and as a separate filtered image.
         *
         * @param renderer current renderer
         * @param frame frame timing
         */
        @Override
        protected void onDraw(RenderManager renderer, FrameInfo frame) {
            if (scene == null) {
                byte[] pixels = new byte[512 * 256 * 4];
                for (int i = 0; i < pixels.length / 4; i++) {
                    int x = i % 512;
                    int y = i / 512;
                    int stripe = (x + y) / 8 % 2;
                    pixels[i * 4] = (byte) (40 + stripe * 110);
                    pixels[i * 4 + 1] = (byte) (80 + y / 2);
                    pixels[i * 4 + 2] = (byte) (224 - stripe * 60);
                    pixels[i * 4 + 3] = -1;
                }
                scene = context().createTexture(new ImageData(512, 256, pixels));
            }
            float width = bounds().width() / 2 - 12;
            if (width <= 40) {
                return;
            }
            Point origin = absolutePosition();
            Rect view = context().viewport();
            renderer.image(scene, new Rect(-origin.x(), -origin.y(), view.width(), view.height()));
            Rect glass = new Rect(12, 14, width - 6, 104);
            renderer.backgroundBlur(scene, glass, 14, blur.get());
            renderer.roundedRect(glass, 14, Color.BLACK.withAlpha(0.23f));
            renderer.strokeRoundedRect(glass, 14, 1, Paint.solid(Color.WHITE.withAlpha(0.6f)));
            Rect image = new Rect(width + 24, 14, width - 12, 100);
            renderer.softShadow(new Rect(image.x(), 19, image.width(), image.height()), 0,
                    blur.get() * 2, Color.BLACK);
            renderer.gaussianBlur(scene, image, blur.get());
            if (font() != null) {
                renderer.text(font(), "Glass panel", 26, 53, Color.WHITE);
                renderer.text(font(), "Filtered image", image.x() + 14, 53, Color.WHITE);
            }
        }
    }

    private static final class Tiles extends Widget {
        private final Label count = new Label();
        private int paints;
        private int displayed = -1;
        private int phase;

        /**
         * Reports the number of grid recordings independently of frame rate.
         *
         * @param frame current timing
         */
        @Override
        protected void onUpdate(FrameInfo frame) {
            if (displayed != paints && (displayed <= 0 || frame.frameIndex() % 10 == 0)) {
                count.setText("256 rectangles in one batch. Grid recordings: " + paints);
                displayed = paints;
            }
        }

        /**
         * Emits one contiguous run of equal-state rounded rectangles.
         *
         * @param renderer current renderer
         * @param frame frame timing
         */
        @Override
        protected void onDraw(RenderManager renderer, FrameInfo frame) {
            paints++;
            float step = bounds().width() / 32;
            for (int i = 0; i < 256; i++) {
                Color color = context().theme().primary().withAlpha(0.25f + 0.05f * ((i + phase) % 16));
                renderer.roundedRect(new Rect(i % 32 * step, i / 32 * 13, Math.max(0, step - 2), 11), 3, color);
            }
        }
    }
}
