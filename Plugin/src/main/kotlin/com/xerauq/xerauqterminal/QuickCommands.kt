package com.xerauq.xerauqterminal

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Log
import java.net.URLEncoder


internal object QuickCommands {
    internal const val NATIVE_LAUNCH_FAILED = "Android could not launch a compatible Files app or folder picker."

    internal enum class AdbFolderResult { OPENED, UNAVAILABLE, LAUNCH_FAILED }

    private const val INTERNAL_STORAGE = "/storage/emulated/0"
    const val PROJECTS = "$INTERNAL_STORAGE/Android/data/com.tyron.code/files/codeassist/projects"
    private val storageRoots = listOf(INTERNAL_STORAGE, "/storage/self/primary", "/sdcard", "/mnt/sdcard")

    data class Preset(val name: String, val path: String)

    fun presets(project: String): List<Preset> = listOf(
        Preset("Open System Files App", PROJECTS),
        Preset("Open Current Project", project),
        Preset("Open Downloads", "$INTERNAL_STORAGE/Download"),
        Preset("Open Documents", "$INTERNAL_STORAGE/Documents"),
        Preset("Open Internal Storage", INTERNAL_STORAGE),
        Preset("Open Android Data", "$INTERNAL_STORAGE/Android/data"),
        Preset("Open Pictures", "$INTERNAL_STORAGE/Pictures"),
        Preset("Open Camera Folder", "$INTERNAL_STORAGE/DCIM/Camera")
    )

    fun openFolder(path: String): String {
        val uri = folderUri(path)
        return "adb shell am start -a android.intent.action.VIEW -d \"$uri\" -t \"vnd.android.document/directory\""
    }

    internal fun adbFolderCommands(path: String): List<String> {
        val direct = openFolder(path).removePrefix("adb shell ")
        val packages = listOf(
            "com.google.android.documentsui",
            "com.android.documentsui",
            "com.sec.android.app.myfiles",
            "com.google.android.apps.nbu.files"
        )
        return buildList {
            add(direct)
            packages.forEach { add("$direct -p $it") }
            add("am start -a android.intent.action.MAIN -c android.intent.category.APP_FILES")
            packages.take(2)
                .forEach { add("am start -a android.intent.action.MAIN -n $it/com.android.documentsui.files.FilesActivity") }
            packages.forEach { add("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $it") }
        }
    }

    internal fun adbFolderLaunchSucceeded(exit: Int, output: String): Boolean =
        exit == 0 && output.lineSequence().none { line ->
            val value = line.trim()
            value.startsWith("Error", ignoreCase = true) ||
                    value.startsWith("Exception", ignoreCase = true) ||
                    value.contains("unable to resolve Intent", ignoreCase = true) ||
                    value.contains("Permission Denial", ignoreCase = true)
        }

    private fun folderUri(path: String): String {
        require(path.none { it.isISOControl() }) { "Folder path cannot contain control characters." }
        val root = storageRoots.firstOrNull { path == it || path.startsWith("$it/") }
            ?: throw IllegalArgumentException("Enter an absolute internal storage path, such as /sdcard/Download.")
        val segments = mutableListOf<String>()
        for (segment in path.removePrefix(root).split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    require(segments.isNotEmpty()) { "Folder path cannot leave internal storage." }
                    segments.removeAt(segments.lastIndex)
                }

                else -> segments.add(segment)
            }
        }

        val documentId = URLEncoder.encode("primary:${segments.joinToString("/")}", "UTF-8")
            .replace("+", "%20")
        return "content://com.android.externalstorage.documents/document/$documentId"
    }

    internal fun hasConnectedDevice(report: String): Boolean = report.lineSequence().any { line ->
        val fields = line.trim().split(Regex("\\s+"))
        fields.size >= 2 && validEndpoint(fields[0]) && fields[1] == "device"
    }

    fun adbAvailable(cancel: Cancellation): Boolean {
        if (cancel.cancelled) return false
        return try {
            val report = StringBuilder()
            val exit = TerminalHost.getBridge().runAdb(listOf("devices"), ToolOutput { report.append(it) }, cancel)
            !cancel.cancelled && exit == 0 && hasConnectedDevice(report.toString())
        } catch (e: Exception) {
            if (!cancel.cancelled) Log.w("XerauqTerminal", "Quick folder ADB check failed", e)
            false
        } catch (e: LinkageError) {
            if (!cancel.cancelled) Log.w("XerauqTerminal", "Quick folder ADB dependency unavailable", e)
            false
        }
    }

    fun openFolderNative(context: Context, path: String): String? {
        val uri = Uri.parse(folderUri(path))
        val documentId = uri.lastPathSegment.orEmpty().removePrefix("primary:")
        val restricted = Build.VERSION.SDK_INT >= 30 && listOf("Android/data", "Android/obb").any {
            documentId.equals(it, ignoreCase = true) || documentId.startsWith("$it/", ignoreCase = true)
        }

        fun launch(intent: Intent): Boolean = try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }

        val directNotice =
            if (restricted) "Files opened without ADB. If the folder is unavailable, you can use ADB manually." else null
        if (launch(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "vnd.android.document/directory"))) {
            return directNotice
        }

        val systemPackages =
            listOf("com.google.android.documentsui", "com.android.documentsui", "com.sec.android.app.myfiles")
        val alternativePackages = listOf("com.google.android.apps.nbu.files")
        for (packageName in systemPackages + alternativePackages) {
            if (launch(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "vnd.android.document/directory")
                        .setPackage(packageName)
                )
            ) {
                return directNotice
            }
        }

        if (launch(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_FILES))) {
            return "Files opened without ADB. Navigate to the folder manually, or use ADB if needed."
        }

        for (packageName in listOf("com.google.android.documentsui", "com.android.documentsui")) {
            if (launch(
                    Intent(Intent.ACTION_MAIN).setClassName(
                        packageName,
                        "com.android.documentsui.files.FilesActivity"
                    )
                )
            ) {
                return "Files opened without ADB. Navigate to the folder manually, or use ADB if needed."
            }
        }

        for (packageName in systemPackages + alternativePackages) {
            if (launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName))) {
                return "Files opened without ADB. Navigate to the folder manually, or use ADB if needed."
            }
        }

        if (Build.VERSION.SDK_INT >= 21) {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            if (Build.VERSION.SDK_INT >= 26) picker.putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri)
            if (launch(picker)) {
                return "Android folder picker opened. Browse available folders or press Back. If needed, use ADB manually."
            }
        }
        return NATIVE_LAUNCH_FAILED
    }
}
