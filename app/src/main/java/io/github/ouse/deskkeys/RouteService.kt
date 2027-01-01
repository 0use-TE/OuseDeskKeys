package io.github.ouse.deskkeys

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.RemoteException
import androidx.compose.runtime.mutableStateOf

class RouteService : Service() {
    companion object {
        const val RDP = "io.github.ouse.ouserdp"
        val status = mutableStateOf("等待远程会话")
        val route = RouteState<IBinder>()
    }

    private var death: IBinder.DeathRecipient? = null
    private val endpoint = object : IKeyRoute.Stub() {
        override fun setRoute(owner: IBinder, mode: Int, displayId: Int) =
            configure(owner, mode, displayId, intArrayOf())

        override fun configure(owner: IBinder, mode: Int, displayId: Int, localShortcuts: IntArray): Boolean {
            if (localShortcuts.size > 128) return false
            val uid = Binder.getCallingUid()
            if (packageManager.checkSignatures(uid, applicationInfo.uid) != PackageManager.SIGNATURE_MATCH ||
                packageManager.getPackagesForUid(uid)?.contains(RDP) != true || mode !in -1..2) return false
            synchronized(route) {
                if (mode == -1) {
                    release(owner)
                    return true
                }
                if (route.owner != owner) {
                    val recipient = IBinder.DeathRecipient { synchronized(route) { release(owner) } }
                    try { owner.linkToDeath(recipient, 0) } catch (_: RemoteException) { return false }
                    route.owner?.let { release(it) }
                    death = recipient
                }
                route.update(owner, mode, displayId, localShortcuts.toSet())
                status.value = when (mode) {
                    1 -> "远程键盘接管中"
                    2 -> "正在检测远程按键"
                    else -> "已连接 · 本地快捷键可用"
                }
                return DeskState.prefs(this@RouteService).getBoolean("cooperate", true) && DeskState.connected.value
            }
        }
    }

    private fun release(token: IBinder) {
        if (!route.release(token)) return
        death?.let { runCatching { token.unlinkToDeath(it, 0) } }
        death = null
        status.value = "等待远程会话"
    }

    override fun onBind(intent: Intent) = endpoint
    override fun onDestroy() {
        synchronized(route) { route.owner?.let { release(it) } }
        super.onDestroy()
    }
}
