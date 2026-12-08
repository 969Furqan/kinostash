package app.kinostash.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * An invisible screen that opens the system "Save as" or "Open" picker (Files, Drive, …) for shared
 * code that can't start activities itself, and hands back the chosen file.
 */
class FilePickActivity : ComponentActivity() {
    companion object {
        private var pending: ((Uri?) -> Unit)? = null

        fun start(ctx: Context, create: Boolean, mime: String, fileName: String?, onResult: (Uri?) -> Unit) {
            pending = onResult
            ctx.startActivity(
                Intent(ctx, FilePickActivity::class.java)
                    .putExtra("create", create).putExtra("mime", mime).putExtra("name", fileName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun deliver(uri: Uri?) {
        val cb = pending; pending = null
        cb?.invoke(uri)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mime = intent.getStringExtra("mime") ?: "*/*"
        if (intent.getBooleanExtra("create", false)) {
            val l = registerForActivityResult(ActivityResultContracts.CreateDocument(mime)) { deliver(it) }
            if (savedInstanceState == null) l.launch(intent.getStringExtra("name") ?: "kinostash-backup.json")
        } else {
            val l = registerForActivityResult(ActivityResultContracts.OpenDocument()) { deliver(it) }
            // Some file managers label backups as text or octet-stream: accept those too.
            if (savedInstanceState == null) l.launch(arrayOf(mime, "text/plain", "application/octet-stream"))
        }
    }
}
