package com.example.estuary.core

/**
 * How Estuary identifies itself to OAuth 2.0 authorization servers (Matrix Authentication
 * Service) when signing in.
 *
 * MAS only accepts a custom-scheme redirect for native apps when the scheme is the reverse-DNS of
 * [CLIENT_URI]'s host: `https://estuary.example.com` → `com.example.estuary`. The scheme must also
 * match the intent filter on MainActivity in AndroidManifest.xml.
 *
 * TODO(before release): replace example.com with a domain we control, and add policy/ToS URIs.
 */
internal object OAuthClient {
    const val CLIENT_NAME = "Estuary"
    const val CLIENT_URI = "https://estuary.example.com"
    const val REDIRECT_SCHEME = "com.example.estuary"
    const val REDIRECT_URI = "$REDIRECT_SCHEME:/oauth/callback"

    val config = OAuthClientConfig(
        clientName = CLIENT_NAME,
        clientUri = CLIENT_URI,
        redirectUri = REDIRECT_URI,
        policyUri = null,
        tosUri = null,
        logoUri = null,
    )
}
