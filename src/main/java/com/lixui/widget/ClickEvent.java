package com.lixui.widget;

import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;

/** A completed pointer click delivered before the widget's click action. */
public final class ClickEvent extends WidgetEvent {
    private final float x;
    private final float y;
    private final MouseButton button;
    private final Modifiers modifiers;
    private final int count;

    ClickEvent(Widget target, float x, float y, MouseButton button, Modifiers modifiers, int count) {
        super(target);
        this.x = x;
        this.y = y;
        this.button = button;
        this.modifiers = modifiers;
        this.count = count;
    }

    /**
     * Returns the horizontal pointer position.
     *
     * @return logical viewport X coordinate
     */
    public float x() {
        return x;
    }

    /**
     * Returns the vertical pointer position.
     *
     * @return logical viewport Y coordinate
     */
    public float y() {
        return y;
    }

    /**
     * Identifies the released button.
     *
     * @return button completing this click
     */
    public MouseButton button() {
        return button;
    }

    /**
     * Returns the modifier state.
     *
     * @return modifiers active at release
     */
    public Modifiers modifiers() {
        return modifiers;
    }

    /**
     * Distinguishes single and double clicks.
     *
     * @return one for a single click or two for the second click
     */
    public int count() {
        return count;
    }
}
