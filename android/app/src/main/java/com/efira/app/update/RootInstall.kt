package com.efira.app.update

/** The shell script that installs an update as root ([Updater] runs it detached, since the install ends the app). */
internal object RootInstall {
    /** Longest wait for MIUI's post-install compile (see [script]) before the app is opened anyway. */
    private const val COMPILE_WAIT_S = 4

    /** pm output for a successful install: "Success", or "Completed with warning(s)" (Android 17, profile rejected). */
    private const val INSTALLED = "*Success*|*Completed*"

    /**
     * Streams the APK into pm through a pipe, as Magisk installs its own app, so pm never reads the app's files. With
     * [dm] (the APK's profile, [DexMetadata]) it installs a two-file session; if Android rejects that, the APK alone.
     * `pm`'s answer is logged under [tag]. [open] runs after a success; with [waitForCode], once the code is compiled
     * or after [COMPILE_WAIT_S] at most. MIUI (Android 12) compiles in installd after the install, and anything started
     * before that runs uncompiled; on slower phones the app waits for the rest ([Updater.compilingAtLaunch]). Elsewhere
     * compiling is part of the install.
     *
     * Contains no single quotes: the caller wraps it in them.
     */
    fun script(pkg: String, apk: String, apkSize: Long, dm: String?, dmSize: Long, tag: String, open: String, waitForCode: Boolean): String = buildString {
        append("out=; ")
        if (dm != null) {
            append("id=\$(pm install-create -r -i $pkg -S ${apkSize + dmSize} 2>/dev/null | tr -dc 0-9); ")
            append("if [ -n \"\$id\" ]; then ")
            append("cat $apk | pm install-write -S $apkSize \$id base.apk - >/dev/null 2>&1 && ")
            append("cat $dm | pm install-write -S $dmSize \$id base.dm - >/dev/null 2>&1 && ")
            append("out=\$(pm install-commit \$id 2>&1); ")
            append("case \"\$out\" in $INSTALLED) ;; *) log -t $tag \"root pm with the profile: \$out\"; pm install-abandon \$id >/dev/null 2>&1 ;; esac; ")
            append("fi; ")
        }
        append("case \"\$out\" in $INSTALLED) ;; *) out=\$(cat $apk | pm install -r -i $pkg -S $apkSize 2>&1) ;; esac; ")
        append("log -t $tag \"root pm: \$out\"; ")
        append("case \"\$out\" in $INSTALLED) ")
        // The bracket keeps pgrep from matching this script itself.
        if (dm != null && waitForCode) append("n=0; while [ \$n -lt ${COMPILE_WAIT_S * 2} ] && pgrep -f \"[d]ex2oat.*/$pkg-\" >/dev/null; do sleep 0.5; n=\$((n+1)); done; ")
        append("$open ;; esac")
    }
}
