# Vexa Privacy Policy

No account. No backend of ours. No analytics.

## A client, not a VPN service

Vexa connects to servers, subscriptions and networks that you add. We operate
none of them, and your traffic never reaches us. Vexa is a fork of the
open-source ZedSecure client; the source is at
https://github.com/mosi-g/Vexa.

## Stays on your device

Configurations, credentials, settings, statistics and logs live in the app's
private storage and are removed when you uninstall. Backups you export are
encrypted with your password (Argon2id + AES-256-GCM), and stored
sessions/secrets are encrypted with a key held in the Android Keystore where
available.

## Not collected

Engine cores are not bundled: when you download one from
Settings › Cores, the app fetches it (and the cores manifest) from
this project's GitHub `cores` release, and GitHub sees that request
like any other. Nothing is downloaded until you ask.

The app contains no analytics, telemetry, crash reporting, advertising or
tracking libraries, and there is no account to identify you by.

## Optional features reach third parties

The home country on the map is read offline from your mobile network or
SIM; no city is stored. The location lookup (while a VPN is connected, or in
tools you open), the speed test (Cloudflare), routing-rule downloads
(GitHub), the update check (GitHub Releases, or the Play listing for Play
builds) and your chosen DNS or Tor infrastructure each connect out, and each
of them sees your IP address. Account sign-ins (for example Proton,
Firefox/Mozilla, OpenConnect) contact those providers directly or through
your active tunnel, according to the app's routing settings.

## Installed-app list

The per-app proxy reads your installed apps only to show you the list. It is
read on the device and never transmitted; only your selection is saved.

## Device ID

The app never reads or sends your Android ID. OpenConnect servers never see
it either: when one asks for a device ID, the app sends a random one made only
for that server.

## Honest limits

A rooted or compromised device offers no guarantees. Your privacy also
depends on the provider you chose. A VPN changes where your traffic appears
from; it does not make you anonymous.
