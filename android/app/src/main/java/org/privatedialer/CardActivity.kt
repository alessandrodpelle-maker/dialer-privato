package org.privatedialer

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.provider.ContactsContract
import android.provider.Settings
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Card di chiamata e suoneria di un contatto. L'immagine si sceglie col
 * selettore di sistema: nessun permesso di accesso alle foto.
 */
class CardActivity : BaseActivity() {

    private lateinit var body: LinearLayout
    private lateinit var preview: FrameLayout
    private lateinit var previewImg: ImageView
    private lateinit var previewName: TextView
    private var key: String? = null
    private val number by lazy { intent.getStringExtra(EXTRA_NUMBER) ?: "" }
    private val displayName by lazy { intent.getStringExtra(EXTRA_NAME) ?: number }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        key = CallCards.keyFor(this, number)
        if (key == null) {
            Toast.makeText(this, tr("Le card sono disponibili solo per i contatti in rubrica"), Toast.LENGTH_LONG).show()
            finish(); return
        }
        val back = icon(R.drawable.ic_arrow_back, pal.text).apply {
            contentDescription = tr("Indietro")
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            background = ripple(pal.ripple, null, oval(0xFFFFFFFF.toInt()))
            setOnClickListener { finish() }
        }
        val toolbar = hbox(back, text(tr("Card di chiamata"), 24f, pal.text).apply { setPadding(dp(12), 0, 0, 0) })
            .apply { setPadding(dp(4), dp(24), dp(16), dp(16)) }

        previewImg = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        previewName = text(displayName, 28f, 0xFFFFFFFF.toInt(), gravity = Gravity.CENTER).apply { maxLines = 2 }
        val scrim = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x99000000.toInt(), 0x00000000, 0xB3000000.toInt()))
        }
        preview = FrameLayout(this).apply {
            background = roundRect(0xFF0E0E10.toInt(), dpf(24f))
            clipToOutline = true
            addView(previewImg, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(previewName, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP).apply { topMargin = dp(48); leftMargin = dp(16); rightMargin = dp(16) })
        }
        body = vbox().apply {
            background = roundRect(pal.card, dpf(26f))
            clipToOutline = true
            setPadding(0, dp(8), 0, dp(8))
        }
        val content = vbox().apply {
            addView(preview, lp(dp(220), dp(390)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16) })
            addView(body, lp(MATCH, WRAP).apply { setMargins(dp(12), 0, dp(12), dp(16)) })
        }
        val scroll = ScrollView(this).apply { addView(content) }
        setContentView(vbox(toolbar, scroll).apply {
            (getChildAt(1).layoutParams as LinearLayout.LayoutParams).apply { height = 0; weight = 1f }
        })
        build()
    }

    override fun onDestroy() {
        if (::previewImg.isInitialized) previewImg.setImageDrawable(null)
        super.onDestroy()
    }

    private fun build() {
        val k = key ?: return
        val card = CallCards.get(this, k)
        previewImg.setImageDrawable(null)
        previewImg.setImageBitmap(card?.image?.let { CallCards.loadForScreen(this, it) })
        preview.background = roundRect(card?.color ?: 0xFF0E0E10.toInt(), dpf(24f))
        previewName.typeface = CallCards.typeface(card?.font ?: 0)

        body.removeAllViews()
        row(R.drawable.ic_image, tr("Scegli immagine"), if (card?.image != null) tr("Immagine impostata ({0} KB)", card.image.length() / 1024) else tr("Dalla galleria, senza dare accesso alle foto")) { pickImage() }
        row(R.drawable.ic_color_fill, tr("Colore di sfondo"), CallCards.COLORS.firstOrNull { it.second == card?.color }?.first ?: tr("Personalizzato")) {
            AlertDialog.Builder(this).setTitle(tr("Colore di sfondo"))
                .setItems(CallCards.COLORS.map { it.first }.toTypedArray()) { _, i -> CallCards.setColor(this, k, CallCards.COLORS[i].second); build() }
                .show()
        }
        row(R.drawable.ic_font, tr("Carattere del nome"), CallCards.FONTS[card?.font ?: 0]) {
            AlertDialog.Builder(this).setTitle(tr("Carattere del nome"))
                .setItems(CallCards.FONTS.toTypedArray()) { _, i -> CallCards.setFont(this, k, i); build() }
                .show()
        }
        if (card != null) row(R.drawable.ic_delete, tr("Rimuovi card"), tr("Torna alla schermata di chiamata normale")) { CallCards.remove(this, k); build() }
        row(R.drawable.ic_ringtone, tr("Suoneria del contatto"), ringtoneLabel()) { chooseRingtone() }
    }

    private fun row(iconRes: Int, title: String, summary: String?, onClick: () -> Unit) {
        val col = vbox(text(title, 16f, pal.text)).apply { if (!summary.isNullOrEmpty()) addView(text(summary, 14f, pal.textSecondary)) }
        body.addView(hbox().apply {
            minimumHeight = dp(64)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(icon(iconRes, pal.textSecondary), LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(32) })
            addView(col, lp(0, WRAP, 1f))
            background = ripple(pal.ripple, null, android.graphics.drawable.ColorDrawable(0xFFFFFFFF.toInt()))
            setOnClickListener { onClick() }
        })
    }

    private fun pickImage() {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
        else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        runCatching {
            @Suppress("DEPRECATION") startActivityForResult(i, REQ_IMAGE)
        }.onFailure { Toast.makeText(this, tr("Nessun selettore di immagini disponibile"), Toast.LENGTH_LONG).show() }
    }

    // ---------- suoneria (salvata nella scheda del contatto: la suona il sistema) ----------

    private fun contactContentUri(): Uri? =
        CallCards.contactUri(this, number)?.let { runCatching { ContactsContract.Contacts.lookupContact(contentResolver, it) }.getOrNull() }

    private fun currentRingtone(): Uri? = runCatching {
        contactContentUri()?.let { u ->
            contentResolver.query(u, arrayOf(ContactsContract.Contacts.CUSTOM_RINGTONE), null, null, null)
                ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) Uri.parse(c.getString(0)) else null }
        }
    }.getOrNull()

    private fun ringtoneLabel(): String {
        val uri = currentRingtone() ?: return tr("Predefinita del telefono")
        return runCatching { RingtoneManager.getRingtone(this, uri)?.getTitle(this) }.getOrNull() ?: tr("Personalizzata")
    }

    private fun chooseRingtone() {
        if (checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_CONTACTS), REQ_PERM)
            return
        }
        val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_RINGTONE)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_RINGTONE_URI)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, currentRingtone() ?: Settings.System.DEFAULT_RINGTONE_URI)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, tr("Suoneria per {0}", displayName))
        runCatching {
            @Suppress("DEPRECATION") startActivityForResult(i, REQ_RINGTONE)
        }.onFailure { Toast.makeText(this, tr("Selettore delle suonerie non disponibile"), Toast.LENGTH_LONG).show() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERM) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) chooseRingtone()
        else Toast.makeText(this, tr("Serve il permesso di modificare i contatti per salvare la suoneria"), Toast.LENGTH_LONG).show()
    }

    private fun saveRingtone(picked: Uri?) {
        val target = contactContentUri() ?: run { Toast.makeText(this, tr("Contatto non trovato"), Toast.LENGTH_SHORT).show(); return }
        val value = picked?.takeIf { it != Settings.System.DEFAULT_RINGTONE_URI }?.toString()
        val ok = runCatching {
            contentResolver.update(target, ContentValues().apply { put(ContactsContract.Contacts.CUSTOM_RINGTONE, value) }, null, null) > 0
        }.getOrDefault(false)
        Toast.makeText(this, if (ok) tr("Suoneria salvata") else tr("Suoneria non salvata"), Toast.LENGTH_SHORT).show()
        build()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_RINGTONE) {
            if (resultCode == RESULT_OK && data != null) {
                @Suppress("DEPRECATION")
                saveRingtone(data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI))
            }
            return
        }
        val uri: Uri = data?.data ?: return
        val k = key ?: return
        if (requestCode != REQ_IMAGE || resultCode != RESULT_OK) return
        Thread {
            val msg = runCatching { tr("Immagine salvata ({0} KB)", CallCards.importImage(applicationContext, k, uri) / 1024) }
                .getOrElse { tr("Immagine non leggibile") }
            runOnUiThread { if (!isDestroyed) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); build() } }
        }.start()
    }

    companion object {
        const val EXTRA_NUMBER = "number"
        const val EXTRA_NAME = "name"
        private const val REQ_IMAGE = 11
        private const val REQ_RINGTONE = 12
        private const val REQ_PERM = 13
    }
}
