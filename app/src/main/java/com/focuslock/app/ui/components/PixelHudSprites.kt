package com.focuslock.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.min

/**
 * Zero-bitmap, zero-blur integer-grid Compose Canvas pixel sprite renderer.
 *
 * Snaps each cell step to an integer pixel size via `floor(min(w, h) / gridSize)`
 * so axis-aligned pixel edges remain sharp on 720p/1080p screens.
 */
@Composable
fun PixelGridSprite(
    grid: List<String>,
    palette: Map<Char, Color>,
    modifier: Modifier = Modifier
) {
    val rows = grid.size
    val cols = remember(grid) { grid.maxOfOrNull { it.length } ?: 0 }
    val gridSize = maxOf(rows, cols)

    Canvas(modifier = modifier.defaultMinSize(minWidth = 12.dp, minHeight = 12.dp)) {
        if (gridSize <= 0) return@Canvas

        val cellPx = floor(min(size.width, size.height) / gridSize.toFloat())
        if (cellPx <= 0f) return@Canvas

        val totalWidthPx = cellPx * cols
        val totalHeightPx = cellPx * rows
        val originX = floor((size.width - totalWidthPx) / 2f)
        val originY = floor((size.height - totalHeightPx) / 2f)
        val cellSize = Size(cellPx, cellPx)

        for (r in 0 until rows) {
            val row = grid[r]
            val y = originY + r * cellPx
            for (c in row.indices) {
                val color = palette[row[c]] ?: continue
                drawRect(
                    color = color,
                    topLeft = Offset(originX + c * cellPx, y),
                    size = cellSize
                )
            }
        }
    }
}

private val CROWN_GRID_12 = listOf(
    "............",
    ".....##.....",
    ".#...##...#.",
    ".##.+##+.##.",
    ".###+##+###.",
    ".##########.",
    ".##########.",
    ".##+####+##.",
    ".##########.",
    "..########..",
    "..########..",
    "............"
)

private val SHIELD_GRID_12 = listOf(
    "............",
    "..########..",
    ".##########.",
    ".##++++++##.",
    ".##++##++##.",
    ".##++##++##.",
    ".##++++++##.",
    "..########..",
    "..########..",
    "...######...",
    "....####....",
    ".....##....."
)

private val BOLT_GRID_12 = listOf(
    "............",
    "......####..",
    ".....####...",
    "....####....",
    "...####+....",
    "..#########.",
    "..########..",
    ".....+####..",
    "....####....",
    "...####.....",
    "..####......",
    "............"
)

private val LOCK_GRID_12 = listOf(
    "............",
    "....####....",
    "...##..##...",
    "...##..##...",
    "...##..##...",
    "..########..",
    "..########..",
    "..###++###..",
    "..###++###..",
    "..########..",
    "..########..",
    "............"
)

@Composable
private fun rememberTwoTonePalette(tint: Color): Map<Char, Color> = remember(tint) {
    mapOf(
        '#' to tint,
        '+' to tint.copy(alpha = 0.45f)
    )
}

/** 12x12 pixel crown sprite for Ready / Heavy Is The Crown states. */
@Composable
fun PixelCrownSprite(
    tint: Color,
    modifier: Modifier = Modifier
) {
    PixelGridSprite(
        grid = CROWN_GRID_12,
        palette = rememberTwoTonePalette(tint),
        modifier = modifier
    )
}

/** 12x12 pixel shield sprite for Active Protection / Shields tab. */
@Composable
fun PixelShieldSprite(
    tint: Color,
    modifier: Modifier = Modifier
) {
    PixelGridSprite(
        grid = SHIELD_GRID_12,
        palette = rememberTwoTonePalette(tint),
        modifier = modifier
    )
}

/** 12x12 pixel bolt sprite for Urge Reset / Focus pulse states. */
@Composable
fun PixelBoltSprite(
    tint: Color,
    modifier: Modifier = Modifier
) {
    PixelGridSprite(
        grid = BOLT_GRID_12,
        palette = rememberTwoTonePalette(tint),
        modifier = modifier
    )
}

/** 12x12 pixel padlock sprite for Active Window / Vault lock states. */
@Composable
fun PixelLockSprite(
    tint: Color,
    modifier: Modifier = Modifier
) {
    PixelGridSprite(
        grid = LOCK_GRID_12,
        palette = rememberTwoTonePalette(tint),
        modifier = modifier
    )
}
