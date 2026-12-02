# Spotify playback for Musical Bingo

Create a Spotify developer app and register this exact redirect URI:

`https://somoscardoso.com.br/api/v1/spotify/callback`

Configure these variables on the **API container**, then redeploy:

```text
SPOTIFY_CLIENT_ID=<your app client ID>
SPOTIFY_CLIENT_SECRET=<your app client secret>
SPOTIFY_REDIRECT_URI=https://somoscardoso.com.br/api/v1/spotify/callback
SPOTIFY_TOKEN_ENCRYPTION_KEY=<base64-encoded random 32-byte key>
APP_FRONTEND_URL=https://somoscardoso.com.br
```

Generate the encryption key locally with `openssl rand -base64 32`. Keep it with your other secrets and preserve it across deployments. Changing it makes stored Spotify tokens unreadable; users must reconnect. No secret belongs in a `NEXT_PUBLIC_*` variable. Credentials are optional: without them, manual playback still works.

If using Docker Compose, add these variables to `api.environment`; adding variables to Coolify alone does not pass them through a Compose service automatically:

```yaml
SPOTIFY_CLIENT_ID: ${SPOTIFY_CLIENT_ID:-}
SPOTIFY_CLIENT_SECRET: ${SPOTIFY_CLIENT_SECRET:-}
SPOTIFY_REDIRECT_URI: ${SPOTIFY_REDIRECT_URI:-https://somoscardoso.com.br/api/v1/spotify/callback}
SPOTIFY_TOKEN_ENCRYPTION_KEY: ${SPOTIFY_TOKEN_ENCRYPTION_KEY:-}
APP_FRONTEND_URL: ${APP_FRONTEND_URL:-https://somoscardoso.com.br}
```

The frontend proxies `/api/v1/*` to the API, including the callback. Keep both apps on the same Docker network and use the persistent API network alias in the frontend's API target. No new public API port is needed.

For local testing, register a separate HTTPS development callback (or Spotify's supported literal-loopback callback), set `SPOTIFY_REDIRECT_URI` to it, and keep `APP_FRONTEND_URL` pointing to the browser origin. OAuth state lives in the existing login session; the callback must reach that same session.

## Playing

1. Sign in, open Musical Bingo, and expand **Host a game**.
2. Connect Spotify. After returning, open the form again and choose Spotify playback.
3. Open Spotify on the DJ computer. Premium and access to the developer app are required. Configure the DJ account in the developer dashboard if the app uses restricted development access.
4. Refresh devices and select the DJ computer. Devices marked restricted cannot be selected.
5. The administrator maintains the shared `songs` table. The DJ does not import or edit music.
6. Configure the room rules. Choose an optional song-region filter. Matching catalog songs are eligible, with already played songs excluded.
7. Create the room, invite players, and prepare a round. **Start round** starts that song from the beginning in the selected Spotify app. The backend opens guesses after Spotify accepts playback.
8. **Stop and reveal**, or the configured server timer, pauses Spotify before revealing and awarding points. Failed pauses keep the answer hidden and guesses closed after the deadline. Check the DJ device and retry. Playback mode and device remain fixed after room creation.

Audio plays only on the DJ's selected Spotify device. Other players receive game state through the existing live updates; audio is not broadcast by this server. Spotify network delays mean timed playback is approximate. Keep the DJ app open and avoid operating it independently during a round. Account tokens are stored encrypted in MySQL; disconnecting removes the app's stored tokens (Spotify account settings can also revoke access).

OAuth and playback are covered by automated mock-provider tests. Live playback still needs a configured Spotify developer app and a real authorized Premium account.

References: [Authorization code flow](https://developer.spotify.com/documentation/web-api/tutorials/code-flow), [playback control](https://developer.spotify.com/documentation/web-api/reference/start-a-users-playback).

## Connection errors

A failed callback now displays an explanation in the Musical Bingo lobby, even if the creation form is closed. The API logs only a safe code after `Spotify account linking failed`, without callback URLs, authorization codes, tokens, or provider response bodies.

- `session_missing`, `state_invalid`, `state_expired`: sign in on the same hostname used by the callback and start a fresh connection in one tab.
- `token_401`: check the configured client ID and secret belong to the same Spotify developer app.
- `token_400`: verify the callback URI matches the server and developer dashboard. Start a fresh authorization rather than reloading a callback URL.
- `profile_403`: check the connected Spotify account is on the app allowlist and the app meets Spotify's development-mode Premium requirements.
- `token_429`, `profile_429`: wait before trying again.

Restart the API after updating its code or configuration. To report a failure, share only the displayed message or diagnostic code, omitting cookies, secrets, and OAuth callback query values.

## Shared song catalog

Flyway V17 removes the playlist tables and room playlist reference, preserving all songs and round history. Existing active rooms use the shared catalog; finished rooms remain finished. Deploy the API and frontend together.

Administrators add songs directly in MySQL. Required columns are `name`, `artist`, `release_year`, and `region`; `id` is generated automatically. For Spotify rooms, `link` must be a playable Spotify track URL, such as `https://open.spotify.com/track/<22-character-track-id>`. All songs matching the room's region filter need valid links before creating a Spotify room. Manual playback can use NULL links.

Allowed regions: `BRAZIL`, `LATAM`, `NORTH_AMERICA`, `EUROPE`, `ASIA_EASTERN`. Years must be between 1900 and the current year. Example for manual playback:

```sql
INSERT INTO songs (name, artist, release_year, region, link)
VALUES ('Song title', 'Artist name', 1999, 'BRAZIL', NULL);
```

Populate the catalog before creating rooms. Songs added while a room is active become eligible for its next rounds if they match its region filter. Do not delete songs referenced by rounds; their foreign keys preserve game history. Reaching the target awards a Bingo and resets only that player's category scores. A room ends when no unplayed songs matching its region filter remain. Deleting a room preserves the song catalog.

## Room privacy

The DJ can lock a room at creation or toggle its lock at any time in Room settings. Locked rooms are excluded from Available rooms and reject entry by room ID; new players must use the room code. Existing players and players added by the DJ keep access. Joining still happens between rounds. Public discovery never returns room codes.

V15 keeps previously created rooms locked to preserve their existing code-only entry. New rooms can be created unlocked to appear in Available rooms.

## Players without accounts

Between rounds, the DJ can add a player by name under Manage players and points. These players have no login or phone number, belong only to that room, and use the existing DJ point controls. Their points reset after Bingo like registered players. They never appear in registered-player selectors. Room deletion removes their scores, wins, membership, and player records while preserving registered accounts and guests in other rooms. Flyway V16 adds their room ownership.

## Year scoring and region filters

All rooms now score guesses in the four year ranges. When creating a room, the DJ chooses All regions (default) or one artist-region category: Brasileira, Latina, Americana, Europeia, or Asiática. The filter uses the existing `songs.region` metadata and is fixed for the life of the room. For a Brazilian-artists game, select Brasileira (`BRAZIL`). Empty filtered catalogs cannot create a room.

Flyway V18 converts existing region-mode rooms to year scoring and resets their category points, as requested. It preserves every round and Bingo win, remaps round categories using song release years, and leaves year-mode rooms' scores unchanged. Existing rooms default to all regions. Deploy the API and frontend together.
