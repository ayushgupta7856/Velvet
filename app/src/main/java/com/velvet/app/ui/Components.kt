package com.velvet.app.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velvet.app.core.data.model.Persona

/** Loads (and caches) a character's bundled portrait from assets/portraits/<id>.webp|jpg. */
object Portraits {
    private val cache = HashMap<String, ImageBitmap?>()

    fun load(context: Context, id: String, avatarPath: String = ""): ImageBitmap? = synchronized(cache) {
        if (avatarPath.isNotBlank()) {
            val f = java.io.File(avatarPath)
            if (f.exists()) return@synchronized cache.getOrPut("$id@${f.lastModified()}") {
                runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull()
            }
        }
        cache.getOrPut(id) {
            listOf("webp", "jpg", "png").firstNotNullOfOrNull { ext ->
                runCatching {
                    context.assets.open("portraits/$id.$ext").use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
                }.getOrNull()
            }
        }
    }
}

@Composable
fun rememberPortrait(p: Persona): ImageBitmap? {
    val ctx = LocalContext.current
    return remember(p.id, p.avatarPath) { Portraits.load(ctx, p.id, p.avatarPath) }
}

/** Character avatar: her portrait when bundled, otherwise a gradient with initials. */
@Composable
fun Avatar(p: Persona, size: Dp = 48.dp, online: Boolean = false, modifier: Modifier = Modifier) {
    val accent = Color(p.accent)
    val portrait = rememberPortrait(p)
    Box(modifier.size(size)) {
        if (portrait != null) {
            Image(portrait, p.name, Modifier.size(size).clip(CircleShape), contentScale = ContentScale.Crop)
        } else Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.55f), Color(0xFF2B1B3A)))),
            contentAlignment = Alignment.Center,
        ) {
            val initials = p.name.split(" ").filter { it.isNotBlank() && it.first().isLetter() }
                .take(2).joinToString("") { it.first().uppercase() }
            Text(initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.36f).sp)
        }
        if (online) {
            Box(
                Modifier
                    .size(size * 0.26f)
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(Color(0xFF3DDC84))
                    .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
            )
        }
    }
}
