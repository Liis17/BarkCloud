# BarkCloud

Самохостируемое облако для файлов, фото и видео. В Windows облако подключается как диск, в macOS открывается как папка в Finder.

## Клиенты

[Веб](Backend/BarkCloud.Web/) · [Android](Android/) · [iOS](Ios/) · [Windows](Drive/README.md) · [macOS](Mac/README.md)

## Разработка

| Раздел | Содержание |
| --- | --- |
| [Backend](Backend/) | Микросервисы на .NET 10 и веб-клиент на React |
| [Shared](Shared/) | Общие библиотеки и [контракты gRPC](Shared/BarkCloud.Proto/) |
| [Tests](Tests/) | Тесты .NET |

[Архитектура](Obsidian/BarkCloudVault/Architecture.md) · [Инфраструктура](Obsidian/BarkCloudVault/Platform/Infrastructure.md) · [Docker Compose](Backend/docker-compose.yml)
