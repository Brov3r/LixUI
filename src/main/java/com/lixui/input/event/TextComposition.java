package com.lixui.input.event;

import java.util.Objects;

/**
 * An input method commits text and replaces the temporary preview at the selection.
 * Empty strings cancel the preview without editing the field.
 *
 * @param committed finalized text to insert once
 * @param preedit uncommitted text, excluded from history and change notifications
 * @param caret UTF-16 offset in the preview
 */
public record TextComposition(String committed, String preedit, int caret) implements InputEvent {
    /**
     * Creates an input method update.
     *
     * @param committed text accepted by the user
     * @param preedit current candidate text
     * @param caret UTF-16 offset at a code point boundary in the candidate
     * @throws NullPointerException if either string is null
     * @throws IllegalArgumentException if the caret lies outside the candidate or splits a surrogate pair
     */
    public TextComposition {
        Objects.requireNonNull(committed, "committed");
        Objects.requireNonNull(preedit, "preedit");
        if (caret < 0 || caret > preedit.length() || caret > 0 && caret < preedit.length()
                && Character.isSurrogatePair(preedit.charAt(caret - 1), preedit.charAt(caret))) {
            throw new IllegalArgumentException("Invalid composition caret.");
        }
    }
}
