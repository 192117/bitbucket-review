# Bitbucket Review

[English](README.md) · **Русский**

[![PyCharm CI](https://github.com/192117/bitbucket-review/actions/workflows/intellij.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/intellij.yml) [![Browser CI](https://github.com/192117/bitbucket-review/actions/workflows/browser.yml/badge.svg?branch=main)](https://github.com/192117/bitbucket-review/actions/workflows/browser.yml)

Проверяйте пул-реквесты в PyCharm или просматривайте все изменения подряд на вкладке **Changes** в браузере. Оба клиента подключаются напрямую к вашему серверу Bitbucket. Каждый можно установить отдельно.

| | [Плагин для PyCharm](intellij/README.ru.md) | [Расширение для браузера](browser/README.ru.md) |
| --- | --- | --- |
| Версия | **[↓ 0.12.0 ZIP](https://github.com/192117/bitbucket-review/releases/download/intellij-v0.12.0/BitbucketReview-PyCharm-0.12.0.zip)** | **[↓ 0.3.2 ZIP](https://github.com/192117/bitbucket-review/releases/download/browser-v0.3.2/BitbucketReview-Browser-0.3.2.zip)** |
| С чего начать | Список пул-реквестов в IDE | Открытый пул-реквест в Bitbucket |
| Просмотр кода | Встроенные редакторы диффов, общий дифф и выбор коммита | Непрерывная лента диффов, дерево файлов и выбор коммита |
| Обсуждения | Комментарии к строкам, ответы, закрытие и повторное открытие обсуждений | Комментарии к строкам, ответы, закрытие и повторное открытие обсуждений |
| Ревью | Черновики и решения ревьюера | Черновики и решения ревьюера |
| Авторизация | Личный HTTP-токен в Password Safe | Текущая сессия браузера на выбранном HTTPS-сервере |

Оба клиента рассчитаны на REST API Bitbucket Server и Data Center 8.19. Bitbucket Cloud не поддерживается. Большинство элементов интерфейса подписано по-русски.

В PyCharm с версии 2025.2 можно [подключить агента через встроенный MCP](intellij/README.ru.md#jetbrains-mcp) для чтения PR и подготовки черновиков.

## Быстрый старт

[Последние версии](https://192117.github.io/bitbucket-review/) · [Обновления в PyCharm](intellij/README.ru.md#обновления) · [Обновление расширения](browser/README.ru.md#обновления)

Ссылки на ZIP заработают после публикации соответствующих релизов. Для каталога обновлений нужен первый успешный запуск GitHub Pages.

**PyCharm** · Поддерживаются PyCharm 2025.1–2026.3 с включённым Git. Для общего диффа нужна версия 2025.1.1 или новее. Установите ZIP через **Settings → Plugins → ⚙ → Install Plugin from Disk**. В разделе **Version Control → Bitbucket** укажите сервер, логин и токен. Проверьте подключение и откройте **Bitbucket Pull Requests**. По умолчанию доступен только просмотр.

**Браузер** · Распакуйте ZIP и загрузите папку с `manifest.json` как распакованное расширение в браузере на базе Chromium 120 или новее. В меню расширения укажите адрес Bitbucket, например `https://bitbucket.example.org`. Разрешите доступ, войдите на сайт и откройте вкладку **Changes** в пул-реквесте. Расширение определит путь к приложению по адресу страницы.

Оба ZIP можно [собрать локально](docs/development.ru.md). Для PyCharm и браузера нужны разные установочные архивы. Архивы исходного кода, которые GitHub создаёт автоматически, для установки не подходят.

## Интерфейс PyCharm

<img src="intellij/docs/design/detail.png" width="320" alt="Пул-реквест с деревом файлов, статусом ревью и кнопкой общего диффа"> <img src="intellij/docs/design/timeline.png" width="426" alt="Лента ревью с обсуждением строки кода и одобрением">

[Другие снимки экрана](intellij/docs/design/README.ru.md) · [Демонстрация расширения на тестовых данных](browser/README.ru.md#демонстрация-без-подключения)

## Перед отправкой ревью

Bitbucket связывает черновики с автором и пул-реквестом. При отправке ревью могут опубликоваться черновики из **обоих клиентов** и веб-интерфейса Bitbucket. Сначала проверьте весь список. Отметки просмотра файлов каждый клиент хранит локально.

- [Данные и разрешения](docs/privacy.ru.md)
- [Работа с API и общие тестовые данные](shared/api-contracts/README.ru.md)
- [Сборка, тесты и теги выпусков](docs/development.ru.md)
- [История изменений](CHANGELOG.ru.md)

Bitbucket Review — независимый проект. Он не связан с Atlassian или JetBrains.
