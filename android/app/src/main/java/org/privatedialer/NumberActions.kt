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
        val blocked = number.isNotEmpty() && (Blocked.isBlocked(a, number) || listed(Prefs(a).spamList, number))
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
        // numero privato: non c'è niente da bloccare
        if (number.isNotEmpty()) {
            if (blocked) {
                items += MenuEntry(R.drawable.ic_lock_open, tr("Sblocca numero")) { unblock(a, number); onChanged() }
            } else {
                items += MenuEntry(R.drawable.ic_block, tr("Blocca numero")) {
                    a.chooseBlockDuration(tr("Blocca numero")) { hours -> block(a, number, report = false, hours = hours); onChanged() }
                }
                items += MenuEntry(R.drawable.ic_report, tr("Segnala come spam e blocca")) { block(a, number, report = true); onChanged() }
            }
        }
        items += MenuEntry(R.drawable.ic_delete, tr("Elimina dalla cronologia")) { Contacts.deleteCallsFrom(a, number); onChanged() }
        a.iconMenu(name ?: number, items)
    }

    /** Riga dell'elenco spam personale che indica proprio questo numero (i prefissi con * o ? no). */
    private fun isEntryFor(line: String, number: String): Boolean {
        val pat = line.substringBefore('#').trim()
        return pat.count { it.isDigit() } >= 3 && '*' !in pat && '?' !in pat &&
            runCatching { NativeCore.sameNumber(pat, number) }.getOrDefault(false)
    }

    private fun listed(list: String, number: String) = list.lineSequence().any { isEntryFor(it, number) }

    /**
     * Blocca il numero nella lista di blocco del telefono; con [report] lo aggiunge anche
     * all'elenco spam personale, così il filtro lo ferma anche senza la lista di sistema.
     */
    private fun block(a: BaseActivity, number: String, report: Boolean, hours: Int = 0) {
        val ok = Blocked.isBlocked(a, number) || Blocked.add(a, number, Blocked.untilFor(hours))
        if (report) {
            val p = Prefs(a)
            if (!listed(p.spamList, number)) p.spamList = p.spamList.trimEnd() + "\n" + NativeCore.normalize(number) + "\n"
        }
        val msg = when {
            report -> tr("Aggiunto all'elenco spam")
            ok && hours > 0 -> tr("Numero bloccato: si sblocca da solo {0}", Blocked.untilLabel(a, Blocked.untilFor(hours)))
            ok -> tr("Numero bloccato")
            else -> tr("Funziona quando il dialer è l'app Telefono predefinita.")
        }
        Toast.makeText(a, msg, if (ok || report) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
    }

    /** Toglie il numero dalla lista di blocco e dall'elenco spam personale; avvisa se un prefisso o una lista lo ferma ancora. */
    private fun unblock(a: BaseActivity, number: String) {
        Blocked.list(a).filter { NativeCore.sameNumber(it.number, number) }.forEach { Blocked.remove(a, it.id) }
        Blocked.setTimer(a, number, 0)
        val p = Prefs(a)
        if (listed(p.spamList, number)) p.spamList = p.spamList.lineSequence().filterNot { isEntryFor(it, number) }.joinToString("\n")
        val still = p.spamEnabled && runCatching {
            NativeCore.spamSuspects(number.replace('\n', ' '), false, p.countryCode, p.spamList + "\n" + SpamLists.combined(a), p.spamAllow) == "1"
        }.getOrDefault(false)
        Toast.makeText(
            a, if (still) tr("Numero sbloccato, ma un prefisso o una lista antispam lo ferma ancora") else tr("Numero sbloccato"),
            if (still) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
        ).show()
    }
}
