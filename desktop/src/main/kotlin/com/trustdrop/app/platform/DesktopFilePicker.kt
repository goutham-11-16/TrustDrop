package com.trustdrop.app.platform

import com.trustdrop.app.data.PickedFileItem
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.concurrent.TimeUnit
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.UIManager

/**
 * Cross-platform native file & folder picker:
 * - Windows: uses native `java.awt.FileDialog` for single/multi-file selection and PowerShell
 *   `FolderBrowserDialog` (with native-LaF Swing `JFileChooser` fallback) for directories.
 * - Linux: delegates to [LinuxFilePicker] (`zenity` / `kdialog` / Swing).
 */
object DesktopFilePicker {

    fun pickMultipleFiles(title: String = "Select Files to Send"): List<File> {
        if (!PlatformInfo.isWindows) return LinuxFilePicker.pickMultipleFiles(title)
        return runWindowsFileDialog(title = title, multiple = true)
    }

    fun pickSingleFile(title: String = "Select File"): File? {
        if (!PlatformInfo.isWindows) return LinuxFilePicker.pickSingleFile(title)
        return runWindowsFileDialog(title = title, multiple = false).firstOrNull()
    }

    fun pickDirectory(title: String = "Select Download Folder", initialDir: File? = null): File? {
        if (!PlatformInfo.isWindows) return LinuxFilePicker.pickDirectory(title, initialDir)
        return runWindowsFolderDialog(title = title, initialDir = initialDir)
            ?: runWindowsSwingDirectoryFallback(title = title, initialDir = initialDir)
    }

    fun toPickedFileItems(files: List<File>): List<PickedFileItem> = LinuxFilePicker.toPickedFileItems(files)

    fun formatBytes(bytes: Long): String = LinuxFilePicker.formatBytes(bytes)

    private fun runWindowsFileDialog(title: String, multiple: Boolean): List<File> {
        var selected: List<File> = emptyList()
        val task = Runnable {
            val owner = Frame().apply { isUndecorated = true }
            try {
                val dialog = FileDialog(owner, title, FileDialog.LOAD).apply {
                    isMultipleMode = multiple
                    isVisible = true
                }
                selected = dialog.files
                    ?.filter { it.exists() }
                    ?: listOfNotNull(
                        dialog.file?.let { name ->
                            val dir = dialog.directory.orEmpty()
                            File(dir, name).takeIf { it.exists() }
                        },
                    )
            } finally {
                owner.dispose()
            }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            task.run()
        } else {
            SwingUtilities.invokeAndWait(task)
        }
        return selected
    }

    private fun runWindowsFolderDialog(title: String, initialDir: File?): File? {
        return runCatching {
            val escapedTitle = title.replace("'", "''")
            val initial = initialDir?.takeIf { it.exists() }?.absolutePath?.replace("'", "''").orEmpty()
            val script = buildString {
                append("Add-Type -AssemblyName System.Windows.Forms; ")
                append("\$d = New-Object System.Windows.Forms.FolderBrowserDialog; ")
                append("\$d.Description = '$escapedTitle'; ")
                append("\$d.UseDescriptionForTitle = \$true; ")
                if (initial.isNotBlank()) {
                    append("\$d.SelectedPath = '$initial'; ")
                }
                append("if (\$d.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) { Write-Output \$d.SelectedPath }")
            }
            val proc = ProcessBuilder("powershell.exe", "-NoProfile", "-STA", "-Command", script)
                .redirectErrorStream(false)
                .start()
            if (!proc.waitFor(120, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return@runCatching null
            }
            if (proc.exitValue() != 0) return@runCatching null
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
            out.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isDirectory }
        }.getOrNull()
    }

    private fun runWindowsSwingDirectoryFallback(title: String, initialDir: File?): File? {
        var result: File? = null
        val task = Runnable {
            runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
            val chooser = JFileChooser(initialDir?.takeIf { it.exists() }).apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isAcceptAllFileFilterUsed = false
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFile?.takeIf { it.exists() && it.isDirectory }
            }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            task.run()
        } else {
            SwingUtilities.invokeAndWait(task)
        }
        return result
    }
}
