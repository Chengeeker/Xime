@file:Suppress("DEPRECATION")

package com.kingzcheung.xime.password

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillId
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class BitwardenAutofillService : AutofillService() {
    companion object {
        private const val SAVE = "offer_save"
        private const val PREFS = "xime_bitwarden_options"
        private const val FORM = "xime.autofill.form"

        fun saveEnabled(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SAVE, true)

        fun setSaveEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(SAVE, enabled).apply()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val job = scope.launch {
            val response = try {
                if (cancellationSignal.isCanceled) return@launch
                response(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (isActive && !cancellationSignal.isCanceled) callback.onSuccess(response)
        }
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    private suspend fun response(request: FillRequest): FillResponse? {
        val repo = BitwardenVaultRepository
        val initial = repo.status(this)
        if (!initial.configured) return null
        val account = AutofillAccount(initial.email, initial.serverUrl)
        val fill = request.fillContexts.lastOrNull() ?: return null
        val target = LoginStructure.read(this, fill)?.target ?: return null
        if (!initial.unlocked && !initial.biometric && target.fields.fillIds.isNotEmpty()) repo.resumeSession(this)
        val session = repo.sessionId.value
        val status = repo.status(this)
        if (!account.current(this)) return null
        val result = FillResponse.Builder()
        val source = target.source
        val fields = target.fields
        var hasContent = false
        if (saveEnabled(this)) {
            val previous = LoginStructure.previousUsername(this, target, request.fillContexts)
            val prior = previous?.target?.fields?.username
            val info = loginSaveInfo(fields, prior, source.uri)
            if (info != null) {
                val key = AutofillTickets.track(AutofillForm(target, account, prior))
                result.setClientState(Bundle().apply { putString(FORM, key) }).setSaveInfo(info)
                hasContent = true
            }
        }
        val ids = fields.fillIds
        if (ids.isNotEmpty()) {
            val focused = if (Build.VERSION.SDK_INT >= 29) fill.focusedId else null
            if (!status.unlocked) {
                val ticket = AutofillTicket(target, account, focused)
                result.addDataset(offer(request, ticket, "解锁 Xime 密码库", 0))
                hasContent = true
            } else {
                val matches = repo.unlockedItems().asSequence().filter { target.accepts(it) }.distinctBy { it.id }.take(13).toList()
                matches.take(12).forEachIndexed { index, login ->
                    val ticket = AutofillTicket(target, account, focused, login.id)
                    result.addDataset(offer(request, ticket, AutofillLabel(login).suggestion(index), index))
                    hasContent = true
                }
                if (matches.size > 12) {
                    val ticket = AutofillTicket(target, account, focused)
                    result.addDataset(offer(request, ticket, "更多匹配的登录条目", 12))
                }
            }
        }
        return if (hasContent && session == repo.sessionId.value && account.current(this)) result.build() else null
    }

    private fun offer(request: FillRequest, ticket: AutofillTicket, label: String, index: Int): Dataset {
        val text = label.take(96).replace('\n', ' ').replace('\r', ' ')
        val presentation = menuItem(text)
        val dataset = Dataset.Builder(presentation).setAuthentication(launchTicket(ticket).intentSender)
        val inline = if (Build.VERSION.SDK_INT >= 30) inline(request, index, text) else null
        for (id in ticket.target.fields.fillIds) {
            if (Build.VERSION.SDK_INT >= 30 && inline != null) dataset.setValue(id, null, presentation, inline)
            else dataset.setValue(id, null)
        }
        return dataset.build()
    }

    @RequiresApi(30)
    @SuppressLint("RestrictedApi")
    private fun inline(request: FillRequest, index: Int, text: String): InlinePresentation? = runCatching {
        val hints = request.inlineSuggestionsRequest ?: return null
        if (index >= hints.maxSuggestionCount) return null
        val specs = hints.inlinePresentationSpecs
        val spec = specs.getOrNull(index) ?: specs.lastOrNull() ?: return null
        if (UiVersions.INLINE_UI_VERSION_1 !in UiVersions.getVersions(spec.style)) return null
        val settings = PendingIntent.getActivity(
            this, 0, Intent(this, BitwardenProviderSettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val content = InlineSuggestionUi.newContentBuilder(settings).setTitle(text)
            .setSubtitle("Xime · Bitwarden").setContentDescription("选择 $text").build()
        InlinePresentation(content.slice, spec, false)
    }.getOrNull()

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        scope.launch {
            val ticket = try {
                saveTicket(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (!isActive) return@launch
            when {
                !saveEnabled(this@BitwardenAutofillService) -> callback.onSuccess()
                ticket == null -> callback.onFailure("无法确认登录表单，请检查输入或在 Xime 中手动保存。")
                ticket.values?.alreadySaved(ticket.target.source, BitwardenVaultRepository.unlockedItems()) == true -> callback.onSuccess()
                else -> {
                    val intent = runCatching { this@BitwardenAutofillService.launchTicket(ticket).intentSender }.getOrNull()
                    if (intent == null) callback.onFailure("保存请求已失效，请重试。")
                    else callback.onSuccess(intent)
                }
            }
        }
    }

    private fun saveTicket(request: SaveRequest): AutofillTicket? {
        if (!saveEnabled(this)) return null
        val key = request.clientState?.getString(FORM) ?: return null
        val record = AutofillTickets.redeem(key) ?: return null
        if (!record.account.current(this)) return null
        val current = LoginStructure.read(this, request.fillContexts.lastOrNull() ?: return null) ?: return null
        if (!record.target.matches(current.target)) return null
        val previous = LoginStructure.previousUsername(this, record.target, request.fillContexts)
        val prior = record.priorUsername?.let { id ->
            if (previous == null || previous.target.fields.username != id) return null
            previous.value(id)
        }
        val values = record.target.fields.save(current::value, prior) ?: return null
        return AutofillTicket(record.target, record.account, values = values)
    }
}

internal fun Context.menuItem(label: String): RemoteViews =
    RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
        setTextViewText(android.R.id.text1, label)
    }

internal fun loginSaveInfo(fields: LoginForm<AutofillId>, prior: AutofillId?, source: String): SaveInfo? {
    val secret = fields.savePassword
    val user = fields.username ?: prior
    if (secret == null) {
        if (Build.VERSION.SDK_INT < 29 || user == null) return null
        return SaveInfo.Builder(SaveInfo.SAVE_DATA_TYPE_USERNAME, arrayOf(user))
            .setFlags(SaveInfo.FLAG_DELAY_SAVE).build()
    }
    val types = SaveInfo.SAVE_DATA_TYPE_PASSWORD or (if (user != null) SaveInfo.SAVE_DATA_TYPE_USERNAME else 0)
    val required = listOfNotNull(secret, fields.confirm).toTypedArray()
    val builder = SaveInfo.Builder(types, required)
        .setFlags(SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE)
        .setDescription("将在 Xime 中确认保存到 Bitwarden\n$source")
    if (user != null && user !in required) builder.setOptionalIds(arrayOf(user))
    return builder.build()
}

internal fun Context.autofillIntent(token: String) =
    Intent(this, BitwardenAutofillActivity::class.java).setData(Uri.fromParts("xime-autofill", token, null))

private fun Context.launchTicket(ticket: AutofillTicket): PendingIntent {
    val token = AutofillTickets.issue(ticket)
    val intent = autofillIntent(token)
    return PendingIntent.getActivity(this, 0, intent, ticket.launchFlags(Build.VERSION.SDK_INT))
}

internal fun AutofillTicket.launchFlags(sdk: Int): Int = when {
    !canReopen -> PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
    sdk >= 31 -> PendingIntent.FLAG_MUTABLE
    else -> 0
}
