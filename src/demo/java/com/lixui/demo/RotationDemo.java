package com.lixui.demo;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.GradientStop;
import com.lixui.graphics.Paint;
import com.lixui.render.RenderManager;
import com.lixui.render.Texture;
import com.lixui.widget.FrameInfo;
import com.lixui.widget.Widget;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.CheckBox;
import com.lixui.widget.control.Label;
import com.lixui.widget.control.Slider;
import com.lixui.widget.layout.HBox;
import com.lixui.widget.layout.VBox;

/** Interactive orthographic rotation of one UI card around its center. */
final class RotationDemo extends Widget {
    private static final Rect CARD = new Rect(-105, -55, 210, 110);
    private static final Paint FACE = Paint.linear(new Point(-105, -55), new Point(105, 55),
            new GradientStop(0, Color.hex("#19697F")), new GradientStop(1, Color.hex("#6342B2")));
    private final Slider[] angles = {new Slider(), new Slider(), new Slider()};
    private final CheckBox animate = new CheckBox("Auto rotate");
    private Texture icon;
    private boolean advancing;
    private float time;

    void setIcon(Texture icon) {
        this.icon = icon;
    }

    Widget page() {
        VBox page = new VBox();
        page.setPadding(10);
        page.setGap(6);
        setSize(0, 248);
        setClipToBounds(true);
        page.add(this);
        for (int i = 0; i < angles.length; i++) {
            Slider slider = angles[i];
            slider.setRange(-180, 180);
            slider.setStep(1);
            slider.setShowRangeLabels(false);
            slider.setGrow(1);
            String axis = "XYZ".substring(i, i + 1);
            Label value = new Label(axis + "  0°");
            value.setAutoSize(false);
            value.setSize(80, 24);
            value.setWrap(false);
            slider.setOnChange(degrees -> {
                if (!advancing) {
                    animate.setChecked(false);
                }
                value.setText(axis + "  " + Math.round(degrees) + "°");
            });
            HBox row = new HBox();
            row.setGap(10);
            row.setCrossAlignment(HBox.CrossAlignment.CENTER);
            row.add(value).add(slider);
            page.add(row);
        }
        Button reset = new Button("Reset");
        reset.setOnAction(() -> {
            animate.setChecked(false);
            time = 0;
            for (Slider angle : angles) {
                angle.setValue(0);
            }
        });
        animate.setChecked(true);
        HBox controls = new HBox();
        controls.setGap(16);
        controls.add(animate).add(reset);
        page.add(controls).add(new Label("Move any slider to pause. X and Y tilt the card; Z spins it."));
        return new DemoScrollPage(page);
    }

    /**
     * Advances each axis at a different speed while automatic motion is enabled.
     *
     * @param frame current timing
     */
    @Override
    protected void onUpdate(FrameInfo frame) {
        if (animate.isChecked()) {
            for (Widget node = this; node != null; node = node.parent()) {
                if (!node.isVisible()) {
                    return;
                }
            }
            time += frame.deltaSeconds();
            advancing = true;
            angles[0].setValue(48 * (float) Math.sin(time * 1.15));
            angles[1].setValue(58 * (float) Math.sin(time * 0.83));
            angles[2].setValue(32 * (float) Math.sin(time * 0.63));
            advancing = false;
        }
    }

    /**
     * Projects the card, SVG and text with the same local transform.
     *
     * @param renderer current frame renderer
     * @param frame simulation timing
     */
    @Override
    protected void onDraw(RenderManager renderer, FrameInfo frame) {
        renderer.roundedRect(localBounds(), 10, context().theme().background());
        float rad = (float) (Math.PI / 180);
        Transform pose = Transform.rotationXYZ(angles[0].value() * rad, angles[1].value() * rad,
                angles[2].value() * rad).translate(bounds().width() / 2, bounds().height() / 2);
        renderer.withTransform(pose, () -> {
            renderer.fillRoundedRect(CARD, 14, FACE);
            renderer.strokeRoundedRect(CARD, 14, 1, Paint.solid(Color.WHITE.withAlpha(0.6f)));
            if (icon != null) {
                renderer.image(icon, new Rect(-82, -24, 48, 48));
            }
            if (font() != null) {
                renderer.withTransform(Transform.scaling(2.5f, 2.5f), () -> {
                    renderer.text(font(), "LixUI", -8, -12, Color.WHITE);
                });
                renderer.text(font(), "X / Y / Z", -16, 15, Color.WHITE);
            }
        });
    }
}
