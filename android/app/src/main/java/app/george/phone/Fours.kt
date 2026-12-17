package app.george.phone

import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import app.george.phone.core.Invitation

/** Keeps the code as the computer shows it, 4-4-4-4, however it's typed or pasted. */
class Fours(private val field: EditText) : TextWatcher {
    private var mine = false

    override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) {}
    override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) {}

    override fun afterTextChanged(text: Editable) {
        if (mine) return
        val shown = Invitation.shownCode(text.toString())
        if (shown == text.toString()) return
        // The cursor stays after the same letter it was after.
        val letters = Invitation.plainCode(text.substring(0, field.selectionEnd.coerceIn(0, text.length))).length
        mine = true
        text.replace(0, text.length, shown)
        mine = false
        field.setSelection((letters + (letters - 1).coerceAtLeast(0) / 4).coerceAtMost(text.length))
    }
}
