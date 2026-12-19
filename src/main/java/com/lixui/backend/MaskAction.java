package com.lixui.backend;

/**
 * Stencil operation required by a draw command.
 */
public enum MaskAction {
    /** Draws content normally. */
    DRAW,
    /** Writes the command to the stencil buffer and hides color. */
    PUSH,
    /** Removes the command from the stencil buffer and hides color. */
    POP,
    /** Restores several nested masks to the supplied parent reference in one pass. */
    RESTORE,
    /** Starts an independent top-level mask with a fresh stencil value. */
    REPLACE
}
