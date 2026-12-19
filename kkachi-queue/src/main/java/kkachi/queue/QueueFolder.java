package kkachi.queue;

import java.util.Locale;

/** Folders that hold envelope files; an envelope's folder is its state (spec section 8.1). */
public enum QueueFolder {
    INCOMING, ACTIVE, DEFERRED;

    /** Directory name under the queue directory. */
    public String dirName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
