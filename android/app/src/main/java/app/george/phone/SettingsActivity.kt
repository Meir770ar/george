package app.george.phone

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import app.george.phone.core.Connection

/** The computer, what George may do here, and how he's called. */
class SettingsActivity : Activity(), GeorgeApp.Watcher {
    private val ui by lazy { Ui(this) }
    private lateinit var page: LinearLayout
    private var drawn = ""

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        title = getString(R.string.settings)
        page = ui.column().apply { setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(28)) }
        val top = ui.row(
            ui.icon(R.drawable.ic_back, getString(R.string.back)) { finish() }.apply { layoutParams = ui.square(48) },
            ui.text(getString(R.string.settings), 20, bold = true).apply {
                isAccessibilityHeading = true
                layoutParams = ui.rest(4)
            },
        ).apply {
            minimumHeight = ui.dp(56)
            setPadding(ui.dp(8), ui.dp(4), ui.dp(20), ui.dp(4))
        }
        val all = ui.column(
            top,
            ScrollView(this).apply {
                defaultFocusHighlightEnabled = false
                isVerticalScrollBarEnabled = false
                addView(page)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            },
        )
        all.setOnApplyWindowInsetsListener { view, insets ->
            val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(all)
    }

    override fun onResume() {
        super.onResume()
        drawn = ""
        // His pill would only be in the way here.
        george.onStage = true
        george.watch(this)
    }

    override fun onPause() {
        george.onStage = false
        george.unwatch(this)
        super.onPause()
    }

    private fun group(title: Int, vararg rows: View) = ui.column(
        ui.text(getString(title), 14, R.color.text2).apply {
            isAccessibilityHeading = true
            setPadding(ui.dp(16), 0, ui.dp(16), 0)
        },
        ui.column(*rows).apply {
            background = ui.shape(ui.color(R.color.surface), 20)
            clipToOutline = true
            layoutParams = ui.wide(8)
        },
    ).apply { layoutParams = ui.wide(22) }

    private fun row(title: String, words: String?, end: View? = null, tint: Int = R.color.text, pressed: (() -> Unit)? = null) = ui.row(
        ui.column(ui.text(title, 17, tint)).apply {
            if (words != null) addView(ui.text(words, 14, R.color.text2), ui.wide(2))
            layoutParams = ui.rest()
        },
    ).apply {
        if (end != null) addView(end, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(14) })
        minimumHeight = ui.dp(60)
        setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        if (pressed != null) {
            background = ui.pressable(ui.shape(Color.TRANSPARENT, 0), 0)
            ui.asButton(this)
            setOnClickListener { pressed() }
        }
    }

    override fun changed() {
        val connection = george.connection
        if (connection == Connection.Unpaired && !george.paired()) return finish()
        val missing = Need.missing(this)
        val look = "${Lang.now(this)}|$connection|$missing|${george.showRest}|${george.always}|${george.handsFree}|${george.cannotListen}|${george.updates.release}"
        if (look == drawn) return
        drawn = look
        page.removeAllViews()
        george.updates.release?.let { page.addView(Update.line(ui, it), ui.wide(8)) }
        val ready = connection as? Connection.Ready
        page.addView(
            group(
                R.string.computer,
                row(ready?.mac?.ifEmpty { null } ?: getString(R.string.the_mac), if (ready != null) getString(R.string.connected) else connectionWords(this, connection)),
                row(getString(R.string.other_computer), null) { startActivity(WelcomeActivity.at(this, WelcomeActivity.Step.CONNECT)) },
                row(getString(R.string.unpair), null, tint = R.color.danger) { unpair() },
            ),
        )
        page.addView(
            group(
                R.string.permissions,
                *Need.entries.map { need ->
                    val met = need !in missing
                    val end = ui.text(getString(if (met) R.string.on else R.string.off), 15, if (met) R.color.text2 else R.color.text, bold = !met).apply {
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                        setPaddingRelative(ui.dp(12), 0, 0, 0)
                        minWidth = ui.dp(56)
                    }
                    row(getString(need.title), null, end, pressed = if (met) null else ({ startActivity(WelcomeActivity.next(this, need)) }))
                }.toTypedArray(),
            ),
        )
        val name = ready?.mac?.ifEmpty { null } ?: getString(R.string.the_mac)
        val letIn = ui.switch(getString(R.string.always_title, name), george.always) { george.always = it }
        page.addView(group(R.string.from_computer, row(getString(R.string.always_title, name), getString(R.string.always_why), letIn)))
        val free = ui.switch(getString(R.string.free_title), george.handsFree) {
            george.handsFree = it
            if (it && !Need.MIC.met(this)) startActivity(WelcomeActivity.next(this, Need.MIC))
        }
        val about = getString(if (george.cannotListen) R.string.free_cannot else R.string.free_why)
        val ways = arrayListOf(row(getString(R.string.free_title), about, free), row(getString(R.string.hold_title), getString(R.string.hold_why)))
        // Without his name to call him by, the pill is the only way to him.
        if (george.handsFree) ways += row(getString(R.string.show_rest), getString(R.string.show_rest_why), ui.switch(getString(R.string.show_rest), george.showRest) { george.showRest = it })
        page.addView(group(R.string.free_group, *ways.toTypedArray()))
        val language = Lang.now(this)
        page.addView(
            group(
                R.string.language,
                *listOf(Lang.ENGLISH to "English", Lang.HEBREW to "עברית").map { (tag, name) ->
                    val chosen = tag == language
                    row(name, null, if (chosen) ui.icon(R.drawable.ic_check, getString(R.string.chosen), pad = 2).apply { layoutParams = ui.square(26) } else null) {
                        Lang.choose(this, tag)
                    }.apply {
                        // Each name is in its own language, and reads its own way.
                        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                        isSelected = chosen
                    }
                }.toTypedArray(),
            ),
        )
        page.addView(
            ui.column(ui.text(getString(R.string.blocker_title), 15, R.color.text2, bold = true), ui.text(getString(R.string.blocker), 14, R.color.text3).apply { layoutParams = ui.wide(4) }).apply {
                setPadding(ui.dp(16), 0, ui.dp(16), 0)
            },
            ui.wide(26),
        )
        page.addView(ui.text("${getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}", 13, R.color.text3).apply { setPadding(ui.dp(16), 0, ui.dp(16), 0) }, ui.wide(18))
    }

    private fun unpair() {
        AlertDialog.Builder(this)
            .setTitle(R.string.unpair_ask)
            .setMessage(R.string.unpair_note)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.unpair_yes) { _, _ -> george.assistant.unpair() }
            .show()
    }
}
