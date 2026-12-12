<h1 align="center">BarkCloud</h1>

<p align="center">A self-hosted cloud for your files, photos, and videos.</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#clients">Clients</a> ·
  <a href="#monorepo">Monorepo</a>
</p>

## Features

- **Files and folders.** Organize files by hand or set up dynamic folders that automatically show files matching your criteria.
- **Photos and videos.** Group photos and videos into albums and choose the playback quality when watching a video.
- **Sharing.** Share a file, folder, or album with a public link. Revoke the link at any time.
- **Resumable uploads.** If your connection drops, pick up where you left off without resending completed parts.
- **Trash.** Restore accidentally deleted files before the trash is automatically emptied.

## Clients

| Platform | Client |
| --- | --- |
| [Web](Backend/BarkCloud.Web/) | Browser app built with React and TypeScript |
| [Android](Android/BarkCloud.Android/) | Native app built with Kotlin and Jetpack Compose |
| [iOS](Ios/BarkCloud/) | SwiftUI app with widgets and a Share extension |
| [Windows](Drive/README.md) | A drive in File Explorer |
| [macOS](Mac/README.md) | A folder in Finder that downloads files on demand |

## Monorepo

The BarkCloud monorepo contains the [backend services](Backend/), all five clients, [shared libraries](Shared/), and [tests](Tests/).

The .NET 10 services and clients share [gRPC contracts](Shared/BarkCloud.Proto/). File contents travel over HTTP. PostgreSQL stores metadata, MinIO stores files, and RabbitMQ delivers events between services.

[Architecture](Obsidian/BarkCloudVault/Architecture.md) · [Infrastructure](Obsidian/BarkCloudVault/Platform/Infrastructure.md) · [Testing](Obsidian/BarkCloudVault/Platform/Testing.md)
