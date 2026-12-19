package com.lixui.widget;

import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.widget.control.Keybind;

import java.util.Objects;

/**
 * An exact keyboard shortcut, independent of the windowing backend.
 *
 * @param key primary keyboard key
 * @param modifiers required modifier state
 */
public record KeyChord(Key key, Modifiers modifiers) {
    /**
     * Creates a shortcut matching exactly the supplied modifiers.
     *
     * @param key primary keyboard key
     * @param modifiers required modifier state
     * @throws NullPointerException if either argument is null
     * @throws IllegalArgumentException if the key is unknown
     */
    public KeyChord {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(modifiers, "modifiers");
        if (key == Key.UNKNOWN) {
            throw new IllegalArgumentException("Unknown keys cannot trigger shortcuts.");
        }
    }

    /**
     * Creates a shortcut requiring only Control.
     *
     * @param key primary keyboard key
     * @return matching shortcut
     * @throws NullPointerException if the key is null
     * @throws IllegalArgumentException if the key is unknown
     */
    public static KeyChord ctrl(Key key) {
        return new KeyChord(key, new Modifiers(false, true, false, false));
    }

    /**
     * Formats this shortcut like the key binding editor.
     *
     * @return display label for a menu
     */
    @Override
    public String toString() {
        return Keybind.format(key, modifiers);
    }
}
