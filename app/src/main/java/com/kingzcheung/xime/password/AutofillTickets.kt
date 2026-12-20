package com.kingzcheung.xime.password

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.autofill.AutofillId
import java.util.UUID

internal class AutofillAccount(private val email: String, private val server: String) {
    fun current(context: Context): Boolean {
        val status = BitwardenVaultRepository.status(context)
        return status.configured && status.email == email && status.serverUrl == server
    }
}

internal class AutofillForm(
    val target: AutofillTarget,
    val account: AutofillAccount,
    val priorUsername: AutofillId?,
    val started: Long = SystemClock.elapsedRealtime(),
)

internal class AutofillTicket(
    val target: AutofillTarget,
    val account: AutofillAccount,
    val focus: AutofillId? = null,
    val itemId: String? = null,
    val values: FormValues? = null,
    val issuedAt: Long = SystemClock.elapsedRealtime(),
) {
    fun valid(context: Context) =
        fresh(issuedAt, SystemClock.elapsedRealtime()) &&
            account.current(context) && (values == null || BitwardenAutofillService.saveEnabled(context))

    companion object {
        const val TTL = 120_000L
        fun fresh(issuedAt: Long, now: Long) = now >= issuedAt && now - issuedAt in 0 until TTL
    }
}

// 由 Activity 的 ViewModel 持有，旋转屏幕或重新解锁不会重置提交状态。
internal class AutofillSubmission {
    private var submittedSession: Long? = null
    val consumed get() = submittedSession != null

    fun start(session: Long): Boolean {
        if (consumed) return false
        submittedSession = session
        return true
    }

    // 仅由 PasswordSaveScreen 在服务端明确未写入且结果确定时回调。
    fun knownFailure(session: Long) {
        if (submittedSession == session) submittedSession = null
    }
}

internal class SingleUseStore<T : Any>(private val capacity: Int) {
    private val pending = linkedMapOf<String, T>()

    @Synchronized
    fun put(value: T): String {
        if (pending.size >= capacity) pending.remove(pending.keys.first())
        val token = UUID.randomUUID().toString()
        pending[token] = value
        return token
    }

    @Synchronized
    fun take(token: String): T? = pending.remove(token)
}

internal object AutofillTickets {
    private val requests = SingleUseStore<AutofillTicket>(64)
    private val forms = SingleUseStore<AutofillForm>(64)
    private val handler = Handler(Looper.getMainLooper())

    private const val SAVE_WINDOW = 15 * 60_000L

    fun track(form: AutofillForm): String {
        val token = forms.put(form)
        handler.postDelayed({ forms.take(token) }, SAVE_WINDOW)
        return token
    }

    fun redeem(token: String) = forms.take(token)?.takeIf {
        SystemClock.elapsedRealtime() - it.started in 0 until SAVE_WINDOW
    }

    fun issue(ticket: AutofillTicket): String {
        val token = requests.put(ticket)
        // 延时任务仅保留随机编号，不捕获填写内容。
        handler.postDelayed({ requests.take(token) }, AutofillTicket.TTL)
        return token
    }

    fun take(token: String): AutofillTicket? = requests.take(token)?.takeIf {
        AutofillTicket.fresh(it.issuedAt, SystemClock.elapsedRealtime())
    }
}
