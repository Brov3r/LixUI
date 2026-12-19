package com.lixui.backend;

import com.lixui.geometry.Rect;
import com.lixui.render.Texture;

import java.util.ArrayList;
import java.util.List;

/** Maps deeply nested masks onto an eight-bit stencil without changing the order of color draws. */
final class DeepMaskStack<T extends Texture> {
    private static final int HIGH_BIT = 0x80;
    private final List<DrawBatch<T>> active = new ArrayList<>();
    private final List<DrawBatch<T>> compact = new ArrayList<>();
    private int reference;

    DeepMaskStack(Rect screen, T white, int quad) {
        // At depth 128 only the intersection has bit 7 set. Clearing lower bits from
        // low to high makes each selected bit the lowest set bit, so a masked decrement
        // clears exactly that bit. The last decrement maps 128 to 1 and leaves 0 alone.
        for (int bit = 1; bit < HIGH_BIT; bit <<= 1) {
            compact.add(new DrawBatch<>(quad, 6, screen, white, bit, bit, MaskAction.POP, null, 0));
        }
        compact.add(new DrawBatch<>(quad, 6, screen, white, HIGH_BIT, HIGH_BIT | 1, MaskAction.POP, null, 0));
    }

    void remap(List<DrawBatch<T>> batches) {
        List<DrawBatch<T>> original = List.copyOf(batches);
        batches.clear();
        for (DrawBatch<T> batch : original) {
            if (batch.action() == MaskAction.POP) {
                active.removeLast();
                if (reference > 0) {
                    batches.add(atReference(batch));
                    reference--;
                }
                continue;
            }
            // Popping a compacted intersection leaves an empty stencil. Replay only
            // surviving parents, and only if another operation needs their coverage.
            if (reference == 0) {
                for (DrawBatch<T> parent : active) {
                    push(parent, batches);
                }
            }
            if (batch.action() == MaskAction.PUSH) {
                active.add(batch);
                push(batch, batches);
            } else {
                batches.add(atReference(batch));
            }
        }
    }

    private void push(DrawBatch<T> batch, List<DrawBatch<T>> batches) {
        if (reference == HIGH_BIT) {
            batches.addAll(compact);
            reference = 1;
        }
        batches.add(atReference(batch));
        reference++;
    }

    private DrawBatch<T> atReference(DrawBatch<T> batch) {
        return new DrawBatch<>(batch.firstVertex(), batch.vertexCount(), batch.clip(), batch.texture(),
                reference, DrawBatch.FULL_STENCIL, batch.action(), batch.paint(), batch.firstStop(),
                batch.instanced(), batch.blur());
    }
}
