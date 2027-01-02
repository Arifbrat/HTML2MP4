package com.nova.html2mp4

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Browser for the app-owned private file areas only.
 *
 * SharedPreferences, databases and Android-managed application metadata are deliberately
 * excluded so this screen cannot accidentally reset the user's app settings or state.
 */
class InternalStorageActivity : ComponentActivity() {
    private data class StorageRoot(
        val title: String,
        val directory: File,
        val description: String
    )

    private data class TextPreview(
        val content: String,
        val truncated: Boolean
    )

    private val pageBackground = Color.rgb(16, 19, 27)
    private val cardBackground = Color.rgb(13, 23, 41)
    private val primaryText = Color.WHITE
    private val mutedText = Color.rgb(155, 175, 199)
    private val accentText = Color.rgb(156, 235, 255)

    private lateinit var page: LinearLayout
    private lateinit var toolbar: LinearLayout
    private lateinit var backButton: Button
    private lateinit var toolbarTitle: TextView
    private lateinit var body: LinearLayout

    private var selectedRoot: StorageRoot? = null
    private var currentDirectory: File? = null

    private val storageRoots: List<StorageRoot>
        get() = listOf(
            StorageRoot("Fayllar", filesDir, "İdxal edilmiş media və tətbiqin faylları"),
            StorageRoot("Keş yaddaşı", cacheDir, "Müvəqqəti fayllar"),
            StorageRoot("Yedəklənməyən fayllar", noBackupFilesDir, "Android ehtiyat nüsxəsinə daxil olmayan fayllar"),
            StorageRoot("Kod keş yaddaşı", codeCacheDir, "Tətbiqin kompilyasiya keş faylları")
        ).filter { it.directory.exists() && it.directory.isDirectory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = pageBackground
        window.navigationBarColor = pageBackground

        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBackground)
            setPadding(dp(18), dp(14), dp(18), dp(12))
        }

        toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        backButton = actionButton("Bağla") { finish() }
        toolbarTitle = label("Daxili yaddaş", 20, primaryText, true)
        toolbar.addView(backButton, LinearLayout.LayoutParams(dp(82), dp(44)))
        toolbar.addView(
            toolbarTitle,
            LinearLayout.LayoutParams(0, -2, 1f).apply {
                leftMargin = dp(12)
            }
        )
        page.addView(toolbar)

        page.addView(
            label(
                "Tətbiqin şəxsi fayl qovluqlarına baxın. Faylları aça və silə bilərsiniz. " +
                    "Tətbiqin ayarları və verilənlər bazası qorunur.",
                12,
                mutedText
            ),
            LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(8)
                bottomMargin = dp(12)
            }
        )

        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = false
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, dp(24))
        }
        scroll.addView(body)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                navigateBack()
            }
        })

        renderRootList()
    }

    private fun renderRootList() {
        selectedRoot = null
        currentDirectory = null
        backButton.text = "Bağla"
        backButton.setOnClickListener { finish() }
        toolbarTitle.text = "Daxili yaddaş"
        body.removeAllViews()

        body.addView(label("Yaddaş sahələri", 15, accentText, true))
        body.addView(
            label("Açmaq istədiyiniz qovluğu seçin.", 12, mutedText),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(12) }
        )

        val roots = storageRoots
        if (roots.isEmpty()) {
            body.addView(label("Daxili fayl qovluqları tapılmadı.", 13, mutedText))
            return
        }

        roots.forEach { root ->
            val safeCount = safeChildren(root.directory, root.directory).size
            val card = card()
            card.addView(label(root.title, 15, primaryText, true))
            card.addView(
                label(root.description, 12, mutedText),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
            )
            card.addView(
                label(safeCount.toString() + " element", 11, accentText),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            )
            card.setOnClickListener {
                selectedRoot = root
                currentDirectory = runCatching { root.directory.canonicalFile }.getOrNull()
                renderDirectory()
            }
            body.addView(card, itemMargins())
        }
    }

    private fun renderDirectory() {
        val root = selectedRoot ?: return renderRootList()
        val directory = currentDirectory ?: root.directory
        if (!isInsideRoot(directory, root.directory, allowRoot = true) || !directory.isDirectory) {
            currentDirectory = root.directory
            return renderDirectory()
        }

        backButton.text = "‹ Geri"
        backButton.setOnClickListener { navigateBack() }
        toolbarTitle.text = root.title
        body.removeAllViews()

        body.addView(label(root.title, 17, primaryText, true))
        body.addView(
            label(relativePath(directory, root.directory), 11, mutedText),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(12) }
        )

        if (directory.canonicalFile != root.directory.canonicalFile) {
            val parentCard = card()
            parentCard.addView(label("Yuxarı qovluq", 14, primaryText, true))
            parentCard.addView(label("Bir səviyyə geri", 11, mutedText), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
            parentCard.setOnClickListener {
                val parent = directory.parentFile
                currentDirectory = if (parent != null && isInsideRoot(parent, root.directory, allowRoot = true)) {
                    parent
                } else {
                    root.directory
                }
                renderDirectory()
            }
            body.addView(parentCard, itemMargins())
        }

        val entries = safeChildren(directory, root.directory).sortedWith(
            compareBy<File>({ if (it.isDirectory) 0 else 1 }, { it.name.lowercase(Locale.getDefault()) })
        )

        if (entries.isEmpty()) {
            body.addView(
                label("Bu qovluq boşdur.", 13, mutedText),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
            )
            return
        }

        entries.forEach { entry ->
            val item = card()
            item.addView(label(entry.name, 14, primaryText, true))

            val detail = if (entry.isDirectory) {
                val count = safeChildren(entry, root.directory).size
                "QOVLUQ · " + count + " element"
            } else {
                "FAYL · " + formatSize(entry.length()) + " · " + formatDate(entry.lastModified())
            }
            item.addView(
                label(detail, 11, mutedText),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
            )

            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (entry.isDirectory) {
                val open = actionButton("Aç") {
                    currentDirectory = entry
                    renderDirectory()
                }
                actions.addView(open, LinearLayout.LayoutParams(0, dp(42), 1f))
            } else if (entry.isFile) {
                val inspect = actionButton("Yoxla") { inspectFile(entry, root.directory) }
                val delete = actionButton("Sil") { confirmDelete(entry, root.directory) }
                actions.addView(inspect, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) })
                actions.addView(delete, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
            }
            if (actions.childCount > 0) {
                item.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }
            body.addView(item, itemMargins())
        }
    }

    private fun navigateBack() {
        val root = selectedRoot
        val directory = currentDirectory
        if (root == null || directory == null) {
            finish()
            return
        }
        if (directory.canonicalFile == root.directory.canonicalFile) {
            renderRootList()
            return
        }
        val parent = directory.parentFile
        currentDirectory = if (parent != null && isInsideRoot(parent, root.directory, allowRoot = true)) {
            parent
        } else {
            root.directory
        }
        renderDirectory()
    }

    private fun inspectFile(file: File, root: File) {
        if (!isInsideRoot(file, root) || !file.isFile || !file.canRead()) {
            toast("Faylı oxumaq mümkün olmadı.")
            return
        }

        val metadata = "Ölçü: " + formatSize(file.length()) +
            "\nDəyişdirilib: " + formatDate(file.lastModified()) +
            "\nYol: " + relativePath(file, root)

        val textPreview = if (isTextFile(file)) readTextPreview(file) else null
        val scroll = ScrollView(this)
        val previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        previewBox.addView(
            label(metadata, 12, Color.DKGRAY),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        )

        val previewText = when {
            !isTextFile(file) ->
                "Bu fayl mətn formatında deyil. Faylın adı, ölçüsü və dəyişdirilmə tarixi göstərilir."
            textPreview == null ->
                "Faylın məzmununu oxumaq mümkün olmadı."
            else ->
                textPreview.content + if (textPreview.truncated) {
                    "\n\n… Fayl böyük olduğu üçün yalnız ilk " + MAX_PREVIEW_BYTES / 1024 + " KB göstərilir."
                } else {
                    ""
                }
        }
        val contentView = label(previewText, 12, Color.rgb(35, 42, 54)).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(Color.rgb(244, 247, 251), dp(10))
        }
        previewBox.addView(contentView)
        scroll.addView(previewBox)

        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setView(scroll)
            .setPositiveButton("Bağla", null)
            .show()
    }

    private fun readTextPreview(file: File): TextPreview? = runCatching {
        val bytes = ByteArray(MAX_PREVIEW_BYTES + 1)
        var total = 0
        FileInputStream(file).use { input ->
            while (total < bytes.size) {
                val count = input.read(bytes, total, bytes.size - total)
                if (count <= 0) break
                total += count
            }
        }
        val truncated = total > MAX_PREVIEW_BYTES
        val visibleBytes = minOf(total, MAX_PREVIEW_BYTES)
        TextPreview(
            String(bytes, 0, visibleBytes, StandardCharsets.UTF_8),
            truncated
        )
    }.getOrNull()

    private fun confirmDelete(file: File, root: File) {
        if (!isInsideRoot(file, root) || !file.isFile) {
            toast("Bu faylı silmək mümkün deyil.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Fayl silinsin?")
            .setMessage(
                file.name + "\n" + formatSize(file.length()) +
                    "\n\nBu əməliyyat geri qaytarılmır."
            )
            .setNegativeButton("Ləğv et", null)
            .setPositiveButton("Sil") { _, _ -> deleteFile(file, root) }
            .show()
    }

    private fun deleteFile(file: File, root: File) {
        val result = synchronized(ExportService.exportLock) {
            when {
                ExportService.isExporting -> -1
                !isInsideRoot(file, root) || !file.isFile -> 0
                !file.exists() -> 1
                file.delete() -> 1
                else -> 0
            }
        }
        when (result) {
            -1 -> toast("İxrac davam edərkən fayl silinməsin. İxrac bitdikdən sonra yenidən cəhd edin.")
            1 -> {
                toast("Fayl silindi.")
                renderDirectory()
            }
            else -> toast("Fayl silinmədi.")
        }
    }

    private fun safeChildren(directory: File, root: File): List<File> =
        runCatching {
            if (!isInsideRoot(directory, root, allowRoot = true)) return@runCatching emptyList()
            directory.listFiles()
                ?.filter { isInsideRoot(it, root) }
                .orEmpty()
        }.getOrDefault(emptyList())

    private fun isInsideRoot(candidate: File, root: File, allowRoot: Boolean = false): Boolean {
        val rootPath = runCatching { root.canonicalPath }.getOrNull() ?: return false
        val candidatePath = runCatching { candidate.canonicalPath }.getOrNull() ?: return false
        if (candidatePath == rootPath) return allowRoot
        return candidatePath.startsWith(rootPath + File.separator)
    }

    private fun relativePath(file: File, root: File): String {
        val rootPath = runCatching { root.canonicalPath }.getOrNull() ?: return file.name
        val filePath = runCatching { file.canonicalPath }.getOrNull() ?: return file.name
        return if (filePath == rootPath) {
            " / "
        } else {
            filePath.removePrefix(rootPath).trimStart(File.separatorChar)
        }
    }

    private fun isTextFile(file: File): Boolean {
        val extension = file.extension.lowercase(Locale.ROOT)
        return extension in TEXT_EXTENSIONS
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return bytes.toString() + " B"
        if (bytes < 1024L * 1024L) return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.getDefault(), "%.1f MB", bytes / 1024.0 / 1024.0)
        return String.format(Locale.getDefault(), "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
    }

    private fun formatDate(timestamp: Long): String =
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timestamp))

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(cardBackground, dp(17))
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun actionButton(value: String, action: () -> Unit): Button =
        Button(this).apply {
            text = value
            textSize = 12f
            isAllCaps = false
            setTextColor(primaryText)
            minHeight = dp(42)
            minimumHeight = dp(42)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(25, 58, 86), Color.rgb(13, 31, 51))
            ).apply {
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x4438BDF8)
            }
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { action() }
        }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
        }

    private fun itemMargins(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(10)
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        private const val MAX_PREVIEW_BYTES = 192 * 1024
        private val TEXT_EXTENSIONS = setOf(
            "txt", "json", "xml", "html", "htm", "css", "js", "kt", "java",
            "py", "md", "csv", "log", "properties", "gradle", "kts",
            "yml", "yaml", "ini", "sh", "sql", "lrc", "srt", "vtt"
        )
    }
}
