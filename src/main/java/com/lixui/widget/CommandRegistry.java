package com.lixui.widget;

import com.lixui.input.event.KeyPressed;

import java.util.HashMap;
import java.util.Map;

/** Named actions and unique keyboard shortcuts scoped to one widget manager. */
public final class CommandRegistry {
    private final Map<String, Command> commands = new HashMap<>();

    CommandRegistry() {
    }

    /**
     * Registers an enabled command whose initial label is its identifier.
     *
     * @param id unique nonblank identifier
     * @param action callback invoked on activation
     * @return new command with no shortcut
     * @throws NullPointerException if either argument is null
     * @throws IllegalArgumentException if the identifier is blank or taken
     */
    public Command register(String id, Runnable action) {
        if (id.isBlank() || commands.containsKey(id)) {
            throw new IllegalArgumentException("Invalid or duplicate command: " + id);
        }
        Command command = new Command(this, id, action);
        commands.put(id, command);
        return command;
    }

    /**
     * Looks up a registered action.
     *
     * @param id command identifier
     * @return matching action or null if absent
     */
    public Command get(String id) {
        return commands.get(id);
    }

    /**
     * Removes a command, disabling linked controls and freeing its shortcut.
     *
     * @param id command identifier
     * @return true if the command existed
     */
    public boolean unregister(String id) {
        Command command = commands.remove(id);
        if (command == null) {
            return false;
        }
        command.unregister();
        return true;
    }

    void checkShortcut(Command owner, KeyChord shortcut) {
        if (shortcut != null) {
            for (Command command : commands.values()) {
                if (owner != command && shortcut.equals(command.state().get().shortcut())) {
                    throw new IllegalArgumentException("Shortcut already assigned to " + command.id());
                }
            }
        }
    }

    boolean handle(KeyPressed press) {
        if (press.repeat()) {
            return false;
        }
        for (Command command : commands.values()) {
            Command.State state = command.state().get();
            KeyChord chord = state.shortcut();
            if (state.enabled() && chord != null && chord.key() == press.key()
                    && chord.modifiers().equals(press.modifiers())) {
                command.run();
                return true;
            }
        }
        return false;
    }
}
