package kkachi.queue;

/** What {@link QueueStore#recover()} cleaned up (spec section 8.6). */
public record RecoveryReport(int recovered, int tmpRemoved, int orphanBodiesRemoved) {}
