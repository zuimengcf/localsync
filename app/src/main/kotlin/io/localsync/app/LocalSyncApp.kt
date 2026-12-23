package io.localsync.app

import android.app.Application
import android.os.Build

class LocalSyncApp : Application() {
    val settingsRepo: SettingsRepository by lazy { SettingsRepository(this) }
    @Volatile
    private var hubError: Throwable? = null
    private var hubRef: Hub? = null

    val hubOrNull: Hub?
        get() {
            hubRef?.let { return it }
            synchronized(this) {
                hubRef?.let { return it }
                return runCatching { Hub(this) }
                    .onSuccess { hubRef = it }
                    .onFailure {
                        hubError = it
                        android.util.Log.e("localsync", "Hub init failed", it)
                    }
                    .getOrNull()
            }
        }

    fun hubErrorMessage(): String {
        val e = hubError ?: return S(R.string.startup_failed_unknown)
        return "${e.javaClass.simpleName}: ${e.message.orEmpty()}"
    }

    val hub: Hub
        get() = hubOrNull ?: throw IllegalStateException(
            S(R.string.startup_failed_hub_reason, hubErrorMessage()),
            hubError
        )

    override fun onCreate() {
        super.onCreate()
        instance = this
        runCatching { CrashLog.install(this) }
        runCatching { adoptSystemAppLanguage() }
        runCatching {
            java.util.Locale.setDefault(Lang.locale(Lang.current(this)) ?: java.util.Locale.getDefault())
        }
    }

    private fun adoptSystemAppLanguage() {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            val l = getSystemService(android.app.LocaleManager::class.java).applicationLocales
            val tag = if (l.isEmpty) "system" else when (l[0].language) {
                "zh" -> "zh-CN"; "en" -> "en"; "ar" -> "ar"; else -> return
            }
            if (settingsRepo[SettingsRegistry.language] != tag) settingsRepo.set(SettingsRegistry.language, tag)
        }
    }

    fun homeRestart() {
        runCatching {
            val i = packageManager.getLaunchIntentForPackage(packageName)
            if (i != null) {
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                startActivity(i)
            }
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    companion object {
        lateinit var instance: LocalSyncApp
            private set
        val hub get() = instance.hub
        val settings get() = instance.settingsRepo
    }
}
