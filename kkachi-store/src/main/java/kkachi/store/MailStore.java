package kkachi.store;

import java.nio.file.Path;
import java.util.List;

/** Stores accepted mail. All-or-nothing across the recipients of one delivery. */
public interface MailStore {

    /**
     * Stores one copy per recipient.
     *
     * @return the final path of each copy, in recipient order
     * @throws MailStoreException if any copy failed; then no copy is visible
     */
    List<Path> deliver(Delivery delivery) throws MailStoreException;
}
