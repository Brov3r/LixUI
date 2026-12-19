package com.lixui.demo;

import com.lixui.geometry.Size;
import com.lixui.widget.LayoutConstraints;
import com.lixui.widget.Widget;

/**
 * An empty flexible widget that always measures zero so repeated layout passes stay stable.
 */
final class ShowcaseSpacer extends Widget {
    ShowcaseSpacer() {
        setGrow(1);
    }

    /**
     * Leaves all spacer sizing to the parent layout.
     *
     * @param constraints available space, ignored for intrinsic sizing
     * @return zero intrinsic width and height
     */
    @Override
    protected Size onMeasure(LayoutConstraints constraints) {
        return new Size(0, 0);
    }

    /**
     * Allows pointer events to pass through empty spacer space.
     *
     * @param x horizontal position in the spacer
     * @param y vertical position in the spacer
     * @return hit descendant or null
     */
    @Override
    public Widget hitTest(float x, float y) {
        Widget hit = super.hitTest(x, y);
        return hit == this ? null : hit;
    }
}
