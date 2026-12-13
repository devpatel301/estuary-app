package chat.estuary.ui.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import java.io.File
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


/**
 * An animated (Lottie) sticker from [file], playing on a loop; [fallback] (its still picture)
 * while it loads, or if it can't be read.
 */
@Composable
fun AndroidLottieSticker(path: String, modifier: Modifier = Modifier, fallback: @Composable () -> Unit) {
    val file = remember(path) { File(path) }
    val json by produceState<String?>(null, file) {
        value = withContext(Dispatchers.IO) { stickerAnimationJson(file.path) }
    }
    val animation = json
    if (animation == null) {
        fallback()
        return
    }
    val composition by rememberLottieComposition(LottieCompositionSpec.JsonString(animation), cacheKey = file.path)
    val ready = composition
    if (ready == null) {
        fallback()
    } else {
        LottieAnimation(ready, iterations = LottieConstants.IterateForever, modifier = modifier)
    }
}
