package com.kingzcheung.xime.password

import android.app.assist.AssistStructure
import android.content.Context
import android.os.Build
import android.service.autofill.FillContext
import android.view.View
import android.view.autofill.AutofillId

internal class AutofillTarget(
    val source: VerifiedCaller,
    val fields: LoginForm<AutofillId>,
) {
    fun matches(other: AutofillTarget?) = other != null && source == other.source && fields == other.fields

    fun accepts(login: BitwardenLoginItem) = source.matches(login.uris) && login.password.isNotEmpty() &&
        (fields.password != null || (fields.username != null && login.username.isNotBlank()))

    fun recheck(context: Context) = source == CredentialTrust.autofill(
        context, source.packageName, source.webHost, if (source.webHost == null) null else "https",
    )
}

internal class LoginStructure private constructor(
    val target: AutofillTarget,
    private val nodes: Map<AutofillId, AssistStructure.ViewNode>,
) {
    fun value(id: AutofillId): String? {
        val value = nodes[id]?.autofillValue ?: return null
        if (!value.isText) return null
        return value.textValue?.takeIf { it.length <= 10_000 }?.toString()
    }

    companion object {
        fun read(context: Context, fill: FillContext): LoginStructure? =
            read(context, fill.structure, if (Build.VERSION.SDK_INT >= 29) fill.focusedId else null)

        fun read(context: Context, structure: AssistStructure, focus: AutofillId? = null): LoginStructure? {
            val packageName = structure.activityComponent?.packageName ?: return null
            if (packageName == context.packageName || structure.windowNodeCount !in 1..16) return null
            val parser = LoginTree(focus)
            repeat(structure.windowNodeCount) { index ->
                val root = structure.getWindowNodeAt(index).rootViewNode
                parser.visit(root, LoginTree.Page(index), 0)
            }
            val page = parser.selectedPage() ?: return null
            val source = CredentialTrust.autofill(context, packageName, page.domain, page.scheme) ?: return null
            val fields = parser.fields[page] ?: return null
            val form = LoginForm.parse(fields.map { it.id to it.role }) ?: return null
            return LoginStructure(AutofillTarget(source, form), fields.associate { it.id to it.node })
        }

        fun previousUsername(context: Context, current: AutofillTarget, fills: List<FillContext>): LoginStructure? {
            if (current.fields.username != null || current.fields.savePassword == null || fills.size < 2) return null
            val prior = read(context, fills[fills.size - 2]) ?: return null
            val fields = prior.target.fields
            if (current.source != prior.target.source || fields.savePassword != null ||
                fields.username == null || fields.username == current.fields.savePassword) return null
            return prior
        }
    }
}

private class LoginTree(private val focus: AutofillId?) {
    data class Page(val window: Int, val domain: String? = null, val scheme: String? = null, val form: Int = 0)
    class Field(val id: AutofillId, val role: LoginRole, val node: AssistStructure.ViewNode)
    val fields = mutableMapOf<Page, MutableList<Field>>()
    private var focused: Page? = null
    private var count = 0

    fun selectedPage(): Page? = focused ?: if (focus == null) fields.keys.singleOrNull() else null

    fun visit(node: AssistStructure.ViewNode, parent: Page, depth: Int) {
        count++
        require(depth <= 96 && count <= 4096)
        if (node.visibility != View.VISIBLE) return
        val html = node.htmlInfo
        val page = when {
            node.webDomain != null || node.webScheme != null -> Page(
                parent.window, node.webDomain ?: parent.domain,
                node.webScheme ?: parent.scheme.takeIf { node.webDomain == parent.domain }, parent.form,
            )
            else -> parent
        }.let { if (html?.tag.equals("form", true)) it.copy(form = count) else it }
        val id = node.autofillId
        if (id != null && ((focus != null && id == focus) || (focus == null && node.isFocused))) {
            require(focused == null || focused == page)
            focused = page
        }
        if (id != null && node.isEnabled &&
            (node.autofillType == View.AUTOFILL_TYPE_TEXT || node.autofillHints?.isNotEmpty() == true ||
                node.inputType != 0 || html?.tag.equals("input", true))) {
            val attrs = html?.attributes.orEmpty()
            fun attr(name: String) = attrs.firstOrNull { it.first.equals(name, true) }?.second?.take(160)
            val type = attr("type")?.lowercase()
            if (type != "hidden") {
                val hints = node.autofillHints.orEmpty().take(24) + listOfNotNull(attr("autocomplete"))
                val labels = listOfNotNull(node.hint, node.idEntry, attr("name"), attr("id"), attr("placeholder"))
                LoginRoles.classify(hints, labels, node.inputType, type)?.let { role ->
                    fields.getOrPut(page) { mutableListOf() }.add(Field(id, role, node))
                }
            }
        }
        for (index in 0 until node.childCount) visit(node.getChildAt(index), page, depth + 1)
    }
}
