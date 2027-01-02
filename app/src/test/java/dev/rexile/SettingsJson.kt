package dev.rexile

import dev.rexile.core.RexJson
import dev.rexile.data.Settings

fun encodeSettings(s: Settings): String = RexJson.encodeToString(Settings.serializer(), s)
fun decodeSettings(s: String): Settings = RexJson.decodeFromString(Settings.serializer(), s)
