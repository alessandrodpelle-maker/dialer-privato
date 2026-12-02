package org.privatedialer

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.widget.Toast

/** Azioni su un numero, come il menu della cronologia AOSP. */
object NumberActions {
    fun show(a: Activity, number: String, name: String?, onChanged: () -> Unit) {
        val blocked = Blocked.isBlocked(a, number)
        val known = name != null
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += "Chiama" to { Telephony.placeCall(a, number) }
        items += "Invia messaggio" to {
            a.startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)))
        }
        items += "Copia numero" to {
            a.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText("numero", number))
            Toast.makeText(a, "Numero copiato", Toast.LENGTH_SHORT).show()
        }
        if (known) {
            items += "Card di chiamata e suoneria" to {
                a.startActivity(
                    Intent(a, CardActivity::class.java)
                        .putExtra(CardActivity.EXTRA_NUMBER, number).putExtra(CardActivity.EXTRA_NAME, name)
                )
            }
        }
        if (!known) items += "Aggiungi ai contatti" to {
            a.startActivity(
                Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                    .putExtra(ContactsContract.Intents.Insert.PHONE, number)
            )
        }
        if (blocked) {
            items += "Sblocca numero" to {
                Blocked.list(a).filter { NativeCore.sameNumber(it.number, number) }.forEach { Blocked.remove(a, it.id) }
                onChanged()
            }
        } else {
            items += "Blocca numero" to { Blocked.add(a, number); onChanged() }
            items += "Segnala come spam e blocca" to {
                val p = Prefs(a)
                p.spamList = p.spamList.trimEnd() + "\n" + NativeCore.normalize(number) + "\n"
                Blocked.add(a, number)
                Toast.makeText(a, "Aggiunto all'elenco spam", Toast.LENGTH_SHORT).show()
                onChanged()
            }
        }
        items += "Elimina dalla cronologia" to { Contacts.deleteCallsFrom(a, number); onChanged() }
        AlertDialog.Builder(a)
            .setTitle(name ?: number)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }
}
