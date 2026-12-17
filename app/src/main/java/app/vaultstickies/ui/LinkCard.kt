package app.vaultstickies.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vaultstickies.data.LinkPreviews
import app.vaultstickies.data.Preview

/**
 * A link that sits alone on a line, shown as a preview card (title,
 * description, image), like the desktop app. [onTitle] gets the page title
 * once it is known; [onRemove] shows an × that removes the card.
 */
@Composable
fun LinkCard(
    url: String,
    title: String,
    p: Paper,
    compact: Boolean,
    onTitle: ((Preview) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val uri = LocalUriHandler.current
    val preview by produceState(LinkPreviews.cached(url), url) { value = LinkPreviews.get(ctx, url) }
    val image by produceState<ImageBitmap?>(null, preview?.image) {
        value = preview?.image?.takeIf { it.isNotEmpty() }?.let { LinkPreviews.image(it)?.asImageBitmap() }
    }
    LaunchedEffect(preview) { preview?.let { onTitle?.invoke(it) } }
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(shape)
            .background(if (p.ink == PAPERS.getValue("charcoal").ink) p.swatch else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.55f))
            .clickable { runCatching { uri.openUri(url) } },
    ) {
        Column {
            image?.let {
                Image(
                    it, null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(if (compact) 90.dp else 140.dp),
                )
            }
            Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
                if (image == null) Icon(Icons.Outlined.Link, null, tint = p.faint, modifier = Modifier.padding(top = 2.dp, end = 8.dp).size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        preview?.title?.takeIf { it.isNotEmpty() } ?: title.ifEmpty { hostOf(url) },
                        color = p.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    val desc = preview?.description.orEmpty()
                    if (desc.isNotEmpty()) {
                        Text(desc, color = p.faint, fontSize = 12.sp, maxLines = if (compact) 2 else 3, overflow = TextOverflow.Ellipsis)
                    }
                    Text(preview?.site?.takeIf { it.isNotEmpty() } ?: hostOf(url), color = p.faint, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
        if (onRemove != null) {
            Icon(
                Icons.Filled.Close, "Remove link",
                tint = p.ink,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(50))
                    .background(p.paper.copy(alpha = 0.8f)).clickable(onClick = onRemove).padding(4.dp).size(16.dp),
            )
        }
    }
}
