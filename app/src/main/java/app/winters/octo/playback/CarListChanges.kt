package app.winters.octo.playback

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow

// Says which car list changed after it was answered, when a list fetched
// behind it (a whole album, an artist's top songs) came back changing it.
// It holds no listener: the playback service collects `changes` while it
// runs, and with nothing collecting a change is dropped, as no car can be
// told of it then. While one collects, no change is lost, however many come
// before it takes them.
@Singleton
class CarListChanges @Inject constructor() {
    private val flow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = Int.MAX_VALUE)

    // The car ids of lists that changed, as they change.
    val changes: SharedFlow<String> = flow.asSharedFlow()

    // How many collect now.
    val subscriptionCount: StateFlow<Int> get() = flow.subscriptionCount

    fun changed(id: String) {
        flow.tryEmit(id)
    }
}
