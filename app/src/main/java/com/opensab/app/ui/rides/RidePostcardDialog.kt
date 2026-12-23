package com.opensab.app.ui.rides

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensab.app.R
import com.opensab.app.ui.common.ModalBottomSheet
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.rides.map.RideRamp
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.cos

/**
 * Preview and local PNG export of a shareable ride postcard, drawn with [rememberGraphicsLayer]
 * from the privacy-trimmed track so nothing hidden leaves the phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RidePostcardDialog(
    title: String,
    dateLine: String,
    state: RideDetailUiState,
    locale: Locale,
    onDismiss: () -> Unit,
    onShareError: () -> Unit,
    mapSnapshot: ImageBitmap? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val graphicsLayer = rememberGraphicsLayer()
    var exporting by remember { mutableStateOf(false) }
    var backgroundPhoto by remember(mapSnapshot) { mutableStateOf(mapSnapshot) }
    var isMapBackground by remember(mapSnapshot) { mutableStateOf(mapSnapshot != null) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val decoded = decodeBoundedPhoto(context, uri)?.asImageBitmap()
                if (decoded != null) {
                    backgroundPhoto = decoded
                    isMapBackground = false
                }
            }
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = { if (!exporting) onDismiss() }, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .drawWithContent {
                        val postcard = this
                        graphicsLayer.record { postcard.drawContent() }
                        drawLayer(graphicsLayer)
                    },
            ) {
                RidePostcardCanvas(title, dateLine, state, locale, backgroundPhoto, isMapBackground)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    enabled = !exporting,
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = OpenSabShapes.Control,
                    onClick = {
                        if (backgroundPhoto != null) {
                            backgroundPhoto = null
                            isMapBackground = false
                        } else {
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    },
                ) {
                    Icon(
                        if (backgroundPhoto != null) Icons.Default.Close else Icons.Default.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(if (backgroundPhoto != null) R.string.rides_postcard_remove_photo else R.string.rides_postcard_add_photo),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    enabled = !exporting,
                    modifier = Modifier.weight(1.25f).height(50.dp),
                    shape = OpenSabShapes.Control,
                    onClick = {
                        exporting = true
                        scope.launch {
                            try {
                                val bitmap = graphicsLayer.toImageBitmap().asAndroidBitmap()
                                val file = savePostcardPng(context, state.document?.id ?: "ride", bitmap)
                                onDismiss()
                                ShareRide.launch(context, file, "image/png", ShareRide.Action.SEND)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                // A capture, a write or a missing share target: the sheet stays usable.
                                Log.e(failure, "Ride postcard export failed")
                                onShareError()
                            } finally {
                                exporting = false
                            }
                        }
                    },
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.rides_postcard_share), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun RidePostcardCanvas(
    title: String,
    dateLine: String,
    state: RideDetailUiState,
    locale: Locale,
    backgroundPhoto: ImageBitmap? = null,
    isMapBackground: Boolean = false,
) {
    val document = state.document
    val summary = document?.summary
    val postcard = state.postcard
    val bgBrush = Brush.verticalGradient(listOf(Color(0xFF0E141B), Color(0xFF17202A)))
    val photoScrim = Brush.verticalGradient(
        0f to Color.Black.copy(alpha = 0.52f),
        0.45f to Color.Black.copy(alpha = 0.24f),
        1f to Color.Black.copy(alpha = 0.80f),
    )
    val shape = OpenSabShapes.Card

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bgBrush)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape),
    ) {
        if (backgroundPhoto != null) {
            Image(
                bitmap = backgroundPhoto,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            Box(Modifier.matchParentSize().background(photoScrim))
        }
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(dateLine.takeIf(String::isNotBlank), document?.vehicleName?.takeIf(String::isNotBlank)).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(
                        meta,
                        color = Color.White.copy(alpha = 0.68f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                "OpenSAB",
                color = Color(0xFF82B1FF),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
            )
        }

        Spacer(Modifier.height(12.dp))

        if (isMapBackground && backgroundPhoto != null) {
            // The live map snapshot already carries the rendered route; leave a clean window over it.
            Spacer(Modifier.fillMaxWidth().aspectRatio(1.45f))
        } else {
            // Privacy-trimmed route trace.
            Canvas(Modifier.fillMaxWidth().aspectRatio(1.45f)) {
                val bounds = postcard?.bounds ?: return@Canvas
                val segments = postcard.segments
                if (segments.isEmpty()) return@Canvas

                val pad = 16.dp.toPx()
                val midLat = (bounds.minLatitude + bounds.maxLatitude) / 2.0
                val cosLat = cos(Math.toRadians(midLat)).coerceAtLeast(0.1)
                val spanLon = ((bounds.maxLongitude - bounds.minLongitude) * cosLat).coerceAtLeast(1e-6)
                val spanLat = (bounds.maxLatitude - bounds.minLatitude).coerceAtLeast(1e-6)
                val availW = (size.width - pad * 2).coerceAtLeast(1f)
                val availH = (size.height - pad * 2).coerceAtLeast(1f)
                val scale = minOf(availW / spanLon.toFloat(), availH / spanLat.toFloat())
                val drawnW = spanLon.toFloat() * scale
                val drawnH = spanLat.toFloat() * scale
                val offsetX = (size.width - drawnW) / 2f
                val offsetY = (size.height - drawnH) / 2f

                fun project(lat: Double, lon: Double): Offset = Offset(
                    x = offsetX + ((lon - bounds.minLongitude) * cosLat).toFloat() * scale,
                    y = offsetY + (bounds.maxLatitude - lat).toFloat() * scale,
                )

                val traceBrush = Brush.horizontalGradient(
                    RideRamp.STOPS.map { Color(it.second) },
                )
                for (seg in segments) {
                    val path = Path().apply {
                        val first = project(seg.first().latitude, seg.first().longitude)
                        moveTo(first.x, first.y)
                        for (p in seg.drop(1)) {
                            val pt = project(p.latitude, p.longitude)
                            lineTo(pt.x, pt.y)
                        }
                    }
                    drawPath(path, Color.Black.copy(alpha = 0.45f), style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(path, traceBrush, style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                val start = segments.first().first()
                val end = segments.last().last()
                val startPt = project(start.latitude, start.longitude)
                val endPt = project(end.latitude, end.longitude)
                drawCircle(Color.White, radius = 5.5.dp.toPx(), center = startPt)
                drawCircle(Color(0xFF00C853), radius = 3.8.dp.toPx(), center = startPt)
                drawCircle(Color.White, radius = 5.5.dp.toPx(), center = endPt)
                drawCircle(Color(0xFFE53935), radius = 3.8.dp.toPx(), center = endPt)
            }
        }

        if (summary != null) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                PostcardMetric(
                    label = stringResource(R.string.rides_detail_distance),
                    value = RideFormat.distance(summary.distanceMeters, state.unit, locale),
                )
                PostcardMetric(
                    label = stringResource(R.string.rides_detail_duration),
                    value = RideFormat.duration(summary.durationMillis),
                )
                val thirdLabel = if (summary.elevation.gainMeters != null && summary.elevation.gainMeters!! >= 10.0) {
                    stringResource(R.string.rides_detail_climb)
                } else {
                    stringResource(R.string.rides_detail_average)
                }
                val thirdValue = if (summary.elevation.gainMeters != null && summary.elevation.gainMeters!! >= 10.0) {
                    RideFormat.meters(summary.elevation.gainMeters!!, locale)
                } else {
                    summary.averageMovingSpeedMps?.let { RideFormat.speed(it, state.unit, locale) } ?: "—"
                }
                PostcardMetric(label = thirdLabel, value = thirdValue)
            }
        }

        val elevation = postcard?.elevation.orEmpty()
        if (elevation.size >= 2) {
            Spacer(Modifier.height(10.dp))
            Canvas(Modifier.fillMaxWidth().height(34.dp)) {
                val top = 4.dp.toPx()
                val h = (size.height - top).coerceAtLeast(1f)
                val step = size.width / (elevation.size - 1)
                val line = Path().apply {
                    moveTo(0f, top + h * (1f - elevation.first()))
                    elevation.forEachIndexed { i, v ->
                        if (i > 0) lineTo(i * step, top + h * (1f - v))
                    }
                }
                val area = Path().apply {
                    addPath(line)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(
                    area,
                    Brush.verticalGradient(listOf(Color(0xFF82B1FF).copy(alpha = 0.35f), Color.Transparent)),
                )
                drawPath(line, Color(0xFF82B1FF), style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        }
    }
}

@Composable
private fun PostcardMetric(label: String, value: String) {
    Column {
        Text(value, color = Color.White, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.Bold)
        Text(label, color = Color.White.copy(alpha = 0.65f), style = MaterialTheme.typography.labelSmall)
    }
}

/** Decodes a gallery photo no larger than the card needs, upright as the camera took it. */
private suspend fun decodeBoundedPhoto(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder applies the EXIF orientation itself.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val target = PostcardPhoto.scaled(info.size.width, info.size.height)
                decoder.setTargetSize(target.width, target.height)
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val opts = BitmapFactory.Options().apply { inSampleSize = PostcardPhoto.sampleSize(bounds.outWidth, bounds.outHeight) }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Log.w("Postcard photo decode failed: %s", failure.javaClass.simpleName)
        null
    }
}

private suspend fun savePostcardPng(context: Context, rideId: String, bitmap: Bitmap): File = withContext(Dispatchers.IO) {
    val dir = ShareRide.cacheDir(context).apply { mkdirs() }
    val safe = rideId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
    val file = File(dir, "opensab-ride-$safe.png")
    file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
    file
}
