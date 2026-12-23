package app.foglamp.controller;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;

/** Runs the queue against a simulated lamp and a simulated clock. */
public class CommandQueueTest {

    private static final class Timer implements Comparable<Timer> {
        long at; int order; Runnable run;
        @Override public int compareTo(Timer o) { return at != o.at ? Long.compare(at, o.at) : Integer.compare(order, o.order); }
    }

    private static final class FakeLamp implements CommandQueue.Link {
        final PriorityQueue<Timer> timers = new PriorityQueue<>();
        final List<Integer> received = new ArrayList<>();
        final CommandQueue queue = new CommandQueue(this);
        long now;
        int order, writes, refuseWrites, failWrites, ignoreCommands, color = -1;
        boolean answers = true, hang, answerFirst;
        String stalled;

        @Override public boolean write(byte[] packet) {
            writes++;
            if (refuseWrites > 0) { refuseWrites--; return false; }
            if (hang) return true;
            boolean fail = failWrites > 0, ignore = ignoreCommands > 0;
            if (fail) failWrites--;
            else if (ignore) ignoreCommands--;
            byte[] d = Protocol.decrypt(packet);
            Runnable written = () -> queue.onWritten(!fail, fail ? 133 : 0);
            Runnable reply = () -> {
                if (fail || ignore) return;
                received.add(d[2] & 0xff);
                if (d[2] == Protocol.CMD_LIGHT) color = d[6] & 0xff;
                if (answers) queue.onReply(d[2] & 0xff);
            };
            after(answerFirst ? 40 : 20, written);
            after(answerFirst ? 20 : 40, reply);
            return true;
        }

        @Override public void after(long ms, Runnable r) {
            Timer t = new Timer();
            t.at = now + ms; t.order = order++; t.run = r;
            timers.add(t);
        }

        @Override public void log(String line) { }

        @Override public void onDelivered() { }

        @Override public void onStalled(String reason) { stalled = reason; queue.close(); }

        void run(long ms) {
            long end = now + ms;
            while (!timers.isEmpty() && timers.peek().at <= end) {
                Timer t = timers.poll();
                now = t.at;
                t.run.run();
            }
            now = end;
        }

        void light(int color) {
            Protocol.LightState s = new Protocol.LightState();
            s.color = color;
            queue.add(proto.light(s));
        }

        final Protocol proto = new Protocol();
    }

    private static FakeLamp connected() {
        FakeLamp f = new FakeLamp();
        f.queue.open();
        f.light(0);
        f.run(1000);
        assertEquals(0, f.color);
        assertEquals(1, f.writes);
        return f;
    }

    @Test
    public void commandsWaitUntilOpenedAndKeepTheirOrder() {
        FakeLamp f = new FakeLamp();
        f.queue.add(f.proto.password(""));
        f.light(5);
        f.queue.add(f.proto.getVoltage());
        assertEquals(0, f.writes);
        f.queue.open();
        f.run(1000);
        assertEquals(List.of(Protocol.CMD_PASSWORD, Protocol.CMD_LIGHT, Protocol.CMD_GET_VOLTAGE), f.received);
        assertTrue(f.queue.isIdle());
    }

    @Test
    public void refusedWriteIsSentAgain() {
        FakeLamp f = connected();
        f.refuseWrites = 2;
        f.light(7);
        f.run(2000);
        assertEquals(7, f.color);
        assertEquals(4, f.writes);
    }

    @Test
    public void failedWriteIsSentAgain() {
        FakeLamp f = connected();
        f.failWrites = 2;
        f.light(7);
        f.run(2000);
        assertEquals(7, f.color);
    }

    @Test
    public void unansweredCommandIsSentAgain() {
        FakeLamp f = connected();
        f.ignoreCommands = 2;
        f.light(7);
        f.run(3000);
        assertEquals(7, f.color);
        assertTrue(f.queue.isIdle());
    }

    @Test
    public void firstLightCommandIsSentAgainWhenIgnored() {
        FakeLamp f = new FakeLamp();
        f.queue.open();
        f.ignoreCommands = 1;
        f.light(7);
        f.run(1000);
        assertEquals(7, f.color);
    }

    @Test
    public void newerSettingReplacesOlderOnes() {
        FakeLamp f = connected();
        for (int c = 1; c <= 40; c++) f.light(c);
        f.run(1000);
        assertEquals(40, f.color);
        assertEquals(3, f.writes);   // the first one, then only the latest
    }

    @Test
    public void retrySendsTheNewestSetting() {
        FakeLamp f = connected();
        f.failWrites = 1;
        f.light(7);
        f.run(30);
        f.light(9);
        f.run(1000);
        assertEquals(9, f.color);
        assertEquals(List.of(0, 0), f.received);
    }

    @Test
    public void lampThatNeverAnswersStillGetsEverythingWithoutReconnecting() {
        FakeLamp f = new FakeLamp();
        f.answers = false;
        f.queue.open();
        f.queue.add(f.proto.password(""));
        for (int c = 0; c < 5; c++) { f.light(c); f.run(2000); assertEquals(c, f.color); }
        assertNull(f.stalled);
        assertTrue(f.queue.isIdle());
    }

    @Test
    public void lampThatStopsAnsweringIsNotRetriedForever() {
        FakeLamp f = connected();
        f.answers = false;
        f.light(7);
        f.run(20000);
        assertEquals(1 + CommandQueue.MAX_ATTEMPTS, f.writes);
        assertNull(f.stalled);
        assertTrue(f.queue.isIdle());
    }

    @Test
    public void stuckConnectionIsReported() {
        FakeLamp f = connected();
        f.hang = true;
        f.light(7);
        f.run(CommandQueue.WRITE_TIMEOUT_MS + 100);
        assertEquals("the lamp stopped responding", f.stalled);

        FakeLamp g = connected();
        g.refuseWrites = 1000;
        g.light(7);
        g.run(5000);
        assertEquals("write not accepted", g.stalled);
        assertEquals(1 + CommandQueue.MAX_ATTEMPTS, g.writes);
    }

    @Test
    public void answerMayArriveBeforeTheWriteConfirmation() {
        FakeLamp f = new FakeLamp();
        f.answerFirst = true;
        f.queue.open();
        f.light(3);
        f.run(1000);
        assertEquals(3, f.color);
        assertEquals(1, f.writes);
        assertTrue(f.queue.isIdle());
    }

    @Test
    public void nothingIsSentAfterClose() {
        FakeLamp f = connected();
        f.refuseWrites = 1;
        f.light(7);
        f.queue.close();
        f.run(10000);
        assertEquals(2, f.writes);
        assertTrue(f.queue.isIdle());
    }

    /** One write in three goes wrong in some way; the lamp must still end on the last setting. */
    @Test
    public void endsOnTheLastSettingOverABadConnection() {
        Random rnd = new Random(1);
        for (int round = 0; round < 500; round++) {
            FakeLamp f = connected();
            int last = 0;
            for (int i = 0; i < 20; i++) {
                int r = rnd.nextInt(9);
                if (r == 0) f.refuseWrites = 1;
                if (r == 1) f.failWrites = 1;
                if (r == 2) f.ignoreCommands = 1;
                last = 1 + rnd.nextInt(48);
                f.light(last);
                f.run(rnd.nextInt(300));
            }
            assertFalse("round " + round, f.color == -1);
            f.run(10000);
            assertEquals("round " + round, last, f.color);
            assertNull(f.stalled);
        }
    }
}
