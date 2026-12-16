package com.efira.app.update

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import androidx.profileinstaller.DeviceProfileWriter
import androidx.profileinstaller.ProfileInstaller
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes an APK's dex metadata (base.dm): its Baseline Profile, passed to the installer next to the APK so Android
 * compiles the profiled methods during install. Without it the first run is interpreted and JIT-compiled until
 * profileinstaller writes the profile, and compiling happens later (MIUI: when the app is first left; elsewhere at
 * night).
 *
 * Made on the phone from the downloaded, already verified APK: the profile is in its assets, and the result matches
 * what the build puts into app-release.dm (profile in this Android's format, plus metadata). Nothing extra is
 * published or downloaded, and the profile cannot belong to another APK. Android still checks it against the APK's
 * dex checksums and ignores a mismatch.
 */
internal object DexMetadata {
    private const val TAG = "EfiraUpdate"
    private const val PROFILE = "dexopt/baseline.prof"
    private const val METADATA = "dexopt/baseline.profm"

    /** Writes [dm] for [apk]; false (and no file) when the APK carries no profile or it cannot be read. */
    fun write(context: Context, apk: File, dm: File): Boolean {
        val profile = File(dm.path + ".prof")
        val part = File(dm.path + ".part")
        return try {
            val assets = assetsOf(context, apk)
            transcode(assets, profile)
            part.outputStream().use { out -> pack(profile.readBytes(), assets.open(METADATA).use { it.readBytes() }, out) }
            dm.delete()
            check(part.renameTo(dm)) { "rename" }
            Log.i(TAG, "profile of ${apk.name}: ${dm.length()} bytes")
            true
        } catch (e: Exception) {
            Log.w(TAG, "profile of ${apk.name}", e)
            dm.delete()
            false
        } finally {
            profile.delete()
            part.delete()
        }
    }

    /** Writes the zip Android reads, with the same entries as AGP's app-release.dm. */
    internal fun pack(profile: ByteArray, metadata: ByteArray, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in listOf("primary.prof" to profile, "primary.profm" to metadata)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    /** The assets of an APK that is not installed. */
    private fun assetsOf(context: Context, apk: File) = context.packageManager.run {
        val info = checkNotNull(getPackageArchiveInfo(apk.path, 0)?.applicationInfo) { "not an APK" }
        info.sourceDir = apk.path
        info.publicSourceDir = apk.path
        getResourcesForApplication(info).assets
    }

    /**
     * Transcodes the APK's profile (Android 9 format) into this Android's format with profileinstaller's own writer,
     * pointed at another APK's assets and at our file instead of the app's current profile. An empty APK name makes the
     * dex "classes.dex" in the profile, as AGP does; Android renames it on install.
     */
    @SuppressLint("RestrictedApi")
    private fun transcode(assets: android.content.res.AssetManager, to: File) {
        var trouble = ""
        val callback = object : ProfileInstaller.DiagnosticsCallback {
            override fun onDiagnosticReceived(code: Int, data: Any?) = Unit
            override fun onResultReceived(code: Int, data: Any?) {
                if (code != ProfileInstaller.RESULT_INSTALL_SUCCESS) trouble = "result $code ${data ?: ""}"
            }
        }
        val writer = DeviceProfileWriter(assets, Runnable::run, callback, "", PROFILE, METADATA, to)
        check(writer.deviceAllowsProfileInstallerAotWrites()) { "no profile for this Android: $trouble" }
        check(writer.read().transcodeIfNeeded().write()) { "not written: $trouble" }
        check(to.length() > 0) { "empty" }
    }
}
