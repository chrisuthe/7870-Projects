package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleStateTest {
    private fun connectedWith(id: Int) = VehicleState().also { it.onConnected(); it.onValue(7, 1000, intArrayOf(id)) }
    private fun VehicleState.v(code: Int, x: Int, module: Int = 7) = onValue(module, code, intArrayOf(x))

    @Test fun `zero after an id change is not live`() {
        val s = connectedWith(1507707); s.v(21, 3); assertEquals(3, s.live(21))
        s.v(1000, 1573243); s.v(21, 0)
        assertNull(s.live(21)); assertEquals(0, s.value(21))
    }

    @Test fun `non-zero after an id change is live`() {
        val s = connectedWith(1507707); s.v(1000, 1573243); s.v(21, 4)
        assertEquals(4, s.live(21))
    }

    @Test fun `a change to zero is live`() {
        val s = connectedWith(1507707); s.v(21, 3); s.v(21, 0)
        assertEquals(0, s.live(21))
    }

    @Test fun `a first zero then a different value is live`() {
        val s = connectedWith(1507707); s.v(21, 0); assertNull(s.live(21)); s.v(21, 2)
        assertEquals(2, s.live(21))
    }

    @Test fun `repeated zero stays not live`() {
        val s = connectedWith(1507707); s.v(21, 0); s.v(21, 0)
        assertNull(s.live(21))
    }

    @Test fun `once live it stays live whatever the value`() {
        val s = connectedWith(1507707); s.v(21, 3); s.v(21, 3); s.v(21, 0); s.v(21, 0)
        assertEquals(0, s.live(21))
    }

    @Test fun `an id change forgets module 7 values but code 1000 keeps its new value`() {
        val s = connectedWith(1507707); s.v(21, 3); s.v(22, 5)
        s.v(1000, 1573243)
        assertNull(s.value(21)); assertNull(s.live(22)); assertEquals(1573243, s.value(1000))
        assertEquals(1573243, s.id)
    }

    @Test fun `ids of zero or below are ignored`() {
        val s = VehicleState(); s.onConnected(); s.v(1000, 0); s.v(1000, -1)
        assertNull(s.id); assertNull(s.originalId); assertNull(s.value(1000)); assertEquals(1, s.epoch)
    }

    @Test fun `original id is the first valid one and never moves`() {
        val s = VehicleState(); s.onConnected(); s.v(1000, 25); s.v(1000, 1507707)
        assertEquals(25, s.originalId); assertEquals(1507707, s.id)
        s.onDisconnected(); s.onConnected(); s.v(1000, 1573243)
        assertEquals(25, s.originalId)
    }

    @Test fun `a constructor original id is kept, and ignored if not above zero`() {
        val lost = VehicleState(null, originalLost = true); lost.onConnected(); lost.v(1000, 1507707); lost.v(1000, 25)
        assertNull("a lost original is not made up", lost.originalId); assertEquals(25, lost.id)
        val a = VehicleState(25); a.onConnected(); a.v(1000, 1507707); assertEquals(25, a.originalId)
        assertNull(VehicleState(0).originalId); assertNull(VehicleState(-5).originalId)
        val b = VehicleState(0); b.onConnected(); b.v(1000, 1507707); assertEquals(1507707, b.originalId)
    }

    @Test fun `disconnect clears the id and liveness`() {
        val s = connectedWith(1507707); s.v(21, 3); s.onDisconnected()
        assertNull(s.id); assertNull(s.live(21)); assertNull(s.value(21)); assertNull(s.value(1000)); assertFalse(s.connected)
    }

    @Test fun `connect clears values and liveness for every module`() {
        val s = connectedWith(1507707); s.v(21, 3); s.v(5, 9, module = 0); s.onConnected()
        assertNull(s.id); assertNull(s.value(21)); assertNull(s.live(21)); assertTrue(s.connected)
    }

    @Test fun `same code on another module is separate`() {
        val s = VehicleState(); s.onConnected(); s.v(1000, 1507707, module = 0)
        assertNull(s.id); assertNull(s.value(1000))
        s.v(21, 3, module = 4); assertNull(s.value(21)); assertNull(s.live(21))
    }

    @Test fun `an id report while not connected is ignored`() {
        val s = VehicleState(); s.v(1000, 1507707)
        assertNull(s.id); assertNull(s.originalId); assertEquals(0, s.epoch)
        s.onConnected(); s.onDisconnected(); s.v(1000, 1507707)
        assertNull(s.id); assertNull(s.originalId)
    }

    @Test fun `a value while not connected is ignored`() {
        val s = VehicleState(); s.v(21, 3); assertNull(s.value(21)); assertNull(s.live(21))
    }

    @Test fun `an empty array is ignored`() {
        val s = connectedWith(1507707); val e = s.epoch
        s.onValue(7, 21, IntArray(0)); s.onValue(7, 1000, IntArray(0))
        assertNull(s.value(21)); assertEquals(1507707, s.id); assertEquals(e, s.epoch)
        s.v(21, 3); s.onValue(7, 21, IntArray(0)); assertEquals(3, s.live(21))
    }

    @Test fun `only the first int is used`() {
        val s = connectedWith(1507707); s.onValue(7, 21, intArrayOf(3, 9, 9))
        assertEquals(3, s.value(21))
    }

    @Test fun `epoch moves on connect, disconnect and id change only`() {
        val s = VehicleState(); assertEquals(0, s.epoch)
        s.onConnected(); assertEquals(1, s.epoch)
        s.v(1000, 1507707); assertEquals(2, s.epoch) // first valid id after connect
        s.v(1000, 1507707); assertEquals(2, s.epoch) // repeated id
        s.v(21, 3); s.v(21, 0); assertEquals(2, s.epoch) // ordinary values
        s.onGps(5f, 100); assertEquals(2, s.epoch)
        s.v(1000, 1573243); assertEquals(3, s.epoch) // id change
        s.onDisconnected(); assertEquals(4, s.epoch)
        s.onConnected(); assertEquals(5, s.epoch)
        s.v(1000, 1573243); assertEquals(6, s.epoch) // same id as before, but a new connection
    }

    @Test fun `gps is null and zero until reported, then kept across connect, disconnect and id change`() {
        val s = VehicleState(); assertNull(s.gpsSpeedMps); assertEquals(0L, s.gpsAtMs)
        s.onConnected(); s.v(1000, 1507707); s.onGps(7.5f, 1234)
        s.v(1000, 1573243); s.onDisconnected(); s.onConnected()
        assertEquals(7.5f, s.gpsSpeedMps); assertEquals(1234L, s.gpsAtMs)
        s.onGps(0f, 2000); assertEquals(0f, s.gpsSpeedMps); assertEquals(2000L, s.gpsAtMs)
    }
}
