package dev.vexa.vpn.ui.cores

/**
 * Cores page display order: the required cores first -- zeptun,
 * Xray, sing-box and hev (the tunnel bridge) -- tagged "Required",
 * then every other core in its catalog order. sing-box is required
 * because Xray configs with sing-box outbounds run it as a sidecar
 * and sing-box profiles need it directly.
 */
object CoreDisplayOrder {
    /** Required core ids, in the order they lead the list. */
    val requiredIds: List<String> = listOf("zeptun", "xray", "singbox", "hev")

    fun isRequired(coreId: String): Boolean = coreId in requiredIds

    fun <T> sorted(items: List<T>, idOf: (T) -> String): List<T> =
        items.sortedBy { item ->
            val index = requiredIds.indexOf(idOf(item))
            if (index >= 0) index else requiredIds.size
        }
}
