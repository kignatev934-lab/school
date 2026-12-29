package com.school.schedule

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.widget.ImageView
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

private class IconChoice(val id: Int, val name: String, val image: Int)

private val ICONS = listOf(
    IconChoice(1, "Оранжевый", R.mipmap.ic_variant_1),
    IconChoice(2, "Градиент", R.mipmap.ic_variant_2),
    IconChoice(3, "Ночь", R.mipmap.ic_variant_3),
    IconChoice(4, "Контур", R.mipmap.ic_variant_4),
    IconChoice(6, "Полосы", R.mipmap.ic_variant_6),
    IconChoice(7, "Мята", R.mipmap.ic_variant_7),
    IconChoice(8, "Сирень", R.mipmap.ic_variant_8)
)

private fun setIcon(context: Context, id: Int) {
    val packages = context.packageManager
    fun set(choice: Int, state: Int) = packages.setComponentEnabledSetting(
        ComponentName(context, "com.school.schedule.Icon$choice"), state, PackageManager.DONT_KILL_APP
    )
    // Enable the new entry first, so the app never disappears from the launcher.
    set(id, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
    ICONS.filter { it.id != id }.forEach { set(it.id, PackageManager.COMPONENT_ENABLED_STATE_DISABLED) }
    context.getSharedPreferences("app_icon", Context.MODE_PRIVATE).edit().putInt("id", id).apply()
}

@Composable
fun IconPicker() {
    val context = LocalContext.current
    var selected by remember {
        mutableStateOf(context.getSharedPreferences("app_icon", Context.MODE_PRIVATE).getInt("id", 2))
    }
    ICONS.chunked(4).forEach { row ->
        Row(Modifier.fillMaxWidth()) {
            row.forEach { icon ->
                val outline = if (icon.id == selected) MaterialTheme.colors.primary else Color.Transparent
                Column(
                    Modifier.weight(1f).clickable {
                        if (icon.id != selected) {
                            selected = icon.id
                            setIcon(context, icon.id)
                        }
                    }.padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.border(2.dp, outline, MaterialTheme.shapes.small).padding(4.dp)) {
                        AndroidView(
                            factory = { ImageView(it).apply { setImageResource(icon.image) } },
                            modifier = Modifier.size(52.dp)
                        )
                    }
                    Text(icon.name, style = MaterialTheme.typography.caption, maxLines = 1)
                }
            }
            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
