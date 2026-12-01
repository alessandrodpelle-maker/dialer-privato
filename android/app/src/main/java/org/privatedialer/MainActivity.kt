package org.privatedialer

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.telecom.TelecomManager
import android.text.format.DateUtils
import android.widget.ArrayAdapter
import android.widget.GridLayout
import android.widget.ListView
import android.widget.Toast

/** Tastierino con ricerca smart-dial (T9 in Rust) e chiamate recenti. */
class MainActivity : Activity() {

    private data class Row(val label: String, val number: String)

    private val display by lazy { label(size = 32f) }
    private val list by lazy { ListView(this) }
    private var number = StringBuilder()
    private var contacts: List<Contact> = emptyList()
    private var rows: List<Row> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val top = hbox(
            button("Registrazioni") { startActivity(Intent(this, RecordingsActivity::class.java)) },
            button("Impostazioni") { startActivity(Intent(this, SettingsActivity::class.java)) },
        )
        list.setOnItemClickListener { _, _, pos, _ -> rows.getOrNull(pos)?.let { setNumber(it.number) } }
        list.setOnItemLongClickListener { _, _, pos, _ -> rows.getOrNull(pos)?.let { call(it.number) }; true }

        val root = vbox().apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        root.addView(top)
        root.weighted(list, 1f)
        root.addView(display)
        root.addView(dialpad())
        root.addView(hbox(
            button("⌫") { if (number.isNotEmpty()) { number.deleteCharAt(number.length - 1); refresh() } }
                .apply { setOnLongClickListener { number.clear(); refresh(); true } },
            button("Chiama") { call(number.toString()) },
        ))
        setContentView(root)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        ensureRoleAndPermissions()
        contacts = Contacts.all(this)
        refresh()
    }

    private fun handleIntent(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme == "tel") setNumber(data.schemeSpecificPart)
    }

    private fun dialpad(): GridLayout {
        val keys = listOf("1", "2\nABC", "3\nDEF", "4\nGHI", "5\nJKL", "6\nMNO",
            "7\nPQRS", "8\nTUV", "9\nWXYZ", "*", "0\n+", "#")
        return GridLayout(this).apply {
            columnCount = 3
            keys.forEach { k ->
                val digit = k.first()
                addView(button(k) { number.append(digit); refresh() }.apply {
                    if (digit == '0') setOnLongClickListener { number.append('+'); refresh(); true }
                }, GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f),
                ).apply { width = 0; height = dp(64) })
            }
        }
    }

    private fun setNumber(n: String) {
        number = StringBuilder(NativeCore.normalize(n))
        refresh()
    }

    private fun refresh() {
        display.text = number
        val q = number.toString()
        rows = if (q.isEmpty()) {
            Contacts.recents(this).map {
                val arrow = when (it.type) {
                    CallLog.Calls.INCOMING_TYPE -> "↙"
                    CallLog.Calls.OUTGOING_TYPE -> "↗"
                    CallLog.Calls.MISSED_TYPE -> "✗"
                    CallLog.Calls.BLOCKED_TYPE, CallLog.Calls.REJECTED_TYPE -> "⊘"
                    else -> "•"
                }
                val whenTxt = DateUtils.getRelativeTimeSpanString(it.date)
                Row("$arrow  ${it.name ?: it.number}   ·  $whenTxt", it.number)
            }
        } else {
            Contacts.search(contacts, q).map { Row("${it.name}\n${it.number}", it.number) }
        }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows.map { it.label })
    }

    private fun call(raw: String) {
        val n = NativeCore.normalize(raw)
        if (n.isEmpty()) return
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            ensureRoleAndPermissions(); return
        }
        try {
            getSystemService(TelecomManager::class.java)!!.placeCall(Uri.fromParts("tel", n, null), Bundle())
            number.clear()
            refresh()
        } catch (e: SecurityException) {
            Toast.makeText(this, "Permesso negato: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun ensureRoleAndPermissions() {
        val rm = getSystemService(RoleManager::class.java)!!
        if (rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
            startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), REQ_ROLE)
            return
        }
        val wanted = mutableListOf(
            Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG,
            Manifest.permission.RECORD_AUDIO,
        )
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        contacts = Contacts.all(this)
        refresh()
    }

    companion object {
        private const val REQ_ROLE = 1
        private const val REQ_PERMS = 2
    }
}
