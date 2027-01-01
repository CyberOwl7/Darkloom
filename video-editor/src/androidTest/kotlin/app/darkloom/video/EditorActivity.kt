package app.darkloom.video

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import java.io.File

/**
 * Opens the editor on one file, for trying it on someone's phone without going through their photos:
 *
 *     adb push clip.mp4 /sdcard/Android/data/app.darkloom.video.test/files/
 *     adb shell am start -n app.darkloom.video.test/app.darkloom.video.EditorActivity --es video clip.mp4
 *
 * `--es add other.mp4` joins a second video on, and `--es music song.m4a` adds music. Both start a new edit.
 */
class EditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        fun file(name: String): Uri? = intent.getStringExtra(name)?.let { Uri.fromFile(File(getExternalFilesDir(null), it)) }
        val video = checkNotNull(file("video")) { "Give a file name with --es video" }
        val files = VideoFiles(this)
        val added = file("add")
        val music = file("music")
        if (added != null || music != null) {
            val info = checkNotNull(files.readVideo(video)) { "Cannot read $video" }
            val edit = VideoEdit(listOf(info.clip.copy(id = 1)), info.width, info.height)
                .add(listOfNotNull(added?.let { files.readVideo(it)?.clip }))
            files.save(video, edit.copy(music = music?.let(files::readMusic)))
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface { VideoEditorScreen(video, onClose = ::finish) }
            }
        }
    }
}
