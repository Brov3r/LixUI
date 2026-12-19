package com.lixui.demo;

import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;

/** A measured frame interval for correlation with GC pauses and execution samples. */
@Name("com.lixui.StressFrame")
@Label("LixUI stress frame")
@StackTrace(false)
final class StressFrame extends Event {
    private int index;
    @Timespan
    private long waitNanos;
    @Timespan
    private long acquireNanos;
    @Timespan
    private long presentNanos;

    void finish(int frame, long wait, long acquire, long present) {
        end();
        index = frame;
        waitNanos = wait;
        acquireNanos = acquire;
        presentNanos = present;
        commit();
    }
}
