# Privacy

ClipCove is local-first. The project does not operate a server, analytics service, advertising network, or user account system.

## Data Stored On The Device

- Parse history and favorites, including the source URL needed for re-resolution
- App settings and download task metadata
- Downloaded files in app-private storage
- Temporary update APK segments in app cache, removed after assembly
- Optional copies in the public Downloads collection
- Up to 50 sanitized parser diagnostic entries

The app does not collect contacts, precise location, advertising identifiers, or account credentials.

## Network Requests

Network requests are made only to support user actions:

- Douyin and Xiaohongshu page/media hosts when parsing or downloading
- X/Twitter public syndication (`cdn.syndication.twimg.com`) and media hosts (`pbs.twimg.com`, `video.twimg.com`) when parsing or downloading a public status
- Image and media CDNs when displaying previews
- GitHub Releases when the user manually taps **Check for updates**
- GitHub release assets when the user confirms an in-app update download
- Local WiFi transfer only while the user has enabled it

As with any network request, platform servers (including X/Twitter and its CDNs) and GitHub can observe the device IP address and request metadata. ClipCove does not send history, favorites, or diagnostics to those services.

## Diagnostics

Diagnostics record parser category, sanitized error text, timestamp, app version, Android version, and ABI. Before storage and export, ClipCove attempts to redact:

- `xsec_token`, share/access/refresh tokens, cookies, and authorization headers
- Phone numbers, email addresses, and IPv4 addresses
- Sensitive query parameters and bearer tokens

Diagnostics are bounded and can be cleared from Settings. Sanitization is best-effort; users should still inspect a report before sharing it publicly.

## In-App Updates

When the user chooses to install an available update, ClipCove connects directly to public GitHub hosts for release metadata, the selected checksum, and the APK. It does not route update traffic through third-party mirrors or probe alternate download routes. Large updates may open four parallel GitHub Range connections for the same public asset; incomplete ranges remain in app cache until the next retry or successful assembly. GitHub can observe request metadata such as the device IP address. The downloaded package must still pass SHA-256, package, version, and signing-certificate verification. It verifies the file size, SHA-256 checksum, package name, version code, version name, and signing certificate before opening Android's package installer. Android requires the user to grant install permission and confirm the final installation step.

## Backups

Backups are created only when the user chooses **Export backup**. They contain history, favorites, titles, covers, timestamps, and source URLs. Treat a backup as private data and store it accordingly. Restore uses the Android document picker and does not require broad storage access.

Backups are not encrypted by ClipCove. Do not upload a backup to a public location.

## User Control

Settings provides actions to clear history, downloads, diagnostics, or all local app data. Clearing all data does not remove files already copied to the public Downloads collection.

## Contact

Report privacy defects through the repository's private security reporting flow. Do not post real share tokens, cookies, phone numbers, IP addresses, or private media in a public issue.
