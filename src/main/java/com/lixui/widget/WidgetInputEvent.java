package com.lixui.widget;

import com.lixui.input.event.InputEvent;

/** Pointer, keyboard or text input routed to a specific widget before its default handler. */
public final class WidgetInputEvent extends WidgetEvent {
    private final InputEvent input;

    WidgetInputEvent(Widget target, InputEvent input) {
        super(target);
        this.input = input;
    }

    /**
     * Returns the original backend-neutral input.
     *
     * @return input with pointer coordinates in logical viewport units
     */
    public InputEvent input() {
        return input;
    }
}
