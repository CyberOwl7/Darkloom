package app.darkloom

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import app.darkloom.core.Look
import app.darkloom.engine.PhotoRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SCREEN_SIZE = 1600

@Composable
fun PhotoTab(look: Look) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var uri by remember { mutableStateOf<Uri?>(null) }
    var small by remember { mutableStateOf<Bitmap?>(null) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { if (it != null) uri = it }

    LaunchedEffect(uri) {
        val picked = uri ?: return@LaunchedEffect
        small = attempt({ status = it }) { decode(context, picked, SCREEN_SIZE) }
    }
    LaunchedEffect(small, look) {
        val photo = small ?: return@LaunchedEffect
        attempt({ status = it }) { PhotoRenderer().render(photo, look) }?.let { shown = it }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        shown?.let {
            Image(it.asImageBitmap(), "Photo with the look", Modifier.weight(1f).fillMaxWidth())
        }
        Row {
            Button(onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }) {
                Text("Choose photo")
            }
            TextButton(
                enabled = uri != null && !saving,
                onClick = {
                    val picked = uri ?: return@TextButton
                    scope.launch {
                        saving = true
                        status = "Saving at full size"
                        attempt({ status = it }) {
                            val start = System.nanoTime()
                            val photo = PhotoRenderer().render(decode(context, picked, null), look)
                            save(context, photo)
                            "Saved ${photo.width} x ${photo.height} in ${(System.nanoTime() - start) / 1_000_000} ms"
                        }?.let { status = it }
                        saving = false
                    }
                },
            ) { Text("Save copy") }
        }
        Text(status)
    }
}

/** Runs [work] off the main thread and turns a failure into a message on screen. */
private suspend fun <T> attempt(onError: (String) -> Unit, work: () -> T): T? = try {
    withContext(Dispatchers.Default) { work() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    onError("Failed: ${e.message}")
    null
} catch (e: OutOfMemoryError) {
    onError("This photo is too large for the phone's memory")
    null
}

private fun decode(context: Context, uri: Uri, longestSide: Int?): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = maxOf(info.size.width, info.size.height)
        if (longestSide != null && longest > longestSide) {
            decoder.setTargetSize(
                maxOf(1, info.size.width * longestSide / longest),
                maxOf(1, info.size.height * longestSide / longest),
            )
        }
    }

private fun save(context: Context, photo: Bitmap) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "Darkloom_${System.currentTimeMillis()}.jpg")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Darkloom")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val target = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(resolver.openOutputStream(target)).use {
            check(photo.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "The photo could not be encoded" }
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(target, values, null, null)
    } catch (e: Exception) {
        resolver.delete(target, null, null)
        throw e
    }
}
