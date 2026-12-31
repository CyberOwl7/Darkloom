package app.darkloom.search

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Reads the remaining photos while the phone charges. */
class IndexJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = CoroutineScope(Dispatchers.Main).launch {
            var failed = false
            try {
                PhotoIndex.get(this@IndexJob).update()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
            jobFinished(params, failed)
        }
        return true
    }

    /** Unplugged, or out of time. True asks Android to carry on later. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }
}
