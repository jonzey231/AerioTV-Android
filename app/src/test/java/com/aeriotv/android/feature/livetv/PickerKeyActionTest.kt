package com.aeriotv.android.feature.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plays remote key sequences through [pickerKeyAction] the way the TV group
 * picker's Manual mode does, keeping the same moving / swallowUp state.
 */
class PickerKeyActionTest {

    private class Picker {
        var moving = false
        var swallowUp = false
        var hidden = false
        var moves = 0

        fun down(key: PickerKey, repeat: Int = 0, longPress: Boolean = false) = send(true, key, repeat, longPress)
        fun up(key: PickerKey) = send(false, key, 0, false)

        private fun send(isDown: Boolean, key: PickerKey, repeat: Int, longPress: Boolean): PickerKeyAction {
            val a = pickerKeyAction(moving, isDown, key, repeat, longPress, swallowUp)
            if (!isDown && (key == PickerKey.Center || key == PickerKey.Back)) swallowUp = false
            when (a) {
                PickerKeyAction.StartMove -> { moving = true; swallowUp = true }
                PickerKeyAction.EndMove -> { moving = false; swallowUp = true }
                PickerKeyAction.MoveUp, PickerKeyAction.MoveDown -> moves++
                PickerKeyAction.Toggle -> hidden = !hidden
                else -> Unit
            }
            return a
        }

        /** Hold OK long enough for [repeats] key repeats, then let go. */
        fun longPress(repeats: Int) {
            down(PickerKey.Center)
            for (r in 1..repeats) down(PickerKey.Center, repeat = r, longPress = r == 1)
            up(PickerKey.Center)
        }

        fun tap(key: PickerKey) { down(key); up(key) }
    }

    @Test
    fun shortPressTogglesVisibility() {
        val p = Picker()
        p.tap(PickerKey.Center)
        assertTrue(p.hidden)
        p.tap(PickerKey.Center)
        assertFalse(p.hidden)
    }

    @Test
    fun heldPickUpStaysInMoveModeWithoutTogglingVisibility() {
        for (repeats in 1..9) {
            val p = Picker()
            p.longPress(repeats)
            assertTrue("repeats=$repeats", p.moving)
            assertFalse("repeats=$repeats", p.hidden)
        }
    }

    @Test
    fun putDownWithOkKeepsTheGroupVisible() {
        val p = Picker()
        p.longPress(4)
        p.tap(PickerKey.Down)
        p.tap(PickerKey.Down)
        p.tap(PickerKey.Up)
        assertEquals(3, p.moves)
        p.tap(PickerKey.Center)
        assertFalse(p.moving)
        assertFalse("the put-down release must not hide the group", p.hidden)
        // The next ordinary press works as normal again.
        p.tap(PickerKey.Center)
        assertTrue(p.hidden)
    }

    @Test
    fun putDownWithBackIsConsumedBothWays() {
        val p = Picker()
        p.longPress(2)
        assertEquals(PickerKeyAction.EndMove, p.down(PickerKey.Back))
        // The release must not reach the dialog and close it.
        assertEquals(PickerKeyAction.Consume, p.up(PickerKey.Back))
        assertFalse(p.moving)
        assertFalse(p.hidden)
        // With nothing picked up, Back closes the picker as before.
        assertEquals(PickerKeyAction.Pass, p.down(PickerKey.Back))
        assertEquals(PickerKeyAction.Pass, p.up(PickerKey.Back))
    }

    @Test
    fun arrowsOnlyMoveWhilePickedUp() {
        val p = Picker()
        assertEquals(PickerKeyAction.Pass, p.down(PickerKey.Down))
        p.longPress(1)
        assertEquals(PickerKeyAction.MoveDown, p.down(PickerKey.Down))
        assertEquals(PickerKeyAction.MoveUp, p.down(PickerKey.Up))
        assertEquals(PickerKeyAction.Pass, p.down(PickerKey.Other))
    }
}
