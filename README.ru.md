# Bitbucket Review

[English](README.md) · **Русский**

[![PyCharm CI](https://github.com/192117/bitbucket-review/actions/workflows/intellij.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/intellij.yml) [![Browser CI](https://github.com/192117/bitbucket-review/actions/workflows/browser.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/browser.yml) [![VS Code CI](https://github.com/192117/bitbucket-review/actions/workflows/vscode.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/vscode.yml)

Проверяйте пул-реквесты Bitbucket Data Center в PyCharm, VS Code, VSCodium или браузере. Каждый клиент устанавливается отдельно и подключается напрямую к вашему серверу Bitbucket.

| | [Плагин для PyCharm](intellij/README.ru.md) | [Расширение для браузера](browser/README.ru.md) | [VS Code / VSCodium](vscode/README.ru.md) |
| --- | --- | --- | --- |
| Версия | **[↓ 0.13.1 ZIP](https://github.com/192117/bitbucket-review/releases/download/intellij-v0.13.1/BitbucketReview-PyCharm-0.13.1.zip)** | **[↓ 0.4.1 ZIP](https://github.com/192117/bitbucket-review/releases/download/browser-v0.4.1/BitbucketReview-Browser-0.4.1.zip)** | **[↓ 0.2.1 VSIX](https://github.com/192117/bitbucket-review/releases/download/vscode-v0.2.1/BitbucketReview-VSCode-0.2.1.vsix)** |
| С чего начать | Список пул-реквестов в IDE | «Мои ревью» в меню расширения или открытый PR в Bitbucket | Боковая панель Bitbucket Review |
| Просмотр кода | Встроенные редакторы диффов, общий дифф и выбор коммита | Поиск по диффу, сравнение коммитов и изменения с прошлого посещения | Встроенные диффы и отметки просмотра |
| Обсуждения | Комментарии к строкам, ответы, закрытие и повторное открытие обсуждений | Комментарии к строкам, ответы, закрытие и повторное открытие обсуждений | Комментарии к строкам, ответы, закрытие и повторное открытие обсуждений |
| Ревью | Черновики и решения ревьюера | Черновики и решения ревьюера | Черновики и решения ревьюера |
| Авторизация | Личный HTTP-токен в Password Safe | Текущая сессия браузера на выбранном HTTPS-сервере | Личный HTTP-токен в SecretStorage |

Клиенты рассчитаны на REST API Bitbucket Server и Data Center 8.19. Bitbucket Cloud не поддерживается. Большинство элементов интерфейса подписано по-русски.

Через MCP агент может читать пул-реквесты и готовить черновики комментариев. См. инструкции для [PyCharm 2025.2 и новее](docs/agents.ru.md) и [VS Code и VSCodium](docs/vscode-agents.ru.md).

Для [ревью нескольких репозиториев](docs/mcp-projects.ru.md) достаточно одного аккаунта Bitbucket. Агент найдёт PR, где ждут вашего ревью, сравнит связанные изменения и сохранит личные черновики без переключения вкладок.

## Быстрый старт

[Документация и загрузки](https://192117.github.io/bitbucket-review/ru/) · [Обновления в PyCharm](intellij/README.ru.md#обновления) · [Обновление расширения](browser/README.ru.md#обновления)

На сайте доступны опубликованные версии. В репозитории могут быть более новые сборки.

**PyCharm** · Поддерживаются PyCharm 2025.1–2026.3 с включённым Git. Для общего диффа нужна версия 2025.1.1 или новее. Установите ZIP через **Settings → Plugins → ⚙ → Install Plugin from Disk**. В разделе **Version Control → Bitbucket** укажите сервер, логин и токен. Проверьте подключение и откройте **Bitbucket Pull Requests**. По умолчанию доступен только просмотр.

**VS Code / VSCodium** · Скачайте VSIX на [странице загрузок](https://192117.github.io/bitbucket-review/ru/). В настольной версии 1.102 или новее выберите **Extensions → … → Install from VSIX…** и укажите скачанный файл. В доверенной рабочей папке откройте **Bitbucket Review → Подключить Bitbucket** и введите HTTPS-ссылку на репозиторий или PR, логин и личный HTTP-токен. Подробнее в [инструкции расширения](vscode/README.ru.md).

**Браузер** · Распакуйте ZIP и загрузите папку с `manifest.json` как распакованное расширение в браузере на базе Chromium 120 или новее. В меню расширения укажите адрес Bitbucket, например `https://bitbucket.example.org`. Разрешите доступ, войдите на сайт и откройте **Changes** в пул-реквесте. Расширение определит путь к приложению по адресу страницы. Теперь нажмите значок расширения, чтобы открыть [Мои ревью](browser/README.ru.md#мои-ревью).

Все клиенты можно [собрать локально](docs/development.ru.md). Архивы исходного кода, которые GitHub создаёт автоматически, для установки не подходят.

## Примеры ревью

| [PyCharm](docs/examples.ru.md#pycharm) | [VS Code и VSCodium](docs/examples.ru.md#vs-code-и-vscodium) | [Changes в браузере](docs/examples.ru.md#changes-в-браузере) |
| --- | --- | --- |
| [![Обсуждения под изменёнными строками](intellij/docs/design/diff.png)](intellij/docs/design/diff.png) | [![Общий дифф в VSCodium](.github/site/vscodium-changes.png)](.github/site/vscodium-changes.png) | [![Дерево файлов и обсуждение в Changes](.github/site/browser-changes.png)](.github/site/browser-changes.png) |
| Отличаем ноль от пустого значения | Проверяем лимит возврата | Ищем тест для пустой корзины |

[Примеры по шагам](docs/examples.ru.md) · [Другие снимки PyCharm](intellij/docs/design/README.ru.md) · [Демонстрация браузера без подключения](browser/README.ru.md#демонстрация-без-подключения)

## Перед отправкой ревью

Bitbucket связывает черновики с автором и пул-реквестом. При отправке ревью могут опубликоваться черновики из **всех клиентов** и веб-интерфейса Bitbucket. Сначала проверьте весь список. Отметки просмотра файлов каждый клиент хранит локально.

- [Данные и разрешения](docs/privacy.ru.md)
- [Работа с API и общие тестовые данные](shared/api-contracts/README.ru.md)
- [Сборка, тесты и теги выпусков](docs/development.ru.md)
- [История изменений](CHANGELOG.ru.md)

## Лицензия

© 2026–2027 192117. Bitbucket Review распространяется по [лицензии MIT](LICENSE).

| Пакет | Где найти полный текст лицензии |
| --- | --- |
| ZIP для PyCharm | Откройте JAR плагина из папки `BitbucketReview/lib/`. Внутри находится файл `META-INF/LICENSE`. |
| VSIX для VS Code и VSCodium | Откройте VSIX как ZIP и найдите файл `extension/LICENSE.txt`. |
| ZIP для браузера | Откройте файл `LICENSE` рядом с `manifest.json`. |

Bitbucket Review — независимый проект. Он не связан с Atlassian или JetBrains.
