package com.chrisuthe.carsurvey.flow

/**
 * Whether what touches the window now, anywhere, is or was more than one contact. A view is only told of the contacts
 * on itself.
 */
internal class Contacts {
    var many = false
        private set

    /** Every touch event of the window: whether it [begins] a gesture, and how many contacts there are. */
    fun on(begins: Boolean, count: Int) {
        if (begins) many = false
        if (count > 1) many = true
    }
}
