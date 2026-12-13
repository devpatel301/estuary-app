package chat.estuary.ui.timeline

import chat.estuary.EstuaryApplication

/** [Translator] on Android: [Translation] (on-device, or the Translate app). */
class AndroidTranslator(private val app: EstuaryApplication) : Translator {
    override val available: Boolean get() = Translation.available(app)
    override fun translate(text: String) = Translation.translate(app, app.appScope, text)
    override val shown get() = Translation.shown
    override fun dismiss() = Translation.dismiss()
}
