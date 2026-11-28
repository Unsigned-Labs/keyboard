package `in`.unsigned.keyboard.packs

internal data class IncomingPack(val id: String, val kind: String, val version: String, val bytes: ByteArray)

internal data class ImportPlan(
    val revision: Long,
    val bundle: Boolean,
    val resources: List<IncomingPack>,
    val changed: List<IncomingPack>,
    val replacements: List<PackInfo>,
    val warnings: List<String>
) {
    fun requireApproval(currentRevision: Long, confirmed: Boolean) {
        check(revision == currentRevision) { "Resources changed while this file was open; import it again" }
        require(confirmed || replacements.isEmpty()) { "Confirm replacing installed resources" }
    }
}


internal fun describeImportPlan(
    revision: Long,
    bundle: Boolean,
    incoming: List<IncomingPack>,
    warnings: List<String>,
    installed: Map<String, PackInfo>,
    factory: Map<String, PackInfo>,
    installedBytes: (PackInfo) -> ByteArray?,
    compareVersions: (String, String) -> Int,
    sameContent: (ByteArray, ByteArray) -> Boolean
): ImportPlan {
    val changed = mutableListOf<IncomingPack>()
    val replacements = mutableListOf<PackInfo>()
    for (pack in incoming) {
        val active = installed[pack.id]
        val existing = active ?: factory[pack.id]
        require(existing == null || existing.kind == pack.kind) {
            "${pack.id} is already used by a different kind of resource"
        }
        if (active != null) {
            require(compareVersions(pack.version, active.version) >= 0) {
                "A newer version (${active.version}) of ${active.name} is already installed"
            }
            // A matching version isn't proof of matching content. Compare the original
            // objects (including unrecognized fields), not the engine's runtime projection.
            if (pack.version == active.version && installedBytes(active)?.let { sameContent(it, pack.bytes) } == true) {
                continue
            }
            // Verified content-addressed copies compare equal, even across JSON encodings.
            // A different object under a legacy hash-looking ID still needs approval.
            replacements += active
        }
        changed += pack
    }
    return ImportPlan(revision, bundle, incoming, changed, replacements, warnings.takeIf { changed.isNotEmpty() }.orEmpty())
}