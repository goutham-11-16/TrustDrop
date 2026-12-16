package com.trustdrop.app.platform

import com.trustdrop.app.data.FileCategory
import com.trustdrop.app.data.PickedFileItem
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

/**
 * Native Linux file & folder picker using XDG Desktop Portal (`zenity` / `kdialog`) when available,
 * falling back to Swing `JFileChooser` so it works across GNOME, KDE, XFCE, and tiling WMs.
 */
object LinuxFilePicker {

    fun pickMultipleFiles(title: String = "Select Files to Send"): List<File> {
        val portal = runXdgPortalFilePicker(title = title, multiple = true, directory = false)
        if (portal != null) return portal

        val zenity = runZenityFilePicker(title = title, multiple = true, directory = false)
        if (zenity != null) return zenity

        val kdialog = runKdialogFilePicker(title = title, multiple = true, directory = false)
        if (kdialog != null) return kdialog

        return runSwingPicker(title = title, multiple = true, directory = false)
    }

    fun pickSingleFile(title: String = "Select File"): File? {
        return runXdgPortalFilePicker(title = title, multiple = false, directory = false)?.firstOrNull()
            ?: runZenityFilePicker(title = title, multiple = false, directory = false)?.firstOrNull()
            ?: runKdialogFilePicker(title = title, multiple = false, directory = false)?.firstOrNull()
            ?: runSwingPicker(title = title, multiple = false, directory = false).firstOrNull()
    }

    fun pickDirectory(title: String = "Select Download Folder", initialDir: File? = null): File? {
        return runXdgPortalFilePicker(title = title, multiple = false, directory = true, initialDir = initialDir)?.firstOrNull()
            ?: runZenityFilePicker(title = title, multiple = false, directory = true, initialDir = initialDir)?.firstOrNull()
            ?: runKdialogFilePicker(title = title, multiple = false, directory = true, initialDir = initialDir)?.firstOrNull()
            ?: runSwingPicker(title = title, multiple = false, directory = true, initialDir = initialDir).firstOrNull()
    }

    private fun runXdgPortalFilePicker(
        title: String,
        multiple: Boolean,
        directory: Boolean,
        initialDir: File? = null,
    ): List<File>? {
        return runCatching {
            val script = """
                import os, re, subprocess, sys, time, urllib.parse

                title = sys.argv[1]
                multiple = sys.argv[2] == "1"
                directory = sys.argv[3] == "1"
                current_folder = sys.argv[4]

                token = f"td_{os.getpid()}_{int(time.time() * 1000)}"
                opts = [
                    f"'handle_token': <'{token}'>",
                    f"'multiple': <{'true' if multiple else 'false'}>",
                    f"'directory': <{'true' if directory else 'false'}>",
                ]
                if current_folder and os.path.isdir(current_folder):
                    b = current_folder.encode("utf-8") + b"\x00"
                    arr = ", ".join(f"byte {hex(x)}" for x in b)
                    opts.append(f"'current_folder': <[{arr}]>")
                opts_str = "{" + ", ".join(opts) + "}"

                mon = subprocess.Popen(
                    ["gdbus", "monitor", "--session", "--dest", "org.freedesktop.portal.Desktop"],
                    stdout=subprocess.PIPE,
                    stderr=subprocess.DEVNULL,
                    text=True,
                )
                try:
                    out = subprocess.check_output(
                        [
                            "gdbus", "call", "--session",
                            "--dest", "org.freedesktop.portal.Desktop",
                            "--object-path", "/org/freedesktop/portal/desktop",
                            "--method", "org.freedesktop.portal.FileChooser.OpenFile",
                            "", title, opts_str,
                        ],
                        stderr=subprocess.DEVNULL,
                        text=True,
                    ).strip()
                    m = re.search(r"objectpath\s+'([^']+)'|'([^']+)'", out)
                    req_path = (m.group(1) or m.group(2)) if m else ""
                    if not req_path:
                        sys.exit(2)

                    buf = []
                    matched = False
                    for line in mon.stdout:
                        if not matched:
                            if req_path in line and "Response" in line:
                                matched = True
                                buf.append(line)
                        else:
                            if line.startswith("/org/freedesktop/portal/"):
                                break
                            buf.append(line)
                        joined = "".join(buf)
                        if matched and ("'uris':" in joined or "uint32 1" in joined or "uint32 2" in joined):
                            if "uint32 1" in joined or "uint32 2" in joined:
                                sys.exit(1)
                            for uri in re.findall(r"'(file://[^']+)'", joined):
                                path = urllib.parse.unquote(urllib.parse.urlparse(uri).path)
                                if path:
                                    print(path)
                            sys.exit(0)
                    sys.exit(2)
                finally:
                    mon.terminate()
            """.trimIndent()
            val startDir = initialDir?.takeIf { it.exists() }?.absolutePath.orEmpty()
            val proc = ProcessBuilder(
                "python3",
                "-c",
                script,
                title,
                if (multiple) "1" else "0",
                if (directory) "1" else "0",
                startDir,
            ).redirectErrorStream(false).start()
            val finished = proc.waitFor(120, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@runCatching null
            }
            val code = proc.exitValue()
            if (code == 1) return@runCatching emptyList()
            if (code != 0) return@runCatching null
            proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { File(it) }
                .filter { it.exists() }
                .toList()
        }.getOrNull()
    }

    private fun runZenityFilePicker(
        title: String,
        multiple: Boolean,
        directory: Boolean,
        initialDir: File? = null,
    ): List<File>? {
        return runCatching {
            val cmd = mutableListOf("zenity", "--file-selection", "--title=$title")
            if (directory) cmd.add("--directory")
            if (multiple) {
                cmd.add("--multiple")
                cmd.add("--separator=\n")
            }
            if (initialDir != null && initialDir.exists()) {
                cmd.add("--filename=${initialDir.absolutePath}/")
            }
            val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
            val finished = proc.waitFor(120, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@runCatching null
            }
            val code = proc.exitValue()
            if (code == 1 || code == 5) return@runCatching emptyList() // User cancelled
            if (code != 0) return@runCatching null // zenity failed / unavailable
            proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { File(it) }
                .filter { it.exists() }
                .toList()
        }.getOrNull()
    }

    private fun runKdialogFilePicker(
        title: String,
        multiple: Boolean,
        directory: Boolean,
        initialDir: File? = null,
    ): List<File>? {
        return runCatching {
            val startPath = initialDir?.takeIf { it.exists() }?.absolutePath
                ?: System.getProperty("user.home").orEmpty().ifBlank { "/" }
            val cmd = mutableListOf("kdialog", "--title", title)
            when {
                directory -> cmd.addAll(listOf("--getexistingdirectory", startPath))
                multiple -> cmd.addAll(listOf("--getopenfilename", startPath, "--multiple", "--separate-output"))
                else -> cmd.addAll(listOf("--getopenfilename", startPath))
            }
            val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
            val finished = proc.waitFor(120, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@runCatching null
            }
            val code = proc.exitValue()
            if (code == 1) return@runCatching emptyList()
            if (code != 0) return@runCatching null
            proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { File(it) }
                .filter { it.exists() }
                .toList()
        }.getOrNull()
    }

    private fun runSwingPicker(
        title: String,
        multiple: Boolean,
        directory: Boolean,
        initialDir: File? = null,
    ): List<File> {
        var result: List<File> = emptyList()
        val task = Runnable {
            val chooser = JFileChooser(initialDir?.takeIf { it.exists() }).apply {
                dialogTitle = title
                isMultiSelectionEnabled = multiple
                fileSelectionMode = if (directory) JFileChooser.DIRECTORIES_ONLY else JFileChooser.FILES_ONLY
            }
            val status = chooser.showOpenDialog(null)
            if (status == JFileChooser.APPROVE_OPTION) {
                result = if (multiple) {
                    chooser.selectedFiles.toList().filter { it.exists() }
                } else {
                    listOfNotNull(chooser.selectedFile?.takeIf { it.exists() })
                }
            }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            task.run()
        } else {
            SwingUtilities.invokeAndWait(task)
        }
        return result
    }

    fun toPickedFileItems(files: List<File>): List<PickedFileItem> {
        val expanded = mutableListOf<File>()
        files.forEach { f ->
            if (f.isDirectory) {
                f.walkTopDown().filter { it.isFile && it.canRead() }.forEach(expanded::add)
            } else if (f.isFile && f.canRead()) {
                expanded.add(f)
            }
        }
        return expanded.distinctBy { it.absolutePath }.map { file ->
            val name = file.name.ifBlank { "file.bin" }
            val size = file.length().coerceAtLeast(0L)
            val mime = runCatching { Files.probeContentType(file.toPath()) }.getOrNull().orEmpty()
            val ext = name.substringAfterLast('.', "").lowercase()
            val category = when {
                mime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "webp", "gif", "heic", "svg") -> FileCategory.IMAGE
                mime.startsWith("video/") || ext in setOf("mp4", "mkv", "mov", "webm", "avi") -> FileCategory.VIDEO
                ext in setOf("zip", "tar", "gz", "7z", "rar", "xz", "deb", "rpm", "appimage", "apk") -> FileCategory.ARCHIVE
                mime.startsWith("text/") || ext in setOf("pdf", "doc", "docx", "txt", "md", "csv", "json", "xlsx", "pptx") -> FileCategory.DOCUMENT
                else -> FileCategory.ALL
            }
            val mimeLabel = when {
                ext.isNotBlank() -> ext.uppercase()
                mime.isNotBlank() -> mime.substringAfter('/').uppercase()
                else -> "FILE"
            }
            PickedFileItem(
                id = "pk_${UUID.randomUUID().toString().take(8)}",
                name = name,
                sizeBytes = size,
                sizeLabel = formatBytes(size),
                category = category,
                mimeLabel = mimeLabel,
                contentUri = file.absolutePath,
            )
        }
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1024L * 1024L * 1024L -> String.format("%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
            b >= 1024L * 1024L -> String.format("%.1f MB", b / (1024.0 * 1024.0))
            b >= 1024L -> String.format("%.1f KB", b / 1024.0)
            else -> "$b B"
        }
    }
}
