package org.matrix.teesim

import android.os.FileObserver
import java.io.File

/**
 * Flat-file configuration, OSS-style. Instead of a WebUI-owned config.json with named profiles,
 * this build reads three plain files from [Const.DATA_DIR]:
 *
 *   keybox.xml           the attestation keybox (required)
 *   target.txt           one package name per line; '#' comments; an optional trailing '!' or '?'
 *                        (TrickyStore-style mode suffix) is accepted and ignored
 *   security_patch.txt   the security patch level, either a single bare date applied to all three
 *                        levels, or key=value lines: all= / system= / vendor= / boot=
 *
 * They are compiled into a single patch-mode profile ("default") that every downstream consumer
 * (Scope, resolve, the TA push) treats exactly as it treated a WebUI profile. Validation failures
 * throw [ConfigException]; the caller keeps the last-good config on failure.
 */
object ConfigStore {

    class ConfigException(message: String) : Exception(message)

    /** One profile, resolved from the flat files. Shape kept identical to the old WebUI profile. */
    data class ProfileConfig(
        val id: String,
        val keybox: String, // relative to Const.DATA_DIR
        val mode: String, // "patch" | "generation"
        val patchSystem: String,
        val patchVendor: String,
        val patchBoot: String,
        val osVersion: String,
        val brand: String,
        val device: String,
        val product: String,
        val manufacturer: String,
        val model: String,
        val serial: String,
        val imei: String,
        val meid: String,
        val imei2: String,
        val verifiedBootHash: String,
        val apps: List<String>,
        val autoIncludeNewApps: Boolean,
        val applyProperties: Boolean,
    )

    data class Config(
        val version: Int,
        val profiles: List<ProfileConfig>,
    )

    private const val KEYBOX_FILE = "keybox.xml"
    private const val TARGET_FILE = "target.txt"
    private const val PATCHLEVEL_FILE = "security_patch.txt"

    /** The default targets used when target.txt is missing or empty. */
    private val DEFAULT_APPS = listOf("com.google.android.gms", "com.android.vending")

    /** Build the single flat-file profile. Throws [ConfigException] when the keybox is missing. */
    fun load(): Config {
        val dir = File(Const.DATA_DIR)

        val keyboxFile = File(dir, KEYBOX_FILE)
        if (!keyboxFile.isFile)
            throw ConfigException("keybox not found at ${keyboxFile.absolutePath}")

        // target.txt -> apps[]. Accept and strip the TrickyStore-style '!'/'?' suffixes so an
        // existing OSS target.txt drops straight in; this build runs one patch-mode profile, so the
        // per-entry mode they encode is not used.
        val apps = ArrayList<String>()
        val targetFile = File(dir, TARGET_FILE)
        if (targetFile.isFile) {
            targetFile.readLines().forEach { raw ->
                var line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                if (line.endsWith("!") || line.endsWith("?")) line = line.dropLast(1).trim()
                if (line.isNotEmpty()) apps.add(line)
            }
        }
        if (apps.isEmpty()) {
            apps.addAll(DEFAULT_APPS)
            SystemLogger.warning(
                "ConfigStore: $TARGET_FILE missing or empty; targeting the default app set $DEFAULT_APPS"
            )
        }

        // security_patch.txt -> patch levels. Either a single bare date (applied to all three) or
        // key=value lines (all/system/vendor/boot). An empty system patch means "reuse the
        // harvested value"; vendor/boot fall back to the conventional YYYY-MM-05 template.
        var all = ""
        var sys = ""
        var ven = ""
        var boot = ""
        val patchFile = File(dir, PATCHLEVEL_FILE)
        if (patchFile.isFile) {
            val lines =
                patchFile
                    .readLines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("[") }
            if (lines.size == 1 && '=' !in lines[0]) {
                all = lines[0]
            } else {
                for (l in lines) {
                    val i = l.indexOf('=')
                    if (i <= 0) continue
                    val k = l.substring(0, i).trim().lowercase()
                    val v = l.substring(i + 1).trim()
                    when (k) {
                        "all" -> all = v
                        "system" -> sys = v
                        "vendor" -> ven = v
                        "boot" -> boot = v
                    }
                }
            }
        }
        val patchSystem = if (sys.isNotEmpty()) sys else all
        val patchVendor = if (ven.isNotEmpty()) ven else if (all.isNotEmpty()) all else "YYYY-MM-05"
        val patchBoot = if (boot.isNotEmpty()) boot else if (all.isNotEmpty()) all else "YYYY-MM-05"

        val profile =
            ProfileConfig(
                id = "default",
                keybox = KEYBOX_FILE,
                mode = "patch",
                patchSystem = patchSystem,
                patchVendor = patchVendor,
                patchBoot = patchBoot,
                osVersion = "",
                brand = "",
                device = "",
                product = "",
                manufacturer = "",
                model = "",
                serial = "",
                imei = "",
                meid = "",
                imei2 = "",
                verifiedBootHash = "",
                apps = apps,
                autoIncludeNewApps = false,
                applyProperties = false,
            )
        SystemLogger.info(
            "ConfigStore: loaded flat-file config (${apps.size} target(s), patch mode)"
        )
        return Config(1, listOf(profile))
    }

    private var observer: FileObserver? = null

    /**
     * Watch the data dir for keybox / target.txt / security_patch.txt changes and invoke [onChange].
     * Uses the directory-level FileObserver (editors write via a temp file + rename).
     */
    fun watch(onChange: () -> Unit) {
        File(Const.DATA_DIR).mkdirs()
        val mask = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.DELETE
        observer =
            object : FileObserver(File(Const.DATA_DIR), mask) {
                override fun onEvent(event: Int, path: String?) {
                    path ?: return
                    if (
                        path == TARGET_FILE ||
                            path == PATCHLEVEL_FILE ||
                            path.endsWith(".xml")
                    ) {
                        SystemLogger.info("ConfigStore: change detected in $path")
                        onChange()
                    }
                }
            }
        observer?.startWatching()
        SystemLogger.info("ConfigStore: watching ${Const.DATA_DIR} for config/keybox changes")
    }
}
