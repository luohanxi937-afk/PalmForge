package app.pforge.app.codex.protocol;

import org.junit.Assert;
import org.junit.Test;

public class RequestLedgerTest {

    @Test
    public void acceptedRequestReturnsRegisteredContext() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(10, "model/list", 3, 8L);

        RequestLedger.TakeResult result = ledger.take(10, 3, 8L, false);

        Assert.assertEquals(RequestLedger.Status.ACCEPTED, result.getStatus());
        Assert.assertTrue(result.isAccepted());
        Assert.assertNotNull(result.getRequest());
        Assert.assertEquals(10, result.getRequest().getId());
        Assert.assertEquals("model/list", result.getRequest().getAction());
        Assert.assertEquals(3, result.getRequest().getServerGeneration());
        Assert.assertEquals(8L, result.getRequest().getSelectionEpoch());
    }

    @Test
    public void lateResumeAIsStaleAfterSelectingB() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(20, "thread/resume|A", 4, 1L);
        ledger.register(21, "thread/resume|B", 4, 2L);

        RequestLedger.TakeResult b = ledger.take(21, 4, 2L, true);
        RequestLedger.TakeResult lateA = ledger.take(20, 4, 2L, true);

        Assert.assertEquals(RequestLedger.Status.ACCEPTED, b.getStatus());
        Assert.assertEquals("thread/resume|B", b.getRequest().getAction());
        Assert.assertEquals(RequestLedger.Status.STALE_SELECTION, lateA.getStatus());
        Assert.assertEquals("thread/resume|A", lateA.getRequest().getAction());
    }

    @Test
    public void earlyResumeAIsStaleWhileResumeBRemainsAccepted() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(30, "thread/resume|A", 4, 1L);
        ledger.register(31, "thread/resume|B", 4, 2L);

        RequestLedger.TakeResult earlyA = ledger.take(30, 4, 2L, true);
        RequestLedger.TakeResult b = ledger.take(31, 4, 2L, true);

        Assert.assertEquals(RequestLedger.Status.STALE_SELECTION, earlyA.getStatus());
        Assert.assertEquals(RequestLedger.Status.ACCEPTED, b.getStatus());
    }

    @Test
    public void registeredScopeAutomaticallyRejectsOldSelection() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(35, "thread/resume", 4, 1L, true);

        RequestLedger.TakeResult result = ledger.take(35, 4, 2L);

        Assert.assertEquals(RequestLedger.Status.STALE_SELECTION, result.getStatus());
        Assert.assertTrue(result.getRequest().isSelectionScoped());
    }

    @Test
    public void responseFromOldTransportIsStaleGeneration() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(40, "turn/start", 5, 9L);

        RequestLedger.TakeResult result = ledger.take(40, 6, 9L, true);

        Assert.assertEquals(RequestLedger.Status.STALE_GENERATION, result.getStatus());
        Assert.assertEquals(5, result.getRequest().getServerGeneration());
    }

    @Test
    public void unknownResponseIsUnknown() {
        RequestLedger.TakeResult result = new RequestLedger().take(50, 1, 1L, true);

        Assert.assertEquals(RequestLedger.Status.UNKNOWN, result.getStatus());
        Assert.assertNull(result.getRequest());
    }

    @Test
    public void cancelledRequestBecomesUnknown() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(60, "thread/list", 2, 4L);

        Assert.assertTrue(ledger.cancel(60));
        Assert.assertFalse(ledger.cancel(60));
        Assert.assertEquals(RequestLedger.Status.UNKNOWN, ledger.take(60, 2, 4L, false).getStatus());
    }

    @Test
    public void repeatedTakeIsUnknown() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(70, "turn/interrupt", 7, 12L);

        Assert.assertEquals(RequestLedger.Status.ACCEPTED, ledger.take(70, 7, 12L, true).getStatus());
        Assert.assertEquals(RequestLedger.Status.UNKNOWN, ledger.take(70, 7, 12L, true).getStatus());
    }

    @Test
    public void unscopedRequestIgnoresSelectionChanges() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(80, "model/list", 8, 3L);

        RequestLedger.TakeResult result = ledger.take(80, 8, 99L, false);

        Assert.assertEquals(RequestLedger.Status.ACCEPTED, result.getStatus());
    }

    @Test
    public void invalidateGenerationOnlyCancelsMatchingRequests() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(90, "thread/list", 9, 1L);
        ledger.register(91, "thread/list", 10, 1L);

        Assert.assertEquals(1, ledger.invalidateGeneration(9));
        Assert.assertEquals(RequestLedger.Status.UNKNOWN, ledger.take(90, 10, 1L, false).getStatus());
        Assert.assertEquals(RequestLedger.Status.ACCEPTED, ledger.take(91, 10, 1L, false).getStatus());
    }

    @Test
    public void invalidateGenerationWithoutArgumentCancelsAllRequests() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(100, "thread/list", 10, 1L);
        ledger.register(101, "model/list", 10, 1L);

        Assert.assertEquals(2, ledger.invalidateGeneration());
        Assert.assertEquals(RequestLedger.Status.UNKNOWN, ledger.take(100, 10, 1L, false).getStatus());
        Assert.assertEquals(RequestLedger.Status.UNKNOWN, ledger.take(101, 10, 1L, false).getStatus());
    }

    @Test
    public void findsPendingActionWithinGeneration() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(110, "thread/start", 11, 2L, true);

        Assert.assertTrue(ledger.hasAction("thread/start", 11));
        Assert.assertFalse(ledger.hasAction("thread/start", 12));
        ledger.take(110, 11, 2L);
        Assert.assertFalse(ledger.hasAction("thread/start", 11));
    }

    @Test
    public void scopesPendingResumeChecksToTheSelectedThreadEpoch() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(111, "thread/resume", 11, 7L, true);

        Assert.assertTrue(ledger.hasAction("thread/resume", 11, 7L));
        Assert.assertFalse(ledger.hasAction("thread/resume", 11, 8L));
        Assert.assertFalse(ledger.hasAction("thread/resume", 12, 7L));
    }

    @Test
    public void findsPendingTurnStartByClientMessagePrefixWithinCurrentScope() {
        RequestLedger ledger = new RequestLedger();
        ledger.register(120, "turn/start|android-message-a", 12, 9L, true);
        ledger.register(121, "turn/start|android-message-b", 12, 9L, true);
        ledger.register(122, "turn/start|android-message-c", 12, 10L, true);
        ledger.register(123, "turn/start|android-message-c", 13, 9L, true);

        Assert.assertTrue(ledger.hasActionPrefix("turn/start|android-message-a", 12, 9L));
        Assert.assertFalse(ledger.hasActionPrefix("turn/start|android-message-c", 12, 9L));
        Assert.assertFalse(ledger.hasActionPrefix("turn/start|android-message-a", 12, 10L));
        Assert.assertFalse(ledger.hasActionPrefix("turn/start|android-message-a", 13, 9L));
    }
}
