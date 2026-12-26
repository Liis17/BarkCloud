# Users на Rattle

Parent: [[Index]] · See also: [[Backend/Users]], [[Api/UsersClientGuide]]

В `Backend/BarkCloud.Users.Rattle/` находится локальная реализация двух анонимных проверок из `Shared/BarkCloud.Proto/users_api.proto`. В `src/api.rt` имя и адрес почты проверяются без учёта регистра и пробелов по краям. Черновик не занимает имя или адрес. Зарезервированные имена из `ReservedNames__Usernames` считаются занятыми независимо от наличия профиля.

`src/service.rt` принимает только эти два RPC. Другие методы возвращают UNIMPLEMENTED. `src/main.rt` читает настройки подключения из переменных окружения. Сервис слушает только loopback, читает Users и UserContacts и не выполняет миграций. Загрузка конфигурации из Configuration, авторизация, запись и обработка событий пока не реализованы. Сервис не включён в Compose и публикацию образов.

`build.sh` использует модули из `Backend/BarkCloud.Configuration.Rattle/src/`. Локальный тест `tests/availability.py` читает реальные protobuf-контракты и проверяет ответы на данных `tests/fixture.sql`.
