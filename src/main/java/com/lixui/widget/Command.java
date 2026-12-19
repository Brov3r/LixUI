package com.lixui.widget;

import com.lixui.binding.ObservableValue;
import com.lixui.binding.Property;
import com.lixui.render.Texture;

import java.util.Objects;

/** A shared action with live presentation for buttons and menu items on the UI thread. */
public final class Command implements Runnable {
    /**
     * Current presentation of a command.
     *
     * @param label visible title
     * @param icon caller-owned texture or null
     * @param enabled whether execution is allowed
     * @param shortcut active shortcut or null
     */
    public record State(String label, Texture icon, boolean enabled, KeyChord shortcut) {
    }

    private final String id;
    private final Runnable action;
    private final Property<State> state;
    private final ObservableValue<State> view;
    private CommandRegistry owner;

    Command(CommandRegistry owner, String id, Runnable action) {
        this.owner = owner;
        this.id = id;
        this.action = Objects.requireNonNull(action, "action");
        state = Property.of(new State(id, null, true, null));
        view = state.map(value -> value);
    }

    /**
     * Identifies this action independently of its label.
     *
     * @return unique name within the registry
     */
    public String id() {
        return id;
    }

    /**
     * Exposes presentation changes to custom controls.
     *
     * @return current and future command states
     */
    public ObservableValue<State> state() {
        return view;
    }

    /**
     * Replaces the visible title.
     *
     * @param label text shown by linked controls
     * @throws NullPointerException if the label is null
     */
    public void setLabel(String label) {
        State s = state.get();
        state.set(new State(Objects.requireNonNull(label), s.icon(), s.enabled(), s.shortcut()));
    }

    /**
     * Replaces the shared icon without transferring ownership.
     *
     * @param icon texture or null to clear it
     */
    public void setIcon(Texture icon) {
        State s = state.get();
        state.set(new State(s.label(), icon, s.enabled(), s.shortcut()));
    }

    /**
     * Controls execution through every linked control and shortcut.
     *
     * @param enabled true to allow execution
     */
    public void setEnabled(boolean enabled) {
        State s = state.get();
        state.set(new State(s.label(), s.icon(), owner != null && enabled, s.shortcut()));
    }

    /**
     * Changes the exact key combination used to trigger the action.
     *
     * @param shortcut combination or null to remove it
     * @throws IllegalArgumentException if another command owns this shortcut
     * @throws IllegalStateException if the command has been unregistered
     */
    public void setShortcut(KeyChord shortcut) {
        if (owner == null) {
            throw new IllegalStateException("Command is no longer registered.");
        }
        owner.checkShortcut(this, shortcut);
        State s = state.get();
        state.set(new State(s.label(), s.icon(), s.enabled(), shortcut));
    }

    void unregister() {
        owner = null;
        State s = state.get();
        state.set(new State(s.label(), s.icon(), false, null));
    }

    /** Executes the action once if enabled and registered. */
    @Override
    public void run() {
        if (owner != null && state.get().enabled()) {
            action.run();
        }
    }
}
