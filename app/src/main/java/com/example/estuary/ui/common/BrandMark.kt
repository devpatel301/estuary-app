package com.example.estuary.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.estuary.R

/** The Estuary mark on its brand tile, matching the launcher icon. Decorative. */
@Composable
fun BrandMark(modifier: Modifier = Modifier, size: Dp = 72.dp) {
    val gradient = Brush.linearGradient(
        listOf(colorResource(R.color.estuary_glow), colorResource(R.color.estuary_ember)),
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .background(gradient, RoundedCornerShape(size * 0.3f)),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_estuary_mark),
            contentDescription = null,
            tint = colorResource(R.color.estuary_mark),
            // Glyph occupies 44/72 of the tile, like the launcher icon.
            modifier = Modifier.size(size * (52f / 72f)),
        )
    }
}
