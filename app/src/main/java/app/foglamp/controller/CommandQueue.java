package app.foglamp.controller;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Gets commands to one lamp, one at a time, and sends them again when they don't arrive.
 *
 * A command is finished when the lamp answers it. If the phone refuses the write, the write
 * fails, or a lamp that normally answers stays quiet, the same command is sent again. A newer
 * command of the same type replaces an older one that hasn't finished, so the lamp always ends
 * up on the latest setting. Every command sets a complete state, so repeating one is safe.
 *
 * Pure Java so it can be unit-tested off-device. Call it from one thread only.
 */
final class CommandQueue {

    interface Link {
        /** Hands a packet to Bluetooth. False means it was not accepted, for example because it is busy. */
        boolean write(byte[] packet);

        void after(long ms, Runnable r);

        void log(String line);

        /** At least one command got through on this connection. */
        void onDelivered();

        /** Nothing gets through any more: the connection has to be made again. */
        void onStalled(String reason);
    }

    static final int MAX_ATTEMPTS = 5;
    static final long RETRY_MS = 120, WRITE_TIMEOUT_MS = 5000, REPLY_TIMEOUT_MS = 700, FIRST_REPLY_TIMEOUT_MS = 400;

    private enum Phase { CLOSED, IDLE, WRITING, WAITING_REPLY, WAITING_RETRY }

    private final Link link;
    private final Map<Integer, byte[]> pending = new LinkedHashMap<>();
    /** Command types this lamp has answered on this connection, so a missing answer means trouble. */
    private final Set<Integer> answers = new HashSet<>();
    private Phase phase = Phase.CLOSED;
    private int command, attempts, token;
    private byte[] packet;
    private boolean replied;

    CommandQueue(Link link) { this.link = link; }

    /** Starts sending. Commands added earlier wait until this is called. */
    void open() {
        if (phase != Phase.CLOSED) return;
        phase = Phase.IDLE;
        next();
    }

    /** Stops for good and forgets everything, because the connection is gone. */
    void close() {
        phase = Phase.CLOSED;
        token++;
        pending.clear();
    }

    boolean isIdle() { return pending.isEmpty() && (phase == Phase.IDLE || phase == Phase.CLOSED); }

    void add(byte[] encrypted) {
        pending.put(Protocol.commandOf(encrypted), encrypted);   // replaces an older one of the same type
        if (phase == Phase.IDLE) next();
    }

    /** The phone finished the write, successfully or not. */
    void onWritten(boolean ok, int status) {
        if (phase != Phase.WRITING) return;
        if (!ok) { retry("write failed (status " + status + ")", true); return; }
        link.onDelivered();
        if (replied) { finish(); return; }
        enter(Phase.WAITING_REPLY, answers.contains(command) ? REPLY_TIMEOUT_MS : FIRST_REPLY_TIMEOUT_MS, this::onNoReply);
    }

    /** The lamp answered a command. The answer can overtake the phone's own write confirmation. */
    void onReply(int cmd) {
        answers.add(cmd);
        if (cmd != command) return;
        if (phase == Phase.WRITING) replied = true;
        else if (phase == Phase.WAITING_REPLY || phase == Phase.WAITING_RETRY) finish();
    }

    private void onNoReply() {
        boolean expected = answers.contains(command);
        // A lamp that has never answered this type may simply not do so: try a light command once more, then move on.
        int limit = expected ? MAX_ATTEMPTS : command == Protocol.CMD_LIGHT ? 2 : 1;
        if (attempts < limit) { retry("no answer from the lamp", false); return; }
        if (expected) link.log("command " + command + " not confirmed by the lamp");
        answers.remove(command);
        finish();
    }

    private void retry(String why, boolean linkTrouble) {
        if (attempts >= MAX_ATTEMPTS) {
            if (linkTrouble) link.onStalled(why);
            else finish();
            return;
        }
        link.log(why + ", sending again");
        enter(Phase.WAITING_RETRY, RETRY_MS * attempts, this::send);
    }

    private void next() {
        if (pending.isEmpty()) return;
        command = pending.keySet().iterator().next();
        packet = pending.remove(command);
        attempts = 0;
        send();
    }

    private void send() {
        byte[] newer = pending.remove(command);
        if (newer != null) {
            packet = newer;
            attempts = 0;   // the new setting gets its full number of tries
        }
        attempts++;
        replied = false;
        enter(Phase.WRITING, WRITE_TIMEOUT_MS, () -> link.onStalled("the lamp stopped responding"));
        if (!link.write(packet)) retry("write not accepted", true);
    }

    private void finish() {
        phase = Phase.IDLE;
        token++;
        next();
    }

    private void enter(Phase p, long timeout, Runnable onTimeout) {
        phase = p;
        int t = ++token;
        link.after(timeout, () -> { if (token == t) onTimeout.run(); });
    }
}
