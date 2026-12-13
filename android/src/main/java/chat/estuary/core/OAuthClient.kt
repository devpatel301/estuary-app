package chat.estuary.core

/**
 * How Estuary identifies itself to OAuth 2.0 authorization servers (Matrix Authentication
 * Service) when signing in.
 *
 * MAS only accepts a custom-scheme redirect for native apps when the scheme is the reverse-DNS of
 * [CLIENT_URI]'s host: `https://estuary.devs.surf` → `surf.devs.estuary`. The scheme must also
 * match the intent filter on MainActivity in AndroidManifest.xml. The policy and logo addresses
 * have to be on the same host (MAS checks); there are no terms of service.
 */
internal object OAuthClient {
    const val CLIENT_NAME = "Estuary"
    const val CLIENT_URI = "https://estuary.devs.surf"
    const val REDIRECT_SCHEME = "surf.devs.estuary"
    const val REDIRECT_URI = "$REDIRECT_SCHEME:/oauth/callback"

    val config = OAuthClientConfig(
        clientName = CLIENT_NAME,
        clientUri = CLIENT_URI,
        redirectUri = REDIRECT_URI,
        policyUri = "$CLIENT_URI/privacy",
        tosUri = null,
        logoUri = "$CLIENT_URI/favicon.svg",
    )
}
