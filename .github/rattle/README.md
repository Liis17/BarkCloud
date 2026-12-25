# Rattle для сборки Linux amd64

Исходники [Anthropic Rattle](https://github.com/anthropics/rattle/tree/3237c1496bb7566637d2bacf51c67d8c984d4e56). В compiler.xz хранится оригинальный компилятор второй стадии без локальной правки для WSL1, в library.tar.gz — каталог rattle/library той же ревизии. Проверка SHA-256 в build.sh. Для обновления заменяйте оба архива вместе с контрольными суммами и уведомлениями. Сборка без проверки доказательств, нужен AVX2.

Из корня репозитория на Linux с Bash, xz и tar выполните для выбранного сервиса

```sh
bash .github/rattle/build.sh Backend/BarkCloud.Files.Rattle/build.sh
docker build -f Backend/BarkCloud.Files.Rattle/Dockerfile -t barkcloud-files-rattle .
```

Для Configuration замените Files на Configuration и files на configuration. Собирайте последовательно в чистом рабочем каталоге, оба скрипта пишут в publish/service.
