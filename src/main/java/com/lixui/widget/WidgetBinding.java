package com.lixui.widget;

import com.lixui.Subscription;
import com.lixui.binding.ObservableValue;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Suspends model observation while a widget is detached and guards editor feedback. */
final class WidgetBinding<T> {
    private final ObservableValue<T> model;
    private final Consumer<? super T> display;
    private final Supplier<T> read;
    private final Consumer<T> write;
    private Subscription subscription;
    private boolean updating;

    WidgetBinding(ObservableValue<T> model, Consumer<? super T> display, Supplier<T> read, Consumer<T> write) {
        this.model = Objects.requireNonNull(model, "model");
        this.display = Objects.requireNonNull(display, "display");
        this.read = read;
        this.write = write;
    }

    void connect() {
        if (subscription == null) {
            subscription = model.subscribe(this::update);
            update(model.get());
        }
    }

    void disconnect() {
        if (subscription != null) {
            subscription.close();
            subscription = null;
        }
    }

    private void update(T next) {
        if (subscription == null || updating || read != null && Objects.equals(read.get(), next)) {
            return;
        }
        updating = true;
        try {
            display.accept(next);
        } finally {
            updating = false;
        }
    }

    void commit() {
        if (!updating && write != null && subscription != null) {
            write.accept(read.get());
        }
    }
}
