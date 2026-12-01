package `in`.unsigned.keyboard

import `in`.unsigned.keyboard.packs.InputMethodInfo

/** A stale Android subtype must never enable, restore or download a pack. */
internal fun subtypeMethod(pack: String?, available: List<InputMethodInfo>): String? =
    available.firstOrNull { it.id == pack }?.id
