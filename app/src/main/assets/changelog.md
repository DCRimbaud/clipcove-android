# Changelog

## 1.5.1

- In-app updates now use four parallel GitHub Range segments for faster downloads, with live speed and downloaded/total size shown in Settings.
- Partial segment progress is kept across VPN switches, network errors, leaving the screen, and app restarts; unsupported Range servers fall back to a resumable single stream.
- Restricted X/Twitter posts now report a clear login/permission-required message instead of a generic parse failure.

## 1.5.0

- Added X (Twitter) support for public video tweets, multi-photo galleries, and animated GIFs.
- X videos offer MP4 quality choices and keep the original audio; X animated GIFs download as their original silent MP4 loop with a poster image.
- Added X history/favorites, canonical share links, PNG image handling, and clearer no-media errors.

## 1.4.3

- In-app updates now download directly from GitHub without route probing or mirror switching.
- Removed the update acceleration routes setting; connect through a working GitHub network such as VPN for faster, predictable downloads.
- Original ClipCove source code is now MIT-licensed; GPL-3.0 and LGPL-3.0 third-party components retain their own licenses.

## 1.4.2

- Xiaohongshu gallery Live Photos now expose their official short video stream, so the animated image downloads as a playable MP4.
- Live Photo streams prefer H.264, upgrade HTTP URLs to HTTPS, and fall back to backup URLs when the primary URL is missing.

## 1.4.1

- Xiaohongshu gallery images and covers now use the clean official image source instead of the watermarked H5 preview.
- Added a safe fallback when the image source identifier is missing or malformed.
## 1.4.0

- Added queue-wide pause, resume, and retry-failed controls for batch downloads.
- Multi-file downloads now show combined progress in the foreground notification.
- Fixed failed downloads not retrying until the app was restarted.
## 1.3.1

- Added a Gitee mirror download route for faster downloads in mainland China.
- Update downloads now select routes by measured transfer speed rather than first-byte latency.
- Added smaller ABI-specific test packages and matching checksum selection.

## 1.3.0

- Douyin and Xiaohongshu results now include full captions, creator handles, topics, locations, play/recommend counters, soundtrack authors, and cover images.
- Images now have explicit actions for single-image download, download all, Live Photo download, soundtrack merge, cover download, and copying the original link.
- Music rows show the soundtrack author and duration; video candidates retain resolution and file size.
- The launcher icon now matches the Home gradient C mark on modern and legacy Android versions.
- Added expandable captions, a complete post-details panel, and a full English / Simplified Chinese interface.
