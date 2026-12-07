package com.iproxy.app.ui.edex

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.core.content.res.ResourcesCompat
import com.iproxy.app.R

internal class EdexFonts(
    val medium: FontFamily,
    val light: FontFamily,
    val mono: FontFamily
)

@Composable
internal fun rememberEdexFonts(): EdexFonts {
    val context = LocalContext.current
    return remember(context) { loadEdexFonts(context) }
}

private var cachedFonts: EdexFonts? = null

private fun loadEdexFonts(context: Context): EdexFonts {
    cachedFonts?.let { return it }
    val app = context.applicationContext
    return EdexFonts(
        medium = FontFamily(stacked(app, R.font.united_sans_medium)),
        light = FontFamily(stacked(app, R.font.united_sans_light)),
        mono = FontFamily(stacked(app, R.font.fira_mono))
    ).also { cachedFonts = it }
}

/** United Sans / Fira 后面接 Noto Sans SC，中文节点名不再掉进系统缺字回退。 */
private fun stacked(context: Context, primaryRes: Int): Typeface {
    val primary = ResourcesCompat.getFont(context, primaryRes) ?: Typeface.DEFAULT
    val cjk = ResourcesCompat.getFont(context, R.font.noto_sans_sc) ?: return primary
    if (Build.VERSION.SDK_INT < 29) return primary
    return runCatching {
        val primaryFamily = android.graphics.fonts.FontFamily.Builder(
            android.graphics.fonts.Font.Builder(context.resources, primaryRes).build()
        ).build()
        val cjkFamily = android.graphics.fonts.FontFamily.Builder(
            android.graphics.fonts.Font.Builder(context.resources, R.font.noto_sans_sc).build()
        ).build()
        Typeface.CustomFallbackBuilder(primaryFamily)
            .addCustomFallback(cjkFamily)
            .build()
    }.getOrDefault(primary)
}
