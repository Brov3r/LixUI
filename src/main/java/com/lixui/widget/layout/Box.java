package com.lixui.widget.layout;

import com.lixui.geometry.Rect;
import com.lixui.geometry.Size;
import com.lixui.widget.LayoutConstraints;
import com.lixui.widget.Widget;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A one-dimensional container that stacks children along the main axis with an optional gap.
 * Children keep their measured main-axis size unless they have a positive grow factor, in which
 * case they share the leftover space. Children are stretched across the cross axis by default.
 * Invisible children are ignored and keep their bounds.
 */
public abstract class Box extends LayoutContainer {
    /**
     * Placement of a child across the box's cross axis.
     */
    public enum CrossAlignment {
        /** Aligns the child with the start of the cross axis. */
        START,
        /** Centers the child across the cross axis. */
        CENTER,
        /** Aligns the child with the end of the cross axis. */
        END,
        /** Stretches the child across the available cross-axis size. */
        STRETCH
    }

    private float gap;
    private boolean indexedHitTesting;
    private CrossAlignment crossAlignment = CrossAlignment.STRETCH;

    /**
     * Creates an empty box without a gap.
     */
    protected Box() {
    }

    /**
     * Reports whether children are stacked vertically.
     *
     * @return true for a vertical box, false for a horizontal box
     */
    protected abstract boolean vertical();

    /**
     * Enables binary search for pointer hits along the main axis after layout.
     * Use this for long lists whose children accept hits only inside their bounds.
     * The default is a reverse scan that supports custom hit regions.
     *
     * @param enabled true to search ordered child bounds
     */
    public final void setIndexedHitTesting(boolean enabled) {
        indexedHitTesting = enabled;
        invalidateLayout();
    }

    /**
     * Returns the space between adjacent children.
     *
     * @return the gap in logical UI units
     */
    public final float gap() {
        return gap;
    }

    /**
     * Sets the space between adjacent children.
     *
     * @param gap non-negative gap in logical UI units
     * @throws IllegalArgumentException if the gap is negative or non-finite
     */
    public final void setGap(float gap) {
        if (!Float.isFinite(gap) || gap < 0) {
            throw new IllegalArgumentException("Box gap must be finite and non-negative.");
        }
        this.gap = gap;
        invalidateMeasure();
    }

    /**
     * Returns the placement of children across the cross axis.
     *
     * @return the cross-axis alignment
     */
    public final CrossAlignment crossAlignment() {
        return crossAlignment;
    }

    /**
     * Sets the placement of children across the cross axis.
     *
     * @param crossAlignment cross-axis alignment
     * @throws NullPointerException if the alignment is null
     */
    public final void setCrossAlignment(CrossAlignment crossAlignment) {
        this.crossAlignment = Objects.requireNonNull(crossAlignment, "crossAlignment");
        invalidateLayout();
    }

    /**
     * Measures the stacked children plus gaps and padding.
     * The main axis follows the sum of the children's natural sizes and the cross axis follows the
     * largest one.
     *
     * @param constraints available and required dimensions
     * @return the natural box size
     */
    @Override
    protected Size onMeasure(LayoutConstraints constraints) {
        float availableWidth = availableWidth(constraints);
        float availableHeight = availableHeight(constraints);
        float main = 0;
        float cross = 0;
        int visible = 0;
        LayoutConstraints childConstraints = LayoutConstraints.loose(availableWidth, availableHeight);
        for (Widget child : children()) {
            if (!child.isVisible()) {
                continue;
            }
            Size size = child.measure(childConstraints);
            main += vertical() ? size.height() : size.width();
            cross = Math.max(cross, vertical() ? size.width() : size.height());
            visible++;
        }
        if (visible > 1) {
            main += gap * (visible - 1);
        }
        return vertical()
                ? new Size(cross + padding() * 2, main + padding() * 2)
                : new Size(main + padding() * 2, cross + padding() * 2);
    }

    /**
     * Places children in insertion order along the main axis.
     * Leftover main-axis space is shared between children with a positive
     * {@link Widget#grow()} factor in proportion to their factors.
     */
    @Override
    protected void onLayout() {
        float padding = padding();
        float contentWidth = contentWidth();
        float contentHeight = contentHeight();
        List<Widget> visible = new ArrayList<>(children().size());
        List<Size> preferred = new ArrayList<>(children().size());
        LayoutConstraints childConstraints = LayoutConstraints.loose(contentWidth, contentHeight);
        float mainSize = 0;
        float totalGrow = 0;
        for (Widget child : children()) {
            if (!child.isVisible()) {
                continue;
            }
            Size size = child.measure(childConstraints);
            visible.add(child);
            preferred.add(size);
            mainSize += vertical() ? size.height() : size.width();
            totalGrow += child.grow();
        }
        if (visible.size() > 1) {
            mainSize += gap * (visible.size() - 1);
        }
        float free = Math.max(0, (vertical() ? contentHeight : contentWidth) - mainSize);
        float position = padding;
        for (int index = 0; index < visible.size(); index++) {
            Widget child = visible.get(index);
            if (child.parent() != this) {
                continue;
            }
            Size size = preferred.get(index);
            float share = totalGrow > 0 ? free * child.grow() / totalGrow : 0;
            if (vertical()) {
                float height = size.height() + share;
                float width = crossAlignment == CrossAlignment.STRETCH
                        ? contentWidth : Math.min(size.width(), contentWidth);
                float x = padding + crossOffset(contentWidth - width);
                child.layout(new Rect(x, position, width, height));
                position += height + gap;
            } else {
                float width = size.width() + share;
                float height = crossAlignment == CrossAlignment.STRETCH
                        ? contentHeight : Math.min(size.height(), contentHeight);
                float y = padding + crossOffset(contentHeight - height);
                child.layout(new Rect(position, y, width, height));
                position += width + gap;
            }
        }
        if (indexedHitTesting) {
            indexChildBounds(vertical());
        }
    }

    private float crossOffset(float free) {
        return switch (crossAlignment) {
            case CENTER -> free / 2;
            case END -> free;
            default -> 0;
        };
    }
}
