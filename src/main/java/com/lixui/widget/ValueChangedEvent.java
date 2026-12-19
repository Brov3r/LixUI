package com.lixui.widget;

/** A committed value change. Consumption stops propagation without reverting the edit. */
public final class ValueChangedEvent extends WidgetEvent {
    private final Object value;

    ValueChangedEvent(Widget target, Object value) {
        super(target);
        this.value = value;
    }

    /**
     * Returns the committed value at the time of notification.
     *
     * @return new control value, possibly null
     */
    public Object value() {
        return value;
    }
}
