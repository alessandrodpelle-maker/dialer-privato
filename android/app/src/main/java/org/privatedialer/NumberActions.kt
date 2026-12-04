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
        if (Telephony.accounts(a).size > 1) {
            val cur = Telephony.simFor(a, number)?.let { h -> Telephony.accounts(a).firstOrNull { it.handle == h }?.label }
            items += MenuEntry(R.drawable.ic_sim_card, if (cur != null) tr("SIM preferita: {0}", cur) else tr("SIM preferita")) { Telephony.pickSimFor(a, number) }
        }
        val fav = if (known) Favorites.state(a, number) else null
        if (fav != null) {
            val (id, starred) = fav
            items += MenuEntry(if (starred) R.drawable.ic_star else R.drawable.ic_star_border, if (starred) tr("Togli dai preferiti") else tr("Aggiungi ai preferiti")) {
                if (a.checkSelfPermission(android.Manifest.permission.WRITE_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    a.requestPermissions(arrayOf(android.Manifest.permission.WRITE_CONTACTS), 11)
                    Toast.makeText(a, tr("Consenti la modifica dei contatti e riprova"), Toast.LENGTH_LONG).show()
                } else if (Favorites.set(a, id, !starred)) {
                    Toast.makeText(a, if (starred) tr("Tolto dai preferiti") else tr("Aggiunto ai preferiti"), Toast.LENGTH_SHORT).show()
                    Data.clear()
                    onChanged()
                } else Toast.makeText(a, tr("Modifica non riuscita"), Toast.LENGTH_SHORT).show()
            }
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
