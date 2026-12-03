package org.privatedialer

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

// Schermata principale: righe dei Contatti e risultati della ricerca.

internal fun MainActivity.bindContact(row: ListRow, c: Contact) {
    if (c.id < 0) {
        row.avatar.setImageResource(R.drawable.ic_person)
        row.avatar.imageTintList = android.content.res.ColorStateList.valueOf(pal.primary)
        row.title.text = c.name
        row.title.setTextColor(pal.primary)
        row.subIcon.visibility = View.GONE
        row.subtitle.text = c.number
        row.action.visibility = View.INVISIBLE
        return
    }
    row.avatar.setAvatar(c.name, c.id.toString(), c.photo)
    row.title.text = c.name
    row.title.setTextColor(pal.text)
    row.subIcon.visibility = View.GONE
    row.subtitle.text = if (c.typeLabel.isNotEmpty()) "${c.typeLabel} · ${c.number}" else c.number
    row.action.visibility = View.VISIBLE
    row.action.setImageResource(R.drawable.ic_call)
    row.action.setOnClickListener { Telephony.placeCall(this, c.number) }
}

internal fun MainActivity.pickNumber(c: Contact) {
    val nums = Contacts.numbersOf(all, c.id)
    if (nums.size <= 1) { NumberActions.show(this, c.number, c.name, ::reload); return }
    android.app.AlertDialog.Builder(this)
        .setTitle(c.name)
        .setItems(nums.map { "${it.typeLabel}: ${it.number}" }.toTypedArray()) { _, i ->
            NumberActions.show(this, nums[i].number, c.name, ::reload)
        }.show()
}

internal fun MainActivity.createContact(number: String) {
    startActivity(
        Intent(Intent.ACTION_INSERT_OR_EDIT).setType(android.provider.ContactsContract.Contacts.CONTENT_ITEM_TYPE)
            .putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, number)
    )
}
