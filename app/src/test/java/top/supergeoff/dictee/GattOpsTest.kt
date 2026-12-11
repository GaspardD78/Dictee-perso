package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Une opération GATT n'est terminée que par le rappel de son propre type : un second rappel de MTU ne termine pas la découverte des services. */
class GattOpsTest {
    @Test fun aCallbackOfTheSameKindCompletesTheOperation() {
        val ops = GattOps()
        val pending = ops.begin(GattOpKind.SERVICES)
        assertTrue(ops.complete(GattOpKind.SERVICES, 0))
        assertTrue(pending.isCompleted)
        assertEquals(0, pending.getCompleted())
    }

    @Test fun aCallbackOfAnotherKindIsIgnored() {
        val ops = GattOps()
        val pending = ops.begin(GattOpKind.SERVICES)
        assertFalse(ops.complete(GattOpKind.MTU, 0))
        assertFalse(pending.isCompleted)
        assertTrue(ops.complete(GattOpKind.SERVICES, 0))
    }

    @Test fun aCallbackWithoutAnOperationIsIgnored() = assertFalse(GattOps().complete(GattOpKind.MTU, 0))

    @Test fun anOperationCompletesOnlyOnce() {
        val ops = GattOps()
        ops.begin(GattOpKind.WRITE)
        assertTrue(ops.complete(GattOpKind.WRITE, 0))
        assertFalse(ops.complete(GattOpKind.WRITE, 0))
    }

    @Test fun aLostLinkCompletesWhateverIsPendingWithMinusOne() {
        val ops = GattOps()
        val pending = ops.begin(GattOpKind.DESCRIPTOR)
        ops.abort()
        assertEquals(-1, pending.getCompleted())
        ops.abort()
    }

    @Test fun aNewOperationReplacesTheFinishedOne() {
        val ops = GattOps()
        ops.begin(GattOpKind.MTU)
        ops.complete(GattOpKind.MTU, 0)
        val next = ops.begin(GattOpKind.SERVICES)
        assertFalse(ops.complete(GattOpKind.MTU, 0))
        assertFalse(next.isCompleted)
    }

    @Test fun clearingForgetsTheOperationAfterATimeout() {
        val ops = GattOps()
        val pending = ops.begin(GattOpKind.MTU)
        ops.clear(pending)
        assertFalse(ops.complete(GattOpKind.MTU, 0))
    }
}
