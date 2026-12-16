# Google account and YouTube playlist authorization

This document records the implementation plan for the Google integration in ViTune.

## Keep two permissions separate

1. **Google sign-in** identifies the user to ViTune. A Credential Manager Google ID token is an identity assertion; it is not a YouTube Data API access token.
2. **YouTube authorization** must separately request the least-privilege YouTube Data API OAuth scope. For playlist reading, start with `https://www.googleapis.com/auth/youtube.readonly`. Playlist creation or modification requires broader write access and must be requested only when that feature is implemented.

Do not mark YouTube as connected merely because Google sign-in succeeded.

## Google Cloud setup required before end-to-end testing

- Create or select a Google Cloud project.
- Enable YouTube Data API v3.
- Configure the OAuth consent screen / Google Auth Platform.
- Create an Android OAuth client using the exact application ID and the signing certificate SHA-1 used by the APK being tested.
- If Credential Manager Sign in with Google is used, also configure a Web application client ID for the server client ID value.
- Keep client IDs in project configuration/resources; never commit client secrets, refresh tokens, or user tokens.

The app's Gradle configuration currently derives its application ID from `project.group` plus `.android`; the root Gradle group must be checked before registering the OAuth Android client. Debug, nightly, and release variants may have different application IDs and signing certificates.

## Implementation sequence

1. Add Google Identity's `googleid` dependency and implement Credential Manager sign-in.
2. Implement YouTube authorization as a separate consent flow.
3. Store authorization state securely and handle expiry, revocation, and sign-out.
4. Add read-only playlist import first and verify API behavior.
5. Only then evaluate playlist write operations and conflict-safe two-way sync.

## Important API limitation

YouTube Data API playlist endpoints expose YouTube playlists and playlist items; they are not a complete YouTube Music application API. Do not promise full parity with YouTube Music features. Two-way sync must be limited to operations supported by the official API and tested for quota, ownership, and permission errors.

## Current repository observations

- Credential Manager and its Play Services adapter are already declared in the version catalog and used by the app.
- Piped sessions are handled separately in the existing Sync settings. Preserve that behavior.
- No Google Identity `googleid` dependency was present during the initial inspection.
- The app uses separate debug, nightly, and release build variants. OAuth registration must match the exact installed variant.
