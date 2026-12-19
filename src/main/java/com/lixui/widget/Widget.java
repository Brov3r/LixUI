package com.lixui.widget;

import com.lixui.Subscription;
import com.lixui.binding.ObservableValue;
import com.lixui.binding.Property;
import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Size;
import com.lixui.geometry.Transform;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.TextComposition;
import com.lixui.platform.Cursor;
import com.lixui.platform.CustomCursor;
import com.lixui.render.RenderManager;
import com.lixui.text.Font;
import com.lixui.theme.WidgetState;
import com.lixui.theme.WidgetStyle;
import com.lixui.widget.tooltip.TextTooltip;
import com.lixui.widget.tooltip.TooltipSettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A retained UI node with bounds, children, drawing, logic and input hooks.
 * Bounds are local to the parent: the top-left corner is relative to the parent's top-left corner,
 * and top-level widgets are positioned relative to the viewport. Drawing and hit testing use the
 * widget's own local coordinate space whose origin is its top-left corner.
 * The default layout keeps child bounds unchanged, which provides free positioning. Subclasses can
 * override measurement and layout to arrange children automatically.
 * Attached widgets have access to a {@link UiContext} through {@link #context()}. Attachment and
 * removal invoke lifecycle hooks on the whole subtree.
 * Children are drawn after their parent and hit-tested in reverse insertion order, so the last
 * child is visually on top.
 */
public abstract class Widget {
    private final List<Widget> children = new ArrayList<>();
    private final List<Widget> childView = Collections.unmodifiableList(children);
    private List<Widget> childSnapshot = List.of();
    private Widget parent;
    private UiContext context;
    private Font font;
    private WidgetStyle style;
    private boolean detaching;
    private Rect bounds = Rect.EMPTY;
    private float minimumWidth;
    private float minimumHeight;
    private float maximumWidth = Float.POSITIVE_INFINITY;
    private float maximumHeight = Float.POSITIVE_INFINITY;
    private boolean clipToBounds;
    private boolean visible = true;
    private boolean enabled = true;
    private boolean focusable;
    private boolean focusScope;
    private boolean focusOutlineEnabled = true;
    private boolean autoSize;
    private boolean fillViewport;
    private boolean layoutCached;
    private boolean virtualized;
    private boolean orderedChildren;
    private boolean indexedHits;
    private boolean verticalOrder;
    private CustomCursor customCursor;
    private Rect layoutInput;
    private boolean measureCached;
    private LayoutConstraints measureInput;
    private float measuredWidth;
    private float measuredHeight;
    private Transform translation;
    private RenderManager.PaintCache paintCache;
    private RenderManager.PaintCache subtreeCache;
    private float grow;
    private Widget tooltip;
    private TooltipSettings tooltipSettings;
    private ContextMenuProvider contextMenuProvider;
    private boolean tooltipEnabled = true;
    private Runnable soundPlayer;
    private boolean alwaysOnTop;
    private boolean raiseOnFocus;
    private boolean hovered;
    private boolean pressed;
    private boolean focused;
    private List<Listener<?>> listeners;
    private Map<String, WidgetBinding<?>> bindings;

    /**
     * Creates a widget with empty bounds and no children.
     */
    protected Widget() {
    }

    /**
     * Registers a target or bubbling listener. Listeners run in registration order before
     * default actions. Closing the returned subscription removes only this registration.
     *
     * @param <E> event type accepted by the listener
     * @param type event class, including subclasses
     * @param handler synchronous listener
     * @return removable registration
     * @throws NullPointerException if an argument is null
     */
    public final <E extends WidgetEvent> Subscription on(Class<E> type, Consumer<? super E> handler) {
        return listen(type, handler, false);
    }

    /**
     * Registers a capture listener, invoked from the root down to the target.
     *
     * @param <E> event type accepted by the listener
     * @param type event class, including subclasses
     * @param handler synchronous listener
     * @return removable registration
     * @throws NullPointerException if an argument is null
     */
    public final <E extends WidgetEvent> Subscription onCapture(Class<E> type, Consumer<? super E> handler) {
        return listen(type, handler, true);
    }

    private <E extends WidgetEvent> Subscription listen(Class<E> type, Consumer<? super E> handler, boolean capture) {
        Listener<E> entry = new Listener<>(Objects.requireNonNull(type), Objects.requireNonNull(handler), capture);
        if (listeners == null) {
            listeners = new ArrayList<>();
        }
        listeners.add(entry);
        return () -> {
            entry.active = false;
            listeners.remove(entry);
        };
    }

    private static final class Listener<E extends WidgetEvent> {
        private final Class<E> type;
        private final Consumer<? super E> handler;
        private final boolean capture;
        private boolean active = true;

        Listener(Class<E> type, Consumer<? super E> handler, boolean capture) {
            this.type = type;
            this.handler = handler;
            this.capture = capture;
        }

        void accept(WidgetEvent event) {
            handler.accept(type.cast(event));
        }
    }

    final boolean observes(Class<? extends WidgetEvent> type) {
        for (Widget node = this; node != null; node = node.parent) {
            if (node.listeners != null) {
                for (Listener<?> listener : node.listeners) {
                    if (listener.type.isAssignableFrom(type)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    final boolean deliver(WidgetEvent event, boolean capture) {
        if (listeners == null || listeners.isEmpty()) {
            return false;
        }
        for (Listener<?> listener : List.copyOf(listeners)) {
            if (listener.active && listener.capture == capture && listener.type.isInstance(event)) {
                listener.accept(event);
                if (event.isConsumed()) {
                    break;
                }
            }
        }
        return true;
    }

    /**
     * Notifies listeners after a control commits an edit.
     *
     * @param value new control value
     */
    protected final void valueChanged(Object value) {
        invalidatePaint();
        if (bindings != null) {
            for (WidgetBinding<?> binding : List.copyOf(bindings.values())) {
                binding.commit();
            }
        }
        if (observes(ValueChangedEvent.class)) {
            new ValueChangedEvent(this, value).dispatch();
        }
    }

    /**
     * Follows a model immediately, suspending observation on detach and refreshing on reattachment.
     * A new binding with the same name replaces the previous one.
     *
     * @param <T> model value type
     * @param name local binding slot
     * @param source observable model
     * @param setter applies model updates to this widget
     * @return registration that permanently removes this binding
     * @throws NullPointerException if an argument is null
     */
    public final <T> Subscription bind(String name, ObservableValue<T> source, Consumer<? super T> setter) {
        return installBinding(name, new WidgetBinding<>(source, setter, null, null));
    }

    /**
     * Connects an editor to a model in both directions. The model supplies the initial value;
     * calls to {@link #valueChanged(Object)} write back the current editor value.
     *
     * @param <T> editable value type
     * @param name local binding slot to replace
     * @param model writable property
     * @param getter reads the editor value
     * @param setter applies the model value
     * @return registration that permanently removes this binding
     * @throws NullPointerException if an argument is null
     */
    public final <T> Subscription bindBidirectional(String name, Property<T> model, Supplier<T> getter,
                                                   Consumer<? super T> setter) {
        return installBinding(name, new WidgetBinding<>(model, setter, Objects.requireNonNull(getter), model::set));
    }

    private Subscription installBinding(String name, WidgetBinding<?> binding) {
        Objects.requireNonNull(name, "name");
        if (bindings == null) {
            bindings = new LinkedHashMap<>();
        }
        WidgetBinding<?> previous = bindings.put(name, binding);
        if (previous != null) {
            previous.disconnect();
        }
        Subscription removal = () -> {
            if (bindings.remove(name, binding)) {
                binding.disconnect();
            }
        };
        try {
            binding.connect();
        } catch (RuntimeException | Error failure) {
            removal.close();
            throw failure;
        }
        return removal;
    }

    /**
     * Returns the bounds assigned to this widget in the parent coordinate space.
     * For a top-level widget the parent coordinate space is the viewport.
     *
     * @return the bounds in logical UI units
     */
    public final Rect bounds() {
        return bounds;
    }

    /**
     * Returns the bounds in this widget's own coordinate space.
     * The result always starts at the origin and is convenient for drawing.
     *
     * @return a rectangle from the origin with the current widget size
     */
    public final Rect localBounds() {
        return new Rect(0, 0, bounds.width(), bounds.height());
    }

    /**
     * Returns the top-left corner in the parent coordinate space.
     *
     * @return the widget position in logical UI units
     */
    public final Point position() {
        return new Point(bounds.x(), bounds.y());
    }

    /**
     * Returns the widget size.
     *
     * @return the widget size in logical UI units
     */
    public final Size size() {
        return new Size(bounds.width(), bounds.height());
    }

    /**
     * Returns the top-left corner in viewport coordinates by accumulating parent positions.
     *
     * @return the absolute widget position in logical UI units
     */
    public final Point absolutePosition() {
        float x = 0;
        float y = 0;
        for (Widget widget = this; widget != null; widget = widget.parent) {
            x += widget.bounds.x();
            y += widget.bounds.y();
        }
        return new Point(x, y);
    }

    /**
     * Replaces the widget bounds in the parent coordinate space.
     *
     * @param bounds new bounds in logical UI units
     * @throws NullPointerException if {@code bounds} is null
     */
    public final void setBounds(Rect bounds) {
        if (!this.bounds.equals(Objects.requireNonNull(bounds, "bounds"))) {
            this.bounds = bounds;
            invalidateTransform();
            invalidateMeasure();
        }
    }

    /**
     * Replaces the top-left corner while preserving the size.
     *
     * @param x horizontal position relative to the parent
     * @param y vertical position relative to the parent
     * @throws IllegalArgumentException if a coordinate is non-finite
     */
    public final void setPosition(float x, float y) {
        setBounds(new Rect(x, y, bounds.width(), bounds.height()));
    }

    /**
     * Moves a child within an already arranged container without invalidating the container.
     * Use this for scrolling when only the viewport offset changes.
     *
     * @param child direct child to translate
     * @param x new horizontal offset
     * @param y new vertical offset
     * @throws NullPointerException if the child is null
     * @throws IllegalArgumentException if the widget is not a direct child or an offset is non-finite
     */
    protected final void positionChild(Widget child, float x, float y) {
        if (child.parent != this) {
            throw new IllegalArgumentException("Expected a direct child.");
        }
        Rect previous = child.bounds;
        if (previous.x() != x || previous.y() != y) {
            child.bounds = new Rect(x, y, previous.width(), previous.height());
            child.layoutInput = null;
            child.invalidateTransform();
            orderedChildren = false;
        }
    }

    /**
     * Replaces the size while preserving the position.
     *
     * @param width new width in logical UI units
     * @param height new height in logical UI units
     * @throws IllegalArgumentException if a dimension is negative or non-finite
     */
    public final void setSize(float width, float height) {
        setBounds(new Rect(bounds.x(), bounds.y(), width, height));
    }

    /**
     * Returns the minimum width used by widgets that resize themselves.
     *
     * @return the minimum width in logical UI units
     */
    public final float minimumWidth() {
        return minimumWidth;
    }

    /**
     * Returns the minimum height used by widgets that resize themselves.
     *
     * @return the minimum height in logical UI units
     */
    public final float minimumHeight() {
        return minimumHeight;
    }

    /**
     * Sets the minimum size used by widgets that resize themselves.
     * Bounds assigned explicitly through {@link #setBounds(Rect)} are not clamped.
     *
     * @param width non-negative minimum width
     * @param height non-negative minimum height
     * @throws IllegalArgumentException if a dimension is negative or non-finite, or exceeds the
     *                                  current maximum
     */
    public final void setMinimumSize(float width, float height) {
        if (!Float.isFinite(width) || !Float.isFinite(height) || width < 0 || height < 0) {
            throw new IllegalArgumentException("Minimum size must be finite and non-negative.");
        }
        if (width > maximumWidth || height > maximumHeight) {
            throw new IllegalArgumentException("Minimum size cannot exceed the maximum size.");
        }
        minimumWidth = width;
        minimumHeight = height;
        invalidateMeasure();
    }

    /**
     * Returns the maximum width used by widgets that resize themselves.
     *
     * @return the maximum width, or positive infinity when unlimited
     */
    public final float maximumWidth() {
        return maximumWidth;
    }

    /**
     * Returns the maximum height used by widgets that resize themselves.
     *
     * @return the maximum height, or positive infinity when unlimited
     */
    public final float maximumHeight() {
        return maximumHeight;
    }

    /**
     * Sets the maximum size used by widgets that resize themselves.
     * Bounds assigned explicitly through {@link #setBounds(Rect)} are not clamped.
     *
     * @param width positive maximum width or positive infinity
     * @param height positive maximum height or positive infinity
     * @throws IllegalArgumentException if a dimension is not positive, is NaN, or is below the
     *                                  current minimum
     */
    public final void setMaximumSize(float width, float height) {
        if (!isPositiveDimension(width) || !isPositiveDimension(height)) {
            throw new IllegalArgumentException("Maximum size must be positive.");
        }
        if (width < minimumWidth || height < minimumHeight) {
            throw new IllegalArgumentException("Maximum size cannot be below the minimum size.");
        }
        maximumWidth = width;
        maximumHeight = height;
        invalidateMeasure();
    }

    /**
     * Reports whether this widget and its subtree are clipped to the widget bounds.
     *
     * @return true when drawing is clipped to the widget bounds
     */
    public final boolean isClipToBounds() {
        return clipToBounds;
    }

    /**
     * Sets whether this widget and its subtree are clipped to the widget bounds.
     * Clipping affects drawing only. Hit testing already stops at every widget bounds, so a clipped
     * subtree cannot receive pointer events outside this widget.
     *
     * @param clipToBounds true to clip the widget and its children to the widget bounds
     */
    public final void setClipToBounds(boolean clipToBounds) {
        this.clipToBounds = clipToBounds;
        invalidatePaint();
    }

    /**
     * Measures this widget against the supplied constraints.
     * The result is the value returned by {@link #onMeasure(LayoutConstraints)} clamped to the
     * constraint range.
     *
     * @param constraints available and required dimensions
     * @return an independent, mutable size within the constraint range
     * @throws NullPointerException if the constraints or the result of {@link #onMeasure(LayoutConstraints)} are null
     */
    public final Size measure(LayoutConstraints constraints) {
        Objects.requireNonNull(constraints, "constraints");
        if (measureCached && constraints.equals(measureInput)) {
            return new Size(measuredWidth, measuredHeight);
        }
        Size measured = Objects.requireNonNull(onMeasure(constraints), "onMeasure result");
        // A subclass can retain its intrinsic size, even when manager-level caching is disabled.
        Size result = constraints.constrain(measured.width(), measured.height());
        if (measureCached) {
            measureInput = constraints;
            measuredWidth = result.width();
            measuredHeight = result.height();
        }
        return result;
    }

    /**
     * Returns the tooltip widget shown while the pointer rests on this widget or its descendants.
     *
     * @return the tooltip widget, or null when none is assigned
     */
    public final Widget tooltip() {
        return tooltip;
    }

    /**
     * Assigns a tooltip widget shown after the pointer rests on this widget or its descendants.
     * Any widget that is not attached to a manager can serve as a tooltip; it is attached to the
     * manager context while visible, positioned next to the pointer and drawn above the widget
     * tree. The nearest ancestor with a tooltip wins. Use {@link TextTooltip} for a ready-made
     * text tooltip.
     * The tooltip currently presented for this widget may be assigned again while it fades out,
     * so a control can clear and restore the same instance without waiting for the animation.
     *
     * @param tooltip detached tooltip widget, or null to clear the tooltip
     * @throws IllegalArgumentException if the tooltip is this widget, already has a parent or is
     *                                  attached to a widget manager without being presented for
     *                                  this widget
     */
    public final void setTooltip(Widget tooltip) {
        if (tooltip == this) {
            throw new IllegalArgumentException("A widget cannot use itself as a tooltip.");
        }
        if (tooltip != null && (tooltip.parent() != null || tooltip.context() != null)
                && !canReusePresentedTooltip(tooltip)) {
            throw new IllegalArgumentException("A tooltip widget must be detached.");
        }
        this.tooltip = tooltip;
    }

    private boolean canReusePresentedTooltip(Widget tooltip) {
        return tooltip.parent() == null && context != null && context == tooltip.context()
                && context.presentsTooltip(this, tooltip);
    }

    /**
     * Assigns a ready-made text tooltip.
     * Null or empty text clears the tooltip.
     *
     * @param text tooltip label, or null to clear the tooltip
     */
    public final void setTooltipText(String text) {
        setTooltip(text == null || text.isEmpty() ? null : new TextTooltip(text));
    }

    /**
     * Reports whether tooltips are enabled for this widget and its descendants.
     *
     * @return true when tooltips may be shown for this subtree
     */
    public final boolean isTooltipEnabled() {
        return tooltipEnabled;
    }

    /**
     * Enables or disables tooltips for this widget and its descendants.
     * Disabling suppresses inherited tooltips too, so a whole panel can opt out without clearing
     * every assignment.
     *
     * @param tooltipEnabled true to allow tooltips in this subtree
     */
    public final void setTooltipEnabled(boolean tooltipEnabled) {
        this.tooltipEnabled = tooltipEnabled;
    }

    /**
     * Returns the tooltip settings that override the manager defaults for this widget.
     *
     * @return the local settings, or null when the manager defaults apply
     */
    public final TooltipSettings tooltipSettings() {
        return tooltipSettings;
    }

    /**
     * Overrides the manager tooltip settings while this widget is the tooltip owner.
     * Pass null to inherit the manager settings again.
     *
     * @param tooltipSettings local tooltip settings, or null to inherit
     */
    public final void setTooltipSettings(TooltipSettings tooltipSettings) {
        this.tooltipSettings = tooltipSettings;
    }

    /**
     * Returns the context menu provider used for right-button presses.
     *
     * @return the provider, or null when this widget has no context menu
     */
    public final ContextMenuProvider contextMenuProvider() {
        return contextMenuProvider;
    }

    /**
     * Assigns a context menu provider for right-button presses.
     * The nearest widget in the hit subtree with a non-null provider wins; the provider may return
     * null to let the search continue with its parent.
     *
     * @param contextMenuProvider provider, or null to remove the context menu
     */
    public final void setContextMenuProvider(ContextMenuProvider contextMenuProvider) {
        this.contextMenuProvider = contextMenuProvider;
    }

    final boolean openContextMenu(UiContext owner, float x, float y) {
        for (Widget widget = this; widget != null; widget = widget.parent) {
            if (widget.contextMenuProvider == null) {
                continue;
            }
            Point origin = widget.absolutePosition();
            ContextMenuHandle menu = widget.contextMenuProvider.menuFor(
                    widget, x - origin.x(), y - origin.y());
            if (menu != null) {
                menu.open(owner, x, y);
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the callback invoked to play a sound when this widget activates.
     *
     * @return the sound callback, or null when none is assigned
     */
    public final Runnable soundPlayer() {
        return soundPlayer;
    }

    /**
     * Assigns a callback invoked when this widget activates.
     * The widget does not play audio itself; hosts route the callback to their sound system.
     *
     * @param soundPlayer sound callback, or null to clear it
     */
    public final void setSoundPlayer(Runnable soundPlayer) {
        this.soundPlayer = soundPlayer;
    }

    /**
     * Invokes the assigned sound callback.
     */
    protected final void playSound() {
        if (soundPlayer != null) {
            soundPlayer.run();
        }
    }

    /**
     * Reports whether this widget is kept above other top-level widgets.
     *
     * @return true when the widget is always drawn and hit-tested above regular widgets
     */
    public final boolean isAlwaysOnTop() {
        return alwaysOnTop;
    }

    /**
     * Keeps this widget above other top-level widgets regardless of insertion and focus order.
     * The flag applies to top-level widgets; nested widgets follow their top-level ancestor.
     *
     * @param alwaysOnTop true to keep the widget above regular top-level widgets
     */
    public final void setAlwaysOnTop(boolean alwaysOnTop) {
        this.alwaysOnTop = alwaysOnTop;
    }

    /**
     * Reports whether this widget is raised above its peers when it gains pointer or keyboard focus.
     *
     * @return true when focus raises the widget's top-level ancestor
     */
    public final boolean isRaiseOnFocus() {
        return raiseOnFocus;
    }

    /**
     * Enables or disables raising this widget when it gains pointer or keyboard focus.
     * The flag applies to top-level widgets; focusing a nested widget raises its top-level ancestor.
     * Disabled by default, so most widgets keep their stacking order.
     *
     * @param raiseOnFocus true to raise the top-level ancestor on focus or pointer press
     */
    public final void setRaiseOnFocus(boolean raiseOnFocus) {
        this.raiseOnFocus = raiseOnFocus;
    }

    /**
     * Resolves the interaction state used to pick state-aware colors.
     *
     * @return the most specific active state
     */
    protected WidgetState state() {
        if (!isEnabled()) {
            return WidgetState.DISABLED;
        }
        if (isPressed()) {
            return WidgetState.PRESSED;
        }
        if (isHovered()) {
            return WidgetState.HOVERED;
        }
        if (isFocused()) {
            return WidgetState.FOCUSED;
        }
        return WidgetState.NORMAL;
    }

    /**
     * Reports whether this widget sizes itself to its measured content.
     *
     * @return true when auto-sizing is enabled
     */
    public final boolean isAutoSize() {
        return autoSize;
    }

    /**
     * Enables or disables sizing this widget to its measured content.
     * When enabled, {@link #layout(Rect)} keeps the assigned position but replaces the size with the
     * result of {@link #measure(LayoutConstraints)}, clamped to the assigned size. Widgets whose
     * natural size already follows their content, such as the layout containers, wrap
     * their children without manual bounds; the default widget measurement keeps the current size,
     * so the flag has no effect there.
     *
     * @param autoSize true to size the widget to its content during layout
     */
    public final void setAutoSize(boolean autoSize) {
        this.autoSize = autoSize;
        invalidateLayout();
    }

    /**
     * Reports whether this top-level widget fills the viewport.
     *
     * @return true when the widget is laid out over the whole viewport
     */
    public final boolean isFillViewport() {
        return fillViewport;
    }

    /**
     * Enables or disables filling the viewport when this widget is a top-level widget.
     * {@link WidgetManager#layout()} lays a filling widget out at the viewport origin with the
     * viewport size, so it follows window resizes without manual bounds. Nested widgets ignore the
     * flag because their parent assigns their bounds.
     *
     * @param fillViewport true to lay this widget out over the viewport
     */
    public final void setFillViewport(boolean fillViewport) {
        this.fillViewport = fillViewport;
        invalidateLayout();
    }

    /**
     * Returns the flex factor used by layout containers that distribute leftover space.
     *
     * @return the non-negative flex factor; zero keeps the natural size
     */
    public final float grow() {
        return grow;
    }

    /**
     * Sets the flex factor used by layout containers that distribute leftover space along their
     * main axis. A factor of zero keeps the natural size, while positive factors share the leftover
     * space in proportion. Layout containers that do not support flexible children ignore it.
     *
     * @param grow non-negative flex factor
     * @throws IllegalArgumentException if the factor is negative or non-finite
     */
    public final void setGrow(float grow) {
        if (!Float.isFinite(grow) || grow < 0) {
            throw new IllegalArgumentException("Grow factor must be finite and non-negative.");
        }
        this.grow = grow;
        invalidateMeasure();
    }

    /**
     * Enables layout reuse for a stable subtree. Disabled by default so dynamic widgets can
     * arrange their children every frame. Call {@link #invalidateLayout()} after changing
     * widget-specific content or external data that affects the arrangement.
     *
     * @param cached true to skip unchanged layout passes for this subtree
     */
    public final void setLayoutCached(boolean cached) {
        layoutCached = cached;
        invalidateLayout();
    }

    /**
     * Limits updates and drawing to child subtrees intersecting the visible area.
     * Use for containers whose descendants stay inside each direct child's bounds. Offscreen
     * children remain attached and keep their state, focus and capture, but their update hooks
     * pause until visible. Layout still measures all children; use {@link #setLayoutCached(boolean)}
     * for stable geometry. Disabled by default.
     *
     * @param enabled true to skip offscreen subtrees
     */
    public final void setVirtualized(boolean enabled) {
        virtualized = enabled;
        invalidateLayout();
    }

    /**
     * Enables reuse of the last measurement under identical constraints. Disabled by default.
     * Call {@link #invalidateMeasure()} when intrinsic content or sizing rules change.
     *
     * @param cached true for widgets with stable intrinsic dimensions
     */
    public final void setMeasureCached(boolean cached) {
        measureCached = cached;
        invalidateMeasure();
    }

    /**
     * Reuses this widget's own drawing commands while still visiting its children.
     * Use only for stable, balanced drawing and call {@link #invalidatePaint()} for changes
     * such as animation or external data. Disabled by default.
     *
     * @param cached true to record the next drawing for reuse
     */
    public final void setPaintCached(boolean cached) {
        paintCache = cached ? new RenderManager.PaintCache() : null;
        invalidatePaint();
    }

    /**
     * Records this widget and its descendants as a single drawing. Use for static content only:
     * custom data changes and animations must invalidate the affected widget's paint.
     * Input, updates and layout remain active.
     *
     * @param cached true to skip the drawing traversal on cache hits
     */
    public final void setSubtreeCached(boolean cached) {
        subtreeCache = cached ? new RenderManager.PaintCache() : null;
        invalidatePaint();
    }

    /** Discards intrinsic sizes and requests layout for this widget and its ancestors. */
    public final void invalidateMeasure() {
        invalidateGeometry(true);
    }

    /** Requests arrangement and repaint while preserving explicitly cached intrinsic sizes. */
    public final void invalidateLayout() {
        invalidateGeometry(false);
    }

    private void invalidateGeometry(boolean measure) {
        for (Widget widget = this; widget != null; widget = widget.parent) {
            if (measure) {
                widget.measureInput = null;
            }
            widget.layoutInput = null;
            widget.orderedChildren = false;
            widget.clearPaintCaches();
        }
    }

    /** Requests fresh drawing commands for this widget without changing layout or measurement. */
    public final void invalidatePaint() {
        clearPaintCaches();
        for (Widget ancestor = parent; ancestor != null; ancestor = ancestor.parent) {
            if (ancestor.subtreeCache != null) {
                ancestor.subtreeCache.invalidate();
            }
        }
    }

    private void clearPaintCaches() {
        if (paintCache != null) {
            paintCache.invalidate();
        }
        if (subtreeCache != null) {
            subtreeCache.invalidate();
        }
    }

    /** Refreshes local translation and drawing without remeasuring or arranging children. */
    public final void invalidateTransform() {
        translation = null;
        invalidatePaint();
    }

    private void resetCaches() {
        measureInput = null;
        layoutInput = null;
        invalidateTransform();
    }

    private void resetInheritedLayout() {
        resetCaches();
        for (Widget child : children) {
            child.resetInheritedLayout();
        }
    }

    /**
     * Assigns bounds in the parent coordinate space and lays out this widget.
     * The widget itself keeps the supplied size unless {@link #isAutoSize()} is enabled, in which
     * case its measured content size is used and the supplied position is preserved. Children are
     * arranged by {@link #onLayout()} if the subclass overrides it.
     *
     * @param bounds new bounds in logical UI units
     * @throws NullPointerException if {@code bounds} is null
     */
    public final void layout(Rect bounds) {
        Objects.requireNonNull(bounds, "bounds");
        if (layoutCached && bounds.equals(layoutInput)) {
            return;
        }
        if (parent != null) {
            parent.orderedChildren = false;
        }
        Rect previous = this.bounds;
        if (autoSize && !fillViewport) {
            Size natural = measure(LayoutConstraints.loose(bounds.width(), bounds.height()));
            this.bounds = new Rect(bounds.x(), bounds.y(), natural.width(), natural.height());
        } else {
            this.bounds = bounds;
        }
        if (!previous.equals(this.bounds)) {
            invalidateTransform();
        }
        if (layoutCached) {
            layoutInput = bounds;
        }
        try {
            onLayout();
            if (virtualized && !orderedChildren && !children.isEmpty()) {
                indexChildBounds(true, false);
                if (!orderedChildren) {
                    indexChildBounds(false, false);
                }
            }
        } catch (RuntimeException | Error failure) {
            invalidateLayout();
            throw failure;
        }
    }

    /**
     * Returns the parent widget.
     *
     * @return the parent, or null for a top-level widget
     */
    public final Widget parent() {
        return parent;
    }

    /**
     * Returns the UI context shared by the attached widget tree.
     *
     * @return the context, or null when the widget is not attached to a manager
     */
    public final UiContext context() {
        return context;
    }

    /**
     * Returns the children in drawing order, with later children drawn on top.
     *
     * @return an unmodifiable view of the children
     */
    public final List<Widget> children() {
        return childView;
    }

    /**
     * Appends a child widget.
     *
     * @param child widget to append
     * @return this widget
     * @throws NullPointerException if {@code child} is null
     * @throws IllegalArgumentException if the child already has a parent or manager, is this widget,
     *                                  or is an ancestor
     */
    public final Widget add(Widget child) {
        return insertChild(children.size(), child);
    }

    /**
     * Changes the drawing and hit order without detaching the child or losing capture.
     *
     * @param child direct child to move
     * @param index desired final position in the child list
     * @throws IllegalArgumentException if the child is absent or the index is invalid
     */
    protected final void moveChild(Widget child, int index) {
        int previous = indexOfIdentity(children, child);
        if (previous < 0 || index < 0 || index >= children.size()) {
            throw new IllegalArgumentException("Invalid child or destination.");
        }
        if (previous != index) {
            children.remove(previous);
            children.add(index, child);
            childSnapshot = null;
            invalidateLayout();
        }
    }

    /**
     * Attaches a child at a specific position in drawing and keyboard traversal order.
     *
     * @param index insertion position, from zero through the current child count
     * @param child unattached child
     * @return this widget
     * @throws IndexOutOfBoundsException if the position is outside the child list
     * @throws NullPointerException if the child is null
     * @throws IllegalArgumentException if the child would form a cycle or is already attached
     */
    protected final Widget insertChild(int index, Widget child) {
        Objects.requireNonNull(child, "child");
        if (child == this) {
            throw new IllegalArgumentException("A widget cannot contain itself.");
        }
        if (child.parent != null) {
            throw new IllegalArgumentException("Widget already has a parent.");
        }
        if (child.context != null) {
            throw new IllegalArgumentException("Widget is already attached to a manager.");
        }
        for (Widget ancestor = this; ancestor != null; ancestor = ancestor.parent) {
            if (ancestor == child) {
                throw new IllegalArgumentException("A widget cannot contain its ancestor.");
            }
        }
        children.add(index, child);
        invalidateMeasure();
        childSnapshot = null;
        child.setParent(this);
        try {
            if (context != null && !detaching) {
                child.attach(context);
            }
        } catch (RuntimeException | Error exception) {
            children.removeIf(candidate -> candidate == child);
            childSnapshot = null;
            child.setParent(null);
            try {
                notifyStateChanged();
            } catch (RuntimeException | Error cleanupFailure) {
                if (cleanupFailure != exception) {
                    exception.addSuppressed(cleanupFailure);
                }
            }
            throw exception;
        }
        return this;
    }

    /**
     * Removes a direct child widget and detaches it.
     * The child is unlinked even when its cleanup callback fails.
     *
     * @param child widget to remove
     * @return true when the child was present
     * @throws NullPointerException if {@code child} is null
     * @throws RuntimeException the first cleanup failure, with later failures suppressed
     * @throws Error the first cleanup failure when it is an error, with later failures suppressed
     */
    public final boolean remove(Widget child) {
        Objects.requireNonNull(child, "child");
        int index = indexOfIdentity(children, child);
        if (index < 0) {
            return false;
        }
        children.remove(index);
        orderedChildren = false;
        childSnapshot = null;
        Throwable failure = null;
        try {
            child.detach();
        } catch (RuntimeException | Error exception) {
            failure = exception;
        }
        try {
            child.setParent(null);
        } catch (RuntimeException | Error exception) {
            failure = recordFailure(failure, exception);
        }
        try {
            onChildRemoved(child);
        } catch (RuntimeException | Error exception) {
            failure = recordFailure(failure, exception);
        }
        try {
            notifyStateChanged();
        } catch (RuntimeException | Error exception) {
            failure = recordFailure(failure, exception);
        }
        if (failure != null) {
            rethrowFailure(failure);
        }
        return true;
    }

    /**
     * Removes every child and detaches all of them.
     * Every child is attempted even when one removal fails.
     *
     * @throws RuntimeException the first cleanup failure, with later failures suppressed
     * @throws Error the first cleanup failure when it is an error, with later failures suppressed
     */
    public final void removeAll() {
        Throwable failure = null;
        for (Widget child : List.copyOf(children)) {
            try {
                remove(child);
            } catch (RuntimeException | Error exception) {
                failure = recordFailure(failure, exception);
            }
        }
        if (failure != null) {
            rethrowFailure(failure);
        }
    }

    /**
     * Reports whether this widget is drawn and hit-tested.
     *
     * @return true when the widget is visible
     */
    public final boolean isVisible() {
        return visible;
    }

    /**
     * Sets whether this widget is drawn and hit-tested.
     *
     * @param visible true to show the widget
     */
    public final void setVisible(boolean visible) {
        if (this.visible == visible) {
            return;
        }
        this.visible = visible;
        notifyStateChanged();
    }

    /**
     * Reports whether this widget accepts pointer and keyboard input.
     * Disabled widgets are still drawn, so subclasses can dim them.
     *
     * @return true when input is accepted
     */
    public final boolean isEnabled() {
        return enabled;
    }

    /**
     * Sets whether this widget accepts pointer and keyboard input.
     *
     * @param enabled true to accept input
     */
    public final void setEnabled(boolean enabled) {
        if (this.enabled == enabled) {
            return;
        }
        this.enabled = enabled;
        notifyStateChanged();
    }

    /**
     * Reports whether this widget can receive keyboard focus.
     *
     * @return true when the widget can be focused
     */
    public final boolean isFocusable() {
        return focusable;
    }

    /**
     * Sets whether this widget can receive keyboard focus.
     *
     * @param focusable true to allow focus
     */
    public final void setFocusable(boolean focusable) {
        this.focusable = focusable;
        notifyStateChanged();
    }

    /**
     * Reports whether this widget starts a focus scope.
     * Tab traversal from a focused descendant wraps inside the nearest enclosing focus scope.
     *
     * @return true when this widget is a focus scope root
     */
    public final boolean isFocusScope() {
        return focusScope;
    }

    /**
     * Sets whether this widget starts a focus scope for Tab traversal.
     *
     * @param focusScope true to confine Tab traversal to this subtree
     */
    public final void setFocusScope(boolean focusScope) {
        this.focusScope = focusScope;
        notifyStateChanged();
    }

    /**
     * Reports whether a focused widget should draw its focus border.
     * Focused widgets without a focus outline still use their normal border color.
     *
     * @return true when the focus outline is enabled
     */
    public final boolean isFocusOutlineEnabled() {
        return focusOutlineEnabled;
    }

    /**
     * Sets whether a focused widget should draw its focus border.
     *
     * @param focusOutlineEnabled true to use the focus border color while focused
     */
    public final void setFocusOutlineEnabled(boolean focusOutlineEnabled) {
        this.focusOutlineEnabled = focusOutlineEnabled;
        notifyStateChanged();
    }

    /**
     * Reports whether the pointer is currently over this widget.
     *
     * @return true when the widget is hovered
     */
    public final boolean isHovered() {
        return hovered;
    }

    /**
     * Reports whether a pointer button is currently held on this widget.
     *
     * @return true while the widget is pressed
     */
    public final boolean isPressed() {
        return pressed;
    }

    /**
     * Reports whether this widget currently has keyboard focus.
     *
     * @return true when the widget is focused
     */
    public final boolean isFocused() {
        return focused;
    }

    /**
     * Returns the pointer cursor requested while this widget or its subtree is hovered.
     * The nearest ancestor with a non-default cursor wins.
     *
     * @return the requested cursor shape
     */
    public Cursor cursor() {
        return Cursor.DEFAULT;
    }

    /**
     * Assigns an image that takes precedence over this widget's standard cursor on hover.
     *
     * @param cursor custom image, or null to restore the usual cursor
     */
    public final void setCustomCursor(CustomCursor cursor) {
        customCursor = cursor;
        if (context != null) {
            context.refreshCursor();
        }
    }

    /**
     * Returns the image assigned directly to this widget.
     *
     * @return the cursor override, or null for standard behavior
     */
    public final CustomCursor customCursor() {
        return customCursor;
    }

    /**
     * Resolves the inherited font for this subtree.
     * The nearest local font wins, then the context default font.
     *
     * @return the resolved font, or null when neither the widget tree nor the context defines one
     */
    public final Font font() {
        Font inherited = resolveInherited(widget -> widget.font);
        if (inherited != null) {
            return inherited;
        }
        return context == null ? null : context.defaultFont();
    }

    /**
     * Assigns a local font that is inherited by descendants.
     *
     * @param font font to use for this subtree
     * @throws NullPointerException if {@code font} is null
     */
    public final void setFont(Font font) {
        this.font = Objects.requireNonNull(font, "font");
        resetInheritedLayout();
        notifyStateChanged();
    }

    /**
     * Removes the local font and restores inheritance from the parent or context.
     */
    public final void clearFont() {
        font = null;
        resetInheritedLayout();
        notifyStateChanged();
    }

    /**
     * Resolves the inherited visual style for this subtree.
     * The nearest local style wins, then the widget's default style.
     *
     * @return the resolved style, or null when neither the widget tree nor the context defines one
     */
    public final WidgetStyle style() {
        WidgetStyle inherited = resolveInherited(widget -> widget.style);
        return inherited != null ? inherited : defaultStyle();
    }

    private <T> T resolveInherited(Function<Widget, T> getter) {
        for (Widget widget = this; widget != null; widget = widget.parent) {
            T value = getter.apply(widget);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /**
     * Reports whether this widget has an explicitly assigned style.
     * Descendants inherit an explicit style before falling back to their own default.
     *
     * @return true when {@link #setStyle(WidgetStyle)} assigned a non-null style
     */
    protected final boolean hasLocalStyle() {
        return style != null;
    }

    /**
     * Returns the context style used when neither this widget nor its ancestors define a local style.
     * Interactive controls use the control style by default; subclasses can select another preset.
     *
     * @return the default style, or null when the widget is not attached
     */
    protected WidgetStyle defaultStyle() {
        return context == null ? null : context.controlStyle();
    }

    /**
     * Assigns a local style that is inherited by descendants.
     *
     * @param style style to use for this subtree
     * @throws NullPointerException if {@code style} is null
     */
    public final void setStyle(WidgetStyle style) {
        this.style = Objects.requireNonNull(style, "style");
        resetInheritedLayout();
        notifyStateChanged();
    }

    /**
     * Removes the local style and restores inheritance from the parent or context.
     */
    public final void clearStyle() {
        style = null;
        resetInheritedLayout();
        notifyStateChanged();
    }

    /**
     * Reports whether a point in this widget's local coordinate space can interact with it.
     * Invisible and disabled widgets never contain a point.
     *
     * @param x horizontal coordinate relative to the widget's top-left corner
     * @param y vertical coordinate relative to the widget's top-left corner
     * @return true when the widget is visible, enabled and contains the point
     */
    public final boolean contains(float x, float y) {
        return visible && enabled && x >= 0 && y >= 0 && x < bounds.width() && y < bounds.height();
    }

    /**
     * Enables binary search for non-overlapping children in increasing coordinate order.
     * Call after arranging children whose hit regions stay within their bounds. Changes to
     * child bounds or membership restore the general traversal.
     *
     * @param vertical true for top-to-bottom order, false for left-to-right order
     */
    protected final void indexChildBounds(boolean vertical) {
        indexChildBounds(vertical, true);
    }

    private void indexChildBounds(boolean vertical, boolean forHits) {
        orderedChildren = false;
        float end = Float.NEGATIVE_INFINITY;
        for (Widget child : children) {
            Rect rect = child.bounds;
            if ((vertical ? rect.y() : rect.x()) < end) {
                return;
            }
            end = vertical ? rect.bottom() : rect.right();
        }
        verticalOrder = vertical;
        indexedHits = forHits;
        orderedChildren = true;
    }

    private int lastChildAt(List<Widget> snapshot, float coordinate) {
        int low = 0;
        int high = snapshot.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            Rect rect = snapshot.get(mid).bounds;
            if ((verticalOrder ? rect.y() : rect.x()) <= coordinate) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low - 1;
    }

    /**
     * Returns the deepest visible and enabled widget containing the supplied point.
     * The point is expressed in this widget's local coordinate space. Children are tested in
     * reverse drawing order against their parent-relative bounds.
     *
     * @param x horizontal coordinate relative to the widget's top-left corner
     * @param y vertical coordinate relative to the widget's top-left corner
     * @return the hit widget, or null when the point is outside
     */
    public Widget hitTest(float x, float y) {
        if (!contains(x, y)) {
            return null;
        }
        List<Widget> snapshot = childSnapshot();
        boolean indexed = orderedChildren && indexedHits;
        int start = indexed ? lastChildAt(snapshot, verticalOrder ? y : x) : snapshot.size() - 1;
        int limit = indexed ? Math.max(0, start) : 0;
        for (int index = start; index >= limit; index--) {
            Widget child = snapshot.get(index);
            if (child.parent != this) {
                continue;
            }
            Rect childClip = childClip(child);
            if (childClip != null && !childClip.contains(x, y)) {
                continue;
            }
            Widget hit = child.hitTest(x - child.bounds.x(), y - child.bounds.y());
            if (hit != null && child.parent == this) {
                return hit;
            }
        }
        return this;
    }

    /**
     * Updates this widget and its children.
     * Invisible widgets still receive updates unless skipped by a virtualized ancestor.
     *
     * @param frame timing information for the current frame
     * @throws NullPointerException if {@code frame} is null
     */
    public final void update(FrameInfo frame) {
        Objects.requireNonNull(frame, "frame");
        UiContext owner = context;
        onUpdate(frame);
        List<Widget> snapshot = childSnapshot();
        Rect area = virtualized && !snapshot.isEmpty() ? visibleArea() : null;
        int first = firstVisible(snapshot, area);
        int end = endVisible(snapshot, area);
        for (int i = first; i < end; i++) {
            Widget child = snapshot.get(i);
            if (context != owner) {
                break;
            }
            if (child.parent == this && (area == null || child.inArea(area))) {
                child.update(frame);
            }
        }
    }

    private Rect visibleArea() {
        if (context == null || context.viewport().isEmpty()) {
            return null;
        }
        Rect area = context.viewport();
        Point origin = absolutePosition();
        float x = origin.x();
        float y = origin.y();
        for (Widget node = this; node != null; node = node.parent) {
            if (!node.visible) {
                return Rect.EMPTY;
            }
            if (node.clipToBounds) {
                area = area.intersect(new Rect(x, y, node.bounds.width(), node.bounds.height()));
            }
            x -= node.bounds.x();
            y -= node.bounds.y();
            if (node.parent != null) {
                Rect clip = node.parent.childClip(node);
                if (clip != null) {
                    area = area.intersect(new Rect(x + clip.x(), y + clip.y(), clip.width(), clip.height()));
                }
            }
        }
        return new Rect(area.x() - origin.x(), area.y() - origin.y(), area.width(), area.height());
    }

    private int firstVisible(List<Widget> snapshot, Rect area) {
        return area != null && orderedChildren
                ? Math.max(0, lastChildAt(snapshot, verticalOrder ? area.y() : area.x())) : 0;
    }

    private int endVisible(List<Widget> snapshot, Rect area) {
        if (area == null) {
            return snapshot.size();
        }
        if (area.isEmpty()) {
            return 0;
        }
        return orderedChildren ? lastChildAt(snapshot, verticalOrder ? area.bottom() : area.right()) + 1
                : snapshot.size();
    }

    private boolean inArea(Rect area) {
        return visible && bounds.x() < area.right() && bounds.right() > area.x()
                && bounds.y() < area.bottom() && bounds.bottom() > area.y();
    }

    /**
     * Draws this widget and its children into the supplied renderer.
     * The renderer is translated by this widget's parent-relative position, so drawing code works
     * in the widget's local coordinate space. Invisible widgets and their subtrees are skipped.
     * When {@link #isClipToBounds()} is enabled, the widget and its children are clipped to the
     * widget bounds intersected with the active clip.
     * Sized widgets outside the active clip skip their draw callback. Unclipped children are still
     * considered independently; empty bounds keep supporting custom unbounded drawing nodes.
     *
     * @param renderer drawing manager for the current frame
     * @param frame timing information for the current frame
     * @throws NullPointerException if {@code renderer} or {@code frame} is null
     */
    public final void draw(RenderManager renderer, FrameInfo frame) {
        Objects.requireNonNull(renderer, "renderer");
        Objects.requireNonNull(frame, "frame");
        if (!visible) {
            return;
        }
        Point origin = absolutePosition();
        drawSubtree(renderer, frame, renderer.clip(), origin.x(), origin.y());
    }

    private void drawSubtree(RenderManager renderer, FrameInfo frame, Rect clip,
                             float absoluteX, float absoluteY) {
        if (!visible) {
            return;
        }
        // Children can extend outside an unclipped container. Only leaves can be rejected here.
        if (children.isEmpty() && !clipToBounds && !intersectsClip(clip, absoluteX, absoluteY)) {
            return;
        }
        Rect effectiveClip = clipToBounds
                ? clip.intersect(new Rect(absoluteX, absoluteY, bounds.width(), bounds.height()))
                : clip;
        if (effectiveClip.isEmpty()) {
            return;
        }
        if (effectiveClip.equals(clip)) {
            drawPositioned(renderer, frame, effectiveClip, absoluteX, absoluteY);
        } else {
            renderer.withClip(effectiveClip,
                    () -> drawPositioned(renderer, frame, effectiveClip, absoluteX, absoluteY));
        }
    }

    private void drawPositioned(RenderManager renderer, FrameInfo frame, Rect clip,
                                float absoluteX, float absoluteY) {
        if (subtreeCache != null) {
            renderer.drawCached(subtreeCache, () -> drawAtPosition(renderer, frame, clip, absoluteX, absoluteY));
        } else {
            drawAtPosition(renderer, frame, clip, absoluteX, absoluteY);
        }
    }

    private void drawAtPosition(RenderManager renderer, FrameInfo frame, Rect clip,
                                float absoluteX, float absoluteY) {
        if (bounds.x() == 0 && bounds.y() == 0) {
            drawLocal(renderer, frame, clip, absoluteX, absoluteY);
        } else {
            if (translation == null) {
                translation = Transform.translation(bounds.x(), bounds.y());
            }
            renderer.withTransform(translation,
                    () -> drawLocal(renderer, frame, clip, absoluteX, absoluteY));
        }
    }

    private void drawLocal(RenderManager renderer, FrameInfo frame, Rect clip,
                           float absoluteX, float absoluteY) {
        UiContext owner = context;
        if ((!clipToBounds && children.isEmpty()) || intersectsClip(clip, absoluteX, absoluteY)) {
            if (paintCache == null) {
                onDraw(renderer, frame);
            } else {
                renderer.drawCached(paintCache, () -> onDraw(renderer, frame));
            }
        }
        if (context != owner || !visible) {
            return;
        }
        boolean masked = pushChildMask(renderer);
        try {
            List<Widget> snapshot = childSnapshot();
            Rect area = virtualized ? new Rect(clip.x() - absoluteX, clip.y() - absoluteY,
                    clip.width(), clip.height()) : null;
            int first = firstVisible(snapshot, area);
            int end = endVisible(snapshot, area);
            for (int i = first; i < end; i++) {
                Widget child = snapshot.get(i);
                if (context != owner || !visible) {
                    break;
                }
                if (child.parent != this || area != null && !child.inArea(area)) {
                    continue;
                }
                Rect childClip = childClip(child);
                if (childClip == null) {
                    child.drawSubtree(renderer, frame, clip,
                            absoluteX + child.bounds.x(), absoluteY + child.bounds.y());
                } else {
                    Rect effectiveClip = clip.intersect(new Rect(
                            absoluteX + childClip.x(), absoluteY + childClip.y(),
                            childClip.width(), childClip.height()));
                    if (!effectiveClip.isEmpty()) {
                        renderer.withClip(effectiveClip, () -> child.drawSubtree(renderer, frame,
                                effectiveClip, absoluteX + child.bounds.x(), absoluteY + child.bounds.y()));
                    }
                }
            }
        } finally {
            if (masked) {
                popChildMask(renderer);
            }
        }
    }

    /**
     * Called when this widget becomes part of a managed tree and receives a context.
     * {@link #context()} is available during the callback. Resources created here can be released
     * in {@link #onDetached()}.
     */
    protected void onAttached() {
    }

    /**
     * Called when this widget leaves its managed tree.
     * Children are detached first, and the context is still available through {@link #context()}
     * while this callback runs.
     */
    protected void onDetached() {
    }

    /**
     * Called after a direct child has been removed and detached from this widget.
     * The child no longer has a parent while this callback runs. Subclasses that store references
     * to their children can release them here; the default implementation does nothing.
     *
     * @param child removed child
     */
    protected void onChildRemoved(Widget child) {
    }

    /**
     * Called when this top-level widget lies completely outside the viewport and the manager is
     * about to remove it because the user can no longer reach it. The default implementation does
     * nothing; subclasses can close themselves or notify their listeners before the removal.
     */
    protected void onOffscreen() {
    }

    /**
     * Called after the context viewport, display scale, theme or default font changes.
     * Parents receive the callback before their children.
     */
    protected void onContextChanged() {
    }

    /**
     * Computes the natural size of this widget for the supplied constraints.
     * The default returns the current widget size, which keeps manually assigned dimensions.
     * Container widgets override this method to measure their children.
     *
     * @param constraints available and required dimensions
     * @return the natural size before constraint clamping
     */
    protected Size onMeasure(LayoutConstraints constraints) {
        return new Size(bounds.width(), bounds.height());
    }

    /**
     * Arranges this widget after its bounds have been assigned.
     * The default lays out children with their current bounds, so they stay freely positioned
     * relative to this widget. Container widgets override this method to measure and lay out their
     * children with new bounds.
     */
    protected void onLayout() {
        UiContext owner = context;
        for (Widget child : childSnapshot()) {
            if (context != owner) {
                break;
            }
            if (child.parent == this) {
                child.layout(child.bounds());
            }
        }
    }

    /**
     * Called once per frame before the children are updated.
     *
     * @param frame timing information for the current frame
     */
    protected void onUpdate(FrameInfo frame) {
    }

    /**
     * Paints this widget before its children are drawn.
     * Drawing coordinates are local to this widget, so the top-left corner is {@code (0, 0)}.
     *
     * @param renderer drawing manager for the current frame
     * @param frame timing information for the current frame
     */
    protected void onDraw(RenderManager renderer, FrameInfo frame) {
    }

    /**
     * Returns an optional clip for a direct child's subtree and pointer hit testing.
     *
     * @param child direct child being drawn or hit-tested
     * @return a rectangle in this widget's local coordinates, or null for no additional clip
     */
    protected Rect childClip(Widget child) {
        return null;
    }

    /**
     * Pushes an optional stencil mask around this widget's children.
     * Called after {@link #onDraw(RenderManager, FrameInfo)} and before child drawing. Returning
     * true requires the matching {@link #popChildMask(RenderManager)} call.
     *
     * @param renderer drawing manager for the current frame
     * @return true when a mask was pushed
     */
    protected boolean pushChildMask(RenderManager renderer) {
        return false;
    }

    /**
     * Pops the stencil mask pushed by {@link #pushChildMask(RenderManager)}.
     *
     * @param renderer drawing manager for the current frame
     */
    protected void popChildMask(RenderManager renderer) {
    }

    /**
     * Called when the pointer enters this widget.
     */
    protected void onPointerEnter() {
    }

    /**
     * Called when the pointer leaves this widget.
     */
    protected void onPointerExit() {
    }

    /**
     * Called for pointer movement over this widget or while it captures a pressed button.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @return true when the event is consumed
     */
    protected boolean onPointerMove(float x, float y) {
        return false;
    }

    /**
     * Called when a pointer button is pressed on this widget.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param button pressed button
     * @param modifiers active keyboard modifiers
     * @return true when the event is consumed
     */
    protected boolean onPointerPress(float x, float y, MouseButton button, Modifiers modifiers) {
        return false;
    }

    /**
     * Called when a captured pointer button is released.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param button released button
     * @param modifiers active keyboard modifiers
     * @return true when the event is consumed
     */
    protected boolean onPointerRelease(float x, float y, MouseButton button, Modifiers modifiers) {
        return false;
    }

    /**
     * Called when a captured pointer button is cancelled without a release.
     * The capture is already removed when this callback runs, so the widget must discard its local
     * gesture state and must not treat the cancellation as a completed release, drop or click.
     * A capture is cancelled when the window loses focus, its owner is removed or disabled, or
     * another widget takes over the button.
     *
     * @param button button whose capture was cancelled
     */
    protected void onPointerCaptureCancelled(MouseButton button) {
    }

    /**
     * Called when the pointer scrolls while this widget is hovered.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param deltaX horizontal scroll amount in wheel steps
     * @param deltaY vertical scroll amount in wheel steps
     * @return true when the event is consumed
     */
    protected boolean onPointerScroll(float x, float y, float deltaX, float deltaY) {
        return false;
    }

    /**
     * Called when a click is completed on this widget or one of its descendants.
     * Any mouse button can complete a click after a matching press and release on the subtree.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param button clicked button
     * @param modifiers active keyboard modifiers
     * @return true when the event is consumed
     */
    protected boolean onClick(float x, float y, MouseButton button, Modifiers modifiers) {
        return false;
    }

    /**
     * Called when a second click is completed with the same button within the double-click
     * interval.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param button clicked button
     * @param modifiers active keyboard modifiers
     * @return true when the event is consumed
     */
    protected boolean onDoubleClick(float x, float y, MouseButton button, Modifiers modifiers) {
        return false;
    }

    /**
     * Called when a pressed pointer moves beyond the drag threshold.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param button pressed button
     * @param modifiers modifiers captured at press time
     * @return true when the event is consumed
     */
    protected boolean onDragStart(float x, float y, MouseButton button, Modifiers modifiers) {
        return false;
    }

    /**
     * Called for pointer movement while a drag is active.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param button pressed button
     * @param modifiers modifiers captured at press time
     * @return true when the event is consumed
     */
    protected boolean onDrag(float x, float y, MouseButton button, Modifiers modifiers) {
        return false;
    }

    /**
     * Called when a dragged pointer button is released.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param button released button
     * @param modifiers modifiers captured at press time
     * @return true when the event is consumed
     */
    protected boolean onDragEnd(float x, float y, MouseButton button, Modifiers modifiers) {
        return false;
    }

    /**
     * Called when a pressed pointer stays within the long-press threshold.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param x horizontal pointer position relative to the widget's top-left corner
     * @param y vertical pointer position relative to the widget's top-left corner
     * @param button pressed button
     * @param modifiers modifiers captured at press time
     * @return true when the event is consumed
     */
    protected boolean onLongPress(float x, float y, MouseButton button, Modifiers modifiers) {
        return false;
    }

    /**
     * Called when a key is pressed while this widget is focused.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param key pressed key
     * @param modifiers active keyboard modifiers
     * @param repeat true for a repeated key press
     * @return true when the event is consumed
     */
    protected boolean onKeyPressed(Key key, Modifiers modifiers, boolean repeat) {
        return false;
    }

    /**
     * Called when a key is released while this widget is focused.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param key released key
     * @param modifiers active keyboard modifiers
     * @return true when the event is consumed
     */
    protected boolean onKeyReleased(Key key, Modifiers modifiers) {
        return false;
    }

    /**
     * Called when a Unicode code point is typed while this widget is focused.
     * The event bubbles to ancestors until a callback returns true.
     *
     * @param codepoint typed code point
     * @return true when the event is consumed
     */
    protected boolean onCharTyped(int codepoint) {
        return false;
    }

    /**
     * Receives finalized text and the current input method preview while focused.
     *
     * @param composition input method update, with empty strings on cancellation
     */
    protected void onTextComposition(TextComposition composition) {
    }

    /**
     * Reports whether this focused control accepts text and IME input.
     *
     * @return true to reserve text events for this control
     */
    protected boolean acceptsTextInput() {
        return false;
    }

    /**
     * Reports whether this focused control reserves even unhandled keyboard shortcuts.
     *
     * @return true to suppress host shortcuts
     */
    protected boolean reservesKeyboard() {
        return acceptsTextInput();
    }

    /**
     * Reports whether this top-level widget blocks host input while interactive.
     *
     * @return true for an active modal overlay
     */
    protected boolean blocksHostInput() {
        return false;
    }

    /**
     * Cancels pending keyboard interactions when the host window loses focus.
     * The widget retains its logical focus.
     */
    protected void onWindowFocusLost() {
    }

    /**
     * Called when keyboard focus is gained or lost.
     *
     * @param focused true when this widget gained focus
     */
    protected void onFocusChanged(boolean focused) {
    }

    /**
     * Requests keyboard focus for this widget.
     *
     * @throws IllegalStateException if the widget is not attached to a manager
     */
    protected final void requestFocus() {
        requireContext().requestFocus(this);
    }

    /**
     * Captures pointer button events for this widget until the button is released.
     *
     * @param button button to capture
     * @throws NullPointerException if {@code button} is null
     * @throws IllegalStateException if the widget is not attached to a manager
     */
    protected final void capturePointer(MouseButton button) {
        requireContext().capturePointer(this, button);
    }

    /**
     * Releases a pointer capture owned by this widget.
     *
     * @param button captured button
     * @throws NullPointerException if {@code button} is null
     * @throws IllegalStateException if the widget is not attached to a manager
     */
    protected final void releasePointerCapture(MouseButton button) {
        requireContext().releasePointerCapture(this, button);
    }

    final void attach(UiContext newContext) {
        Objects.requireNonNull(newContext, "context");
        if (context == newContext) {
            return;
        }
        if (context != null) {
            detach();
        }
        context = newContext;
        resetCaches();
        try {
            if (bindings != null) {
                for (String name : List.copyOf(bindings.keySet())) {
                    WidgetBinding<?> binding = bindings.get(name);
                    if (binding != null) {
                        binding.connect();
                    }
                }
            }
            onAttached();
            for (Widget child : childSnapshot()) {
                if (child.parent == this && context == newContext) {
                    child.attach(newContext);
                }
            }
        } catch (RuntimeException | Error exception) {
            try {
                detach();
            } catch (RuntimeException | Error cleanupFailure) {
                if (cleanupFailure != exception) {
                    exception.addSuppressed(cleanupFailure);
                }
            }
            throw exception;
        }
    }

    final void detach() {
        if (detaching) {
            return;
        }
        detaching = true;
        Throwable failure = null;
        try {
            for (Widget child : childSnapshot()) {
                if (child.parent == this) {
                    try {
                        child.detach();
                    } catch (RuntimeException | Error exception) {
                        failure = recordFailure(failure, exception);
                    }
                }
            }
            if (context != null) {
                try {
                    onDetached();
                } catch (RuntimeException | Error exception) {
                    failure = recordFailure(failure, exception);
                }
            }
        } finally {
            context = null;
            resetCaches();
            detaching = false;
            if (bindings != null) {
                for (WidgetBinding<?> binding : List.copyOf(bindings.values())) {
                    try {
                        binding.disconnect();
                    } catch (RuntimeException | Error exception) {
                        failure = recordFailure(failure, exception);
                    }
                }
            }
        }
        if (failure != null) {
            rethrowFailure(failure);
        }
    }

    final void contextChanged() {
        resetCaches();
        if (context == null) {
            return;
        }
        UiContext owner = context;
        onContextChanged();
        for (Widget child : childSnapshot()) {
            if (context != owner) {
                break;
            }
            if (child.parent == this) {
                child.contextChanged();
            }
        }
    }

    private List<Widget> childSnapshot() {
        if (childSnapshot == null) {
            childSnapshot = List.copyOf(children);
        }
        return childSnapshot;
    }

    private boolean intersectsClip(Rect clip, float x, float y) {
        if (bounds.isEmpty()) {
            return true;
        }
        WidgetStyle resolvedStyle = style();
        float padding = resolvedStyle == null ? 1 : resolvedStyle.borderWidth() / 2 + 1;
        return x - padding < clip.right() && y - padding < clip.bottom()
                && (double) x + bounds.width() + padding > clip.x()
                && (double) y + bounds.height() + padding > clip.y();
    }

    /**
     * Updates visibility only when the requested value differs from the current one.
     *
     * @param widget widget to update
     * @param visible requested visibility
     */
    protected static void setVisibleIfChanged(Widget widget, boolean visible) {
        if (widget.isVisible() != visible) {
            widget.setVisible(visible);
        }
    }

    /**
     * Finds a widget by reference identity.
     *
     * @param widgets widgets to search
     * @param widget widget to find
     * @return the zero-based index, or -1 when the list does not contain the widget
     */
    protected static int indexOfIdentity(List<Widget> widgets, Widget widget) {
        for (int index = 0; index < widgets.size(); index++) {
            if (widgets.get(index) == widget) {
                return index;
            }
        }
        return -1;
    }

    /**
     * Accumulates a cleanup failure without hiding the original failure.
     *
     * @param failure failure collected so far, or null when this is the first one
     * @param exception newly observed cleanup failure
     * @return the first failure, with later failures added as suppressed exceptions
     */
    protected static RuntimeException recordFailure(RuntimeException failure, RuntimeException exception) {
        if (failure == null) {
            return exception;
        }
        if (failure != exception) {
            failure.addSuppressed(exception);
        }
        return failure;
    }

    static Throwable recordFailure(Throwable failure, Throwable exception) {
        if (failure == null) {
            return exception;
        }
        if (failure != exception) {
            failure.addSuppressed(exception);
        }
        return failure;
    }

    static void rethrowFailure(Throwable failure) {
        if (failure instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("Unexpected cleanup failure.", failure);
    }

    private void notifyStateChanged() {
        invalidateMeasure();
        if (context != null) {
            context.widgetStateChanged();
        }
    }

    private UiContext requireContext() {
        if (context == null) {
            throw new IllegalStateException("Widget is not attached to a widget manager.");
        }
        return context;
    }

    private static boolean isPositiveDimension(float value) {
        return value > 0 && (Float.isFinite(value) || value == Float.POSITIVE_INFINITY);
    }

    final void setParent(Widget parent) {
        this.parent = parent;
        resetInheritedLayout();
    }

    final void setHovered(boolean hovered) {
        this.hovered = hovered;
        invalidatePaint();
    }

    final void setPressed(boolean pressed) {
        this.pressed = pressed;
        invalidatePaint();
    }

    final void setFocused(boolean focused) {
        this.focused = focused;
        invalidatePaint();
    }
}
