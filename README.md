<div align="center">

# AnixTune

**Аниме, музыка и VPN в одном Android-приложении**

![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Material 3 Expressive](https://img.shields.io/badge/Material_3-Expressive-6C4CBF)
![Версия 0.7.0](https://img.shields.io/badge/Версия-0.7.0-D45A8A)
[![GPL-3.0](https://img.shields.io/badge/Лицензия-GPL--3.0-1D8978)](LICENSE)

[Возможности](#возможности) · [Сборка](#сборка) · [Авторы и исходники](#авторы-и-исходники)

<img src="docs/screenshots/catalog.jpg" width="30%" alt="Рекомендации аниме">
<img src="docs/screenshots/episodes.jpg" width="30%" alt="Выбор серии, озвучки и плеера">
<img src="docs/screenshots/music.jpg" width="30%" alt="Музыкальная главная AnixTune">

</div>

## Возможности

| Раздел | Что умеет |
| --- | --- |
| **Аниме** | Рекомендации, связанные релизы, календарь и фильтр непросмотренных серий в «Моём списке», выбор озвучки и плеера, история просмотра. |
| **Музыка** | Поиск YouTube Music, плейлисты, аудио с устройства, очередь с действием «Играть следующим», тексты песен, таймер сна и скорость. |
| **VPN** | Импорт JSON sing-box и HTTPS-подписок, ручной выбор сервера, избранное, проверка TCP-задержки и переподключение при смене сети. |

Прямые HLS, MP4 и WebM открываются в видеоплеере AnixTune. Kodik и другие источники с iframe используют встроенный веб-плеер. Совместимость серий, треков и персональной ленты зависит от ответа источника.

Музыкальный плеер получает аудиодорожки через Mori и ArchiveTune Core. При сбое каталога YouTube Music поиск может показать результаты публичного YouTube. Если оба поиска недоступны, приложение проверит сохранённые треки. Сеанс YouTube хранится на устройстве с шифрованием Android Keystore.

HTTPS-подписка может содержать TUN-профиль, массив серверов sing-box, Clash YAML со встроенными `proxies` или список ссылок VLESS, VMess, Trojan, Shadowsocks и Hysteria 2. Приложение показывает количество и имена импортированных серверов. При ошибке импорта предыдущий рабочий профиль остаётся доступен.

## Сборка

Установи Android SDK Platform 37 и JDK 17 или новее. Укажи SDK в Android Studio или через `ANDROID_HOME`. Библиотека libbox загружается отдельно. [Релиз libbox 1.14.0](https://github.com/singbox-android/libbox/releases/tag/1.14.0)

```powershell
New-Item -ItemType Directory -Force app/libs | Out-Null
Invoke-WebRequest https://github.com/singbox-android/libbox/releases/download/1.14.0/libbox.aar -OutFile app/libs/libbox.aar
$expected = '13fbeabcb4622250762afa1b137daaba861a4dc1875643d18621339912f32330'
if ((Get-FileHash app/libs/libbox.aar -Algorithm SHA256).Hash -ne $expected) {
    throw 'Контрольная сумма libbox.aar не совпала'
}
.\gradlew.bat :app:assembleDebug
```

На Linux и macOS положи тот же архив в `app/libs/libbox.aar` и запусти `./gradlew :app:assembleDebug`.

Готовый APK находится в `app/build/outputs/apk/debug/app-debug.apk`. Модульные тесты запускаются задачами `:app:testDebugUnitTest` и `:archive-core:test`.

## Авторы и исходники

- **AnixTune** — проект [ua12-dfg](https://github.com/ua12-dfg), разработка при участии OpenAI Codex.
- Музыкальная интеграция использует [ArchiveTune](https://github.com/rukamori/ArchiveTune), [ArchiveTune Core, коммит 18928f1](https://github.com/rukamori/core/tree/18928f1d215d277238b1e9cce7e6a8fced709e3a) и [Mori](https://github.com/rukamori/morideobfuscator). Исходники и лицензии включённых модулей находятся в [archive-core](archive-core/) и [morideobfuscator](morideobfuscator/).
- Каталог использует API Anixart по [документации OpenAnix](https://openanix.ru/anixart-api-docs/). Источник Libria использует [API AniLiberty](https://anilibria.top/api/docs/v1).
- VPN работает через [libbox](https://github.com/singbox-android/libbox) на базе [sing-box](https://github.com/SagerNet/sing-box).
- Лицензия проекта — [GPL-3.0](LICENSE).
