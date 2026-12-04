package org.privatedialer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.widget.Toast

/** Azioni su un numero, come il menu della cronologia AOSP. */
object NumberActions {
    fun show(a: BaseActivity, number: String, name: String?, onChanged: () -> Unit, details: (() -> Unit)? = null) {
        val blocked = Blocked.isBlocked(a, number)
        val known = name != null
        val items = mutableListOf<MenuEntry>()
        items += MenuEntry(R.drawable.ic_call, tr("Chiama")) { Telephony.placeCall(a, number) }
        if (details != null) items += MenuEntry(R.drawable.ic_info, tr("Dettagli chiamata")) { details() }
        items += MenuEntry(R.drawable.ic_message, tr("Invia messaggio")) {
            a.launch(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)))
        }
        items += MenuEntry(R.drawable.ic_copy, tr("Copia numero")) {
            a.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText("numero", number))
            Toast.makeText(a, tr("Numero copiato"), Toast.LENGTH_SHORT).show()
        }
        if (known) {
            items += MenuEntry(R.drawable.ic_contact_phone, tr("Card di chiamata e suoneria")) {
                a.startActivity(
                    Intent(a, CardActivity::class.java)
                        .putExtra(CardActivity.EXTRA_NUMBER, number).putExtra(CardActivity.EXTRA_NAME, name)
                )
            }
        }
        if (!known) items += MenuEntry(R.drawable.ic_person_add, tr("Aggiungi ai contatti")) {
            a.launch(
                Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                    .putExtra(ContactsContract.Intents.Insert.PHONE, number)
            )
        }
        if (blocked) {
            items += MenuEntry(R.drawable.ic_lock_open, tr("Sblocca numero")) {
                Blocked.list(a).filter { NativeCore.sameNumber(it.number, number) }.forEach { Blocked.remove(a, it.id) }
                onChanged()
            }
        } else {
            items += MenuEntry(R.drawable.ic_block, tr("Blocca numero")) { Blocked.add(a, number); onChanged() }
            items += MenuEntry(R.drawable.ic_report, tr("Segnala come spam e blocca")) {
                val p = Prefs(a)
                p.spamList = p.spamList.trimEnd() + "\n" + NativeCore.normalize(number) + "\n"
                Blocked.add(a, number)
                Toast.makeText(a, tr("Aggiunto all'elenco spam"), Toast.LENGTH_SHORT).show()
                onChanged()
            }
        }
        items += MenuEntry(R.drawable.ic_delete, tr("Elimina dalla cronologia")) { Contacts.deleteCallsFrom(a, number); onChanged() }
        a.iconMenu(name ?: number, items)
    }
}
