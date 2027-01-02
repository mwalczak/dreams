package com.mwalczak.dreams.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The longer side, in pixels. */
private const val LONGEST = 1600
/** One row of the database has to fit in what Android reads at once. */
private const val HEAVIEST = 900_000

/** The picture turned the right way up, made smaller, and without what the camera wrote in the file, such as the place. */
internal fun readPhoto(from: ContentResolver, uri: Uri): ByteArray {
    var side = LONGEST
    while (true) {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(from, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = side.toFloat() / max(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
        }
        val jpeg = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
        if (jpeg.size <= HEAVIEST) return jpeg
        side = side * 3 / 4
    }
}

@Composable
fun Photos(aboutId: String, journal: Journal, store: JournalStore) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    var problem by remember { mutableStateOf<String?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    // The system's own picker: the app sees only what was picked, and needs no permission.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { picked ->
        scope.launch {
            problem = null
            picked.forEach { uri ->
                try {
                    store.addPhoto(aboutId, withContext(Dispatchers.IO) { readPhoto(resolver, uri) })
                } catch (_: IOException) {
                    problem = "Nie udało się odczytać zdjęcia."
                } catch (_: SecurityException) {
                    problem = "Nie udało się odczytać zdjęcia."
                }
            }
        }
    }
    val photos = journal.photosOf(aboutId)
    Section("Zdjęcia", Modifier.padding(horizontal = EDGE), { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, "Dodaj zdjęcia") {
        Wrong(problem)
        if (photos.isEmpty()) Quiet("Zdjęcia zapisują się w dzienniku, zmniejszone i bez informacji o miejscu.")
        Wrapped {
            photos.forEachIndexed { i, photo -> key(photo.id) {
                val picture = pictureOf(photo.id, journal, store)
                Box(
                    Modifier.padding(bottom = BESIDE).size(104.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(onClickLabel = "Powiększ", role = Role.Button) { open = photo.id },
                    Alignment.Center,
                ) {
                    if (picture != null) Image(picture, "Zdjęcie ${i + 1}", Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                    else Quiet("Czeka na pobranie", Modifier.padding(BESIDE))
                }
            } }
        }
    }
    open?.takeIf { id -> photos.any { it.id == id } }?.let { id ->
        var deleting by remember { mutableStateOf(false) }
        AlertDialog(
            { open = null }, { TextButton({ open = null }) { Text("Zamknij") } },
            dismissButton = {
                TextButton({ if (deleting) { open = null; scope.launch { store.deletePhoto(id) } } else deleting = true }) {
                    Text(if (deleting) "Tak, usuń zdjęcie" else "Usuń", color = MaterialTheme.colorScheme.error)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
                    pictureOf(id, journal, store)?.let { Image(it, "Zdjęcie", Modifier.fillMaxWidth().heightIn(max = 520.dp), contentScale = ContentScale.Fit) } ?: Quiet("Zdjęcie pobierze się przy następnej synchronizacji.")
                }
            },
        )
    }
}

/** Null until it is read, or while it is still only on the server. */
@Composable
private fun pictureOf(id: String, journal: Journal, store: JournalStore): ImageBitmap? {
    val picture by produceState<ImageBitmap?>(null, id, id in journal.photosHere) {
        value = withContext(Dispatchers.IO) { store.photo(id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    }
    return picture
}
