package com.mek.carmusic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast

/** Receives PackageInstaller results and opens the system install confirmation activity. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val prefs = context.getSharedPreferences("music_ui", Context.MODE_PRIVATE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmIntent(intent)
                if (confirm == null) {
                    Toast.makeText(context, "无法打开系统安装界面", Toast.LENGTH_LONG).show()
                } else {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirm) }.onFailure {
                        Toast.makeText(context, "无法打开系统安装界面", Toast.LENGTH_LONG).show()
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                prefs.edit().putString("update_last_install_status", "更新安装完成").apply()
                Toast.makeText(context, "更新已安装", Toast.LENGTH_SHORT).show()
            }
            else -> {
                val reason = when (status) {
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "安装已取消"
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "系统阻止了本次安装"
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "安装包与已安装版本冲突"
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "签名或版本不兼容，无法覆盖安装"
                    PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "存储空间不足或无法写入"
                    else -> "更新安装失败"
                }
                val detail = if (message.isBlank()) reason else "$reason：$message"
                prefs.edit().putString("update_last_install_status", detail).apply()
                Toast.makeText(context, detail, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }

    companion object {
        const val ACTION_INSTALL = "com.mek.carmusic.action.UPDATE_INSTALL"
    }
}