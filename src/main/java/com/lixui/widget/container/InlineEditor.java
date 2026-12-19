package com.lixui.widget.container;

import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.widget.control.Input;

/** Single-line editor shared by table cells and tree labels. */
abstract class InlineEditor extends Input {
    InlineEditor(String text) {
        super(text);
        setOnSubmit(() -> finish(true));
    }

    abstract void finish(boolean commit);

    /**
     * Cancels edits on Escape outside IME composition.
     *
     * @param key pressed key
     * @param modifiers active modifiers
     * @param repeat auto-repeat flag
     * @return true if the key was handled
     */
    @Override
    protected boolean onKeyPressed(Key key, Modifiers modifiers, boolean repeat) {
        if (key == Key.ESCAPE && !composing()) {
            finish(false);
            return true;
        }
        return super.onKeyPressed(key, modifiers, repeat);
    }

    /**
     * Commits the edit when focus leaves the field.
     *
     * @param focused true while receiving keyboard input
     */
    @Override
    protected void onFocusChanged(boolean focused) {
        super.onFocusChanged(focused);
        if (!focused) {
            finish(true);
        }
    }
}
