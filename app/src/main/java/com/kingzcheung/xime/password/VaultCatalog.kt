package com.kingzcheung.xime.password

import com.kingzcheung.xime.password.VaultBrowseFilter.Kind

internal val allEntries = VaultBrowseFilter("全部条目")
internal val favorites = VaultBrowseFilter("收藏", Kind.Favorites)
internal val codes = VaultBrowseFilter("验证码", Kind.Totp)
internal val archive = VaultBrowseFilter("归档", Kind.Archived)
internal val trash = VaultBrowseFilter("回收站", Kind.Trash)

internal enum class VaultOrder(val title: String) {
    Favorite("收藏优先"), Name("按名称"), Recent("最近修改"),
}

internal class VaultCatalog(contents: VaultContents) {
    private val entries = contents.entries
    private val counts = mutableMapOf<VaultBrowseFilter, Int>()
    private val typeCounts = mutableMapOf<Int, Int>()
    private val folderCounts = mutableMapOf<String, Int>()
    val types: List<VaultBrowseFilter>
    val folders: List<VaultBrowseFilter>

    init {
        fun add(filter: VaultBrowseFilter) { counts[filter] = count(filter) + 1 }
        for (entry in entries) {
            when {
                entry.deleted -> add(trash)
                entry.archived -> add(archive)
                else -> {
                    add(allEntries)
                    if (entry.favorite) add(favorites)
                    if (codes.accepts(entry)) add(codes)
                    typeCounts[entry.type] = typeCounts.getOrDefault(entry.type, 0) + 1
                    folderCounts[entry.folderId] = folderCounts.getOrDefault(entry.folderId, 0) + 1
                }
            }
        }
        val usual = listOf(1, 3, 4, 2, 5, 6, 7, 8)
        types = (usual + (typeCounts.keys - usual.toSet()).sorted()).map { type ->
            VaultBrowseFilter(BitwardenEntryCodec.typeNames[type] ?: "其他类型 ($type)", Kind.Type, type)
        }
        val known = contents.folders
        folders = ((known.keys + folderCounts.keys) - "").map { id ->
            VaultBrowseFilter(known[id]?.ifBlank { null } ?: "未命名文件夹", Kind.Folder, folderId = id)
        }.sortedBy { it.title.lowercase() } + VaultBrowseFilter("无文件夹", Kind.Folder)
    }

    fun count(filter: VaultBrowseFilter): Int = when (filter.kind) {
        Kind.Type -> typeCounts[filter.type]
        Kind.Folder -> folderCounts[filter.folderId]
        else -> counts[filter]
    } ?: 0

    fun results(filter: VaultBrowseFilter, query: String, order: VaultOrder): List<BitwardenVaultEntry> {
        val text = query.trim()
        val matches = entries.filter { entry ->
            filter.accepts(entry) && (text.isEmpty() || entry.title.contains(text, true) ||
                (entry.unavailableReason.isEmpty() && (entry.values["username"].orEmpty().contains(text, true) ||
                    entry.uris.any { it.publicAddress().contains(text, true) })))
        }
        // The repository already returns the stable favorites-first order.
        return when (order) {
            VaultOrder.Favorite -> matches
            VaultOrder.Name -> matches.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            VaultOrder.Recent -> matches.sortedByDescending { it.revision }
        }
    }
}

private fun String.publicAddress(): String =
    substringBefore('?').substringBefore('#').substringAfterLast('@')

internal fun newVaultDraft(filter: VaultBrowseFilter?, folders: Map<String, String>): BitwardenVaultEntry =
    BitwardenVaultEntry(
        type = filter?.type?.takeIf { it in BitwardenEntryCodec.fields } ?: 1,
        favorite = filter == favorites,
        folderId = filter?.folderId?.takeIf { it in folders }.orEmpty(),
    )
