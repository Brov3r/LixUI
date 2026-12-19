package com.lixui.widget.control;

import com.lixui.Subscription;
import com.lixui.widget.Command;
import com.lixui.widget.Panel;
import com.lixui.widget.FrameInfo;
import com.lixui.widget.LayoutConstraints;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Size;
import com.lixui.graphics.Color;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.platform.Cursor;
import com.lixui.render.ImageStyle;
import com.lixui.render.RenderManager;
import com.lixui.render.Texture;
import com.lixui.text.Font;
import com.lixui.text.HorizontalAlignment;
import com.lixui.text.TextStyle;
import com.lixui.text.VerticalAlignment;
import com.lixui.theme.WidgetState;
import com.lixui.theme.WidgetStyle;

import java.util.Objects;

/**
 * A focusable text and icon button with state-aware surface colors and an activation callback.
 * The button activates on a completed pointer click, on Enter, or on Space release while focused.
 * Its default style is the context control style; use {@link #setStyle(WidgetStyle)} to assign a
 * primary or custom style.
 * An optional sound player callback is invoked before the action; the widget does not play audio
 * itself.
 */
public class Button extends Panel {
    private static final TextStyle CENTERED = TextStyle.of(
            HorizontalAlignment.CENTER, VerticalAlignment.CENTER);
    private static final TextStyle LEADING = TextStyle.of(
            HorizontalAlignment.LEFT, VerticalAlignment.CENTER);
    private static final float DEFAULT_ICON_SIZE = 20;
    private static final float ICON_GAP = 8;

    private String text;
    private Runnable action;
    private Subscription commandBinding;
    private Command.State localState;
    private Runnable localAction;
    private Texture icon;
    private float iconSize = DEFAULT_ICON_SIZE;
    private ImageStyle iconStyle = ImageStyle.ICON;
    private Color iconTint;
    private Color iconHoverTint;
    private Color iconPressedTint;
    private Color iconDisabledTint;
    private boolean spacePressed;

    /**
     * Creates a button with an empty label.
     */
    public Button() {
        this("");
    }

    /**
     * Creates a button with a text label.
     *
     * @param text button label
     * @throws NullPointerException if {@code text} is null
     */
    public Button(String text) {
        this.text = Objects.requireNonNull(text, "text");
        setFocusable(true);
    }

    /**
     * Returns the button label.
     *
     * @return the current label
     */
    public final String text() {
        return text;
    }

    /**
     * Replaces the button label.
     *
     * @param text new label
     * @throws NullPointerException if {@code text} is null
     */
    public final void setText(String text) {
        if (!this.text.equals(Objects.requireNonNull(text, "text"))) {
            this.text = text;
            invalidateMeasure();
        }
    }

    /**
     * Returns the action invoked when the button activates.
     *
     * @return the action, or null when no action is assigned
     */
    public final Runnable action() {
        return action;
    }

    /**
     * Replaces the action invoked when the button activates.
     *
     * @param action action to run, or null to clear it
     */
    public final void setOnAction(Runnable action) {
        setCommand(null);
        this.action = action;
    }

    /**
     * Follows a command's title, icon and availability. Removing the command restores
     * the previous presentation and action. Setting a local action also removes the command.
     *
     * @param command shared action or null to restore the local button
     */
    public final void setCommand(Command command) {
        if (commandBinding != null) {
            commandBinding.close();
            commandBinding = null;
            action = localAction;
            applyState(localState);
            localState = null;
            localAction = null;
        }
        if (command != null) {
            localState = new Command.State(text, icon, isEnabled(), null);
            localAction = action;
            action = command;
            commandBinding = bind("command", command.state(), this::applyState);
        }
    }

    private void applyState(Command.State state) {
        setText(state.label());
        setIcon(state.icon());
        setEnabled(state.enabled());
    }

    /**
     * Returns the icon texture.
     *
     * @return the icon texture, or null when the button has no icon
     */
    public final Texture icon() {
        return icon;
    }

    /**
     * Assigns a caller-owned icon texture drawn at the configured icon size.
     *
     * @param icon icon texture, or null to clear it
     */
    public final void setIcon(Texture icon) {
        if (this.icon != icon) {
            this.icon = icon;
            invalidateMeasure();
        }
    }

    /**
     * Returns the icon edge length in logical UI units.
     *
     * @return the square icon size
     */
    public final float iconSize() {
        return iconSize;
    }

    /**
     * Assigns the square icon edge length.
     *
     * @param iconSize positive edge length in logical UI units
     * @throws IllegalArgumentException if the size is not positive or is non-finite
     */
    public final void setIconSize(float iconSize) {
        if (!Float.isFinite(iconSize) || iconSize <= 0) {
            throw new IllegalArgumentException("Icon size must be finite and positive.");
        }
        this.iconSize = iconSize;
        invalidateMeasure();
    }

    /**
     * Returns the explicit icon tint.
     *
     * @return the icon tint, or null when the state text color is used
     */
    public final Color iconTint() {
        return iconTint;
    }

    /**
     * Assigns an explicit icon tint.
     * When no tint is assigned, the icon uses the state-aware style text color.
     *
     * @param iconTint straight-alpha icon tint, or null to use the style text color
     */
    public final void setIconTint(Color iconTint) {
        this.iconTint = iconTint;
        this.iconHoverTint = null;
        this.iconPressedTint = null;
        this.iconDisabledTint = null;
        invalidatePaint();
    }

    /**
     * Assigns state-aware icon tints.
     * Null state tints fall back to the normal tint, then to the style text color.
     *
     * @param normal idle tint, or null to use the style text color
     * @param hovered hover tint, or null to fall back to the normal tint
     * @param pressed pressed tint, or null to fall back to the normal tint
     * @param disabled disabled tint, or null to use the style text color
     */
    public final void setIconTint(Color normal, Color hovered, Color pressed, Color disabled) {
        iconTint = normal;
        iconHoverTint = hovered;
        iconPressedTint = pressed;
        iconDisabledTint = disabled;
        invalidatePaint();
    }

    /**
     * Returns how the icon is fitted into its square slot.
     *
     * @return the icon placement style
     */
    public final ImageStyle iconStyle() {
        return iconStyle;
    }

    /**
     * Assigns how the icon is fitted into its square slot.
     * The default preserves the icon aspect ratio and centers it.
     *
     * @param iconStyle icon placement style
     * @throws NullPointerException if {@code iconStyle} is null
     */
    public final void setIconStyle(ImageStyle iconStyle) {
        this.iconStyle = Objects.requireNonNull(iconStyle, "iconStyle");
        invalidatePaint();
    }

    /**
     * Activates the button and runs its sound and action callbacks when the button is enabled.
     */
    public final void click() {
        if (!isEnabled()) {
            return;
        }
        playSound();
        if (action != null) {
            action.run();
        }
    }

    /**
     * Requests the pointer cursor for the button.
     *
     * @return the pointer cursor
     */
    @Override
    public Cursor cursor() {
        return Cursor.POINTER;
    }

    /**
     * Returns the control style from the current UI context.
     *
     * @return the context control style, or null when the button is not attached
     */
    @Override
    protected WidgetStyle defaultStyle() {
        return context() == null ? null : context().theme().controlStyle();
    }

    /**
     * Uses the local style or the context control style instead of an inherited panel style.
     *
     * @return the resolved button surface style, or null when the button is not attached
     */
    @Override
    protected WidgetStyle surfaceStyle() {
        return hasLocalStyle() ? style() : defaultStyle();
    }

    /**
     * Returns the horizontal space reserved to the right of the icon and label.
     * The slot is excluded from content centering and added to the measured width.
     * The default reserves no space.
     *
     * @return the trailing slot width in logical UI units
     */
    protected float trailingSlotWidth() {
        return 0;
    }

    /**
     * Measures the icon and label with the active style padding.
     * An empty label still reserves the horizontal and vertical padding.
     *
     * @param constraints available and required dimensions
     * @return the natural button size
     */
    @Override
    protected Size onMeasure(LayoutConstraints constraints) {
        WidgetStyle style = surfaceStyle();
        Font font = font();
        if (style == null) {
            return super.onMeasure(constraints);
        }
        float contentWidth = 0;
        float contentHeight = 0;
        if (font != null && !text.isEmpty()) {
            Size textSize = font.measure(text);
            contentWidth = textSize.width();
            contentHeight = textSize.height();
        }
        if (icon != null) {
            contentWidth += (font != null && !text.isEmpty() ? ICON_GAP : 0) + iconSize;
            contentHeight = Math.max(contentHeight, iconSize);
        }
        float padding = style.padding();
        return new Size(contentWidth + padding * 2 + trailingSlotWidth(),
                contentHeight + padding * 2);
    }

    /**
     * Paints the button surface, icon and label.
     *
     * @param renderer drawing manager for the current frame
     * @param frame timing information for the current frame
     */
    @Override
    protected void onDraw(RenderManager renderer, FrameInfo frame) {
        if (localBounds().isEmpty()) {
            return;
        }
        super.onDraw(renderer, frame);
        drawForeground(renderer, frame);
    }

    /**
     * Paints the icon and label over the button surface.
     * Subclasses override this method to insert their own layers between the surface and the
     * content, keeping the label and icon on top.
     *
     * @param renderer drawing manager for the current frame
     * @param frame timing information for the current frame
     */
    protected void drawForeground(RenderManager renderer, FrameInfo frame) {
        WidgetStyle style = surfaceStyle();
        if (style == null) {
            return;
        }
        Font font = font();
        boolean hasText = font != null && !text.isEmpty();
        if (!hasText && icon == null) {
            return;
        }
        float centerX = (localBounds().width() - trailingSlotWidth()) / 2;
        float centerY = localBounds().height() / 2;
        if (icon == null) {
            renderer.text(font, text, centerX, centerY, style.text(state()), CENTERED);
            return;
        }
        Size textSize = hasText ? font.measure(text) : new Size(0, 0);
        float contentWidth = iconSize + (hasText ? ICON_GAP + textSize.width() : 0);
        float contentX = centerX - contentWidth / 2;
        Color tint = iconColor(state(), style);
        renderer.icon(icon, new Rect(contentX, centerY - iconSize / 2, iconSize, iconSize), iconStyle, tint);
        if (hasText) {
            renderer.text(font, text, contentX + iconSize + ICON_GAP,
                    centerY, style.text(state()), LEADING);
        }
    }

    private Color iconColor(WidgetState state, WidgetStyle style) {
        Color tint = switch (state) {
            case HOVERED -> iconHoverTint;
            case PRESSED -> iconPressedTint;
            case DISABLED -> iconDisabledTint;
            default -> iconTint;
        };
        if (tint != null) {
            return tint;
        }
        if (state != WidgetState.DISABLED && iconTint != null) {
            return iconTint;
        }
        return style.text(state);
    }

    /**
     * Activates the button on a completed pointer click.
     *
     * @param x horizontal pointer position relative to the widget
     * @param y vertical pointer position relative to the widget
     * @param button clicked button
     * @param modifiers active modifiers
     * @return true when the click is consumed
     */
    @Override
    protected boolean onClick(float x, float y, MouseButton button, Modifiers modifiers) {
        if (button != MouseButton.LEFT) {
            return false;
        }
        click();
        return true;
    }

    /**
     * Activates the button on the second click of a double click.
     *
     * @param x horizontal pointer position relative to the widget
     * @param y vertical pointer position relative to the widget
     * @param button clicked button
     * @param modifiers active modifiers
     * @return true when the double click is consumed
     */
    @Override
    protected boolean onDoubleClick(float x, float y, MouseButton button, Modifiers modifiers) {
        if (button != MouseButton.LEFT) {
            return false;
        }
        click();
        return true;
    }

    /**
     * Activates the button on Enter and remembers Space until its release.
     *
     * @param key pressed key
     * @param modifiers active modifiers
     * @param repeat whether this is a key repeat
     * @return true when the key is consumed
     */
    @Override
    protected boolean onKeyPressed(Key key, Modifiers modifiers, boolean repeat) {
        if (key == Key.ENTER || key == Key.KEYPAD_ENTER) {
            if (!repeat) {
                click();
            }
            return true;
        }
        if (key == Key.SPACE) {
            if (!repeat) {
                spacePressed = true;
            }
            return true;
        }
        return false;
    }

    /**
     * Activates the button when Space is released.
     *
     * @param key released key
     * @param modifiers active modifiers
     * @return true when the key is consumed
     */
    @Override
    protected boolean onKeyReleased(Key key, Modifiers modifiers) {
        if (key != Key.SPACE) {
            return false;
        }
        boolean activate = spacePressed;
        spacePressed = false;
        if (activate) {
            click();
        }
        return true;
    }

    /**
     * Cancels a pending Space activation on window deactivation.
     */
    @Override
    protected void onWindowFocusLost() {
        spacePressed = false;
    }

    /**
     * Cancels a pending Space activation when focus is lost.
     *
     * @param focused whether this widget gained focus
     */
    @Override
    protected void onFocusChanged(boolean focused) {
        if (!focused) {
            spacePressed = false;
        }
    }
}
