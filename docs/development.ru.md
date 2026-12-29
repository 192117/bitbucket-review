# Разработка

[English](development.md) · **Русский** · [О проекте](../README.ru.md)

Для работы нужна полная копия репозитория. Тесты PyCharm и браузера используют [общий пример ответа с событиями PR](../shared/fixtures/activities.json). Клиенты работают независимо. Git игнорирует результаты сборки внутри каждого компонента.

## VS Code и VSCodium

Потребуются Node.js 22 и npm. Для локального теста TLS команда `openssl` создаёт временные сертификаты. Выполните команды из корня репозитория. Они установят зависимости из `package-lock.json`, запустят тесты и соберут один VSIX для обоих редакторов.

```sh
cd vscode
npm ci
npm test
npm run package
```

Укажите файл `vscode/dist/BitbucketReview-VSCode-0.1.0.vsix` в **Extensions → … → Install from VSIX…**. Настройки подключения и MCP описаны в [инструкции расширения](../vscode/README.ru.md).

Запустите `python3 -B .github/release.py vscode` из корня репозитория. Скрипт проверит манифесты, версию и точку входа, затем запишет контрольную сумму и описание выпуска в `build/release/vscode/`.

## Браузер

Выполните команды из корня репозитория. Потребуются Node.js 22 и Python 3.11 или новее. Устанавливать пакеты npm не нужно.

```sh
cd browser
python3 -B build.py
node tests/preview.mjs
node --test tests/*.test.mjs
```

Скрипт на Python собирает манифест, файлы JavaScript и иконки, проверяет синтаксис и сравнивает содержимое ZIP с исходными данными. Тесты запускают упакованные скрипты в Node.js с имитацией API браузера и синтетическими ответами. Для интерактивной проверки загрузите распакованную папку из `browser/dist/`. На отдельном тестовом сервере проверьте выдачу и отзыв доступа, затем повторное подключение.

## PyCharm

Из каталога `intellij/` используйте Gradle Wrapper 9.3.1. Для разработки нужны JDK 25, Git и Python 3.11 или новее. В PowerShell замените `./gradlew` на `.\gradlew.bat`. Для установки готового ZIP инструменты сборки не нужны.

Gradle по умолчанию загружает PyCharm 2025.1 и собирает плагин для Java 21. JDK 25 нужен для запуска Gradle. Для локальной установки укажите путь к каталогу IDE с подкаталогом `lib` в `PYCHARM_HOME`. Версия IDE должна совпадать с `-PpycharmVersion` (по умолчанию `2025.1`). Пример для macOS с JBR 25 из PyCharm 2026.3 и отдельным кэшем Gradle

```sh
export JAVA_HOME=/Applications/PyCharm.app/Contents/jbr/Contents/Home
export GRADLE_USER_HOME="$PWD/.gradle/local"
```

Для компиляции инструментов Gradle получает из JetBrains Marketplace архив MCP версии `252.28238.29` и сверяет SHA-256. Можно указать локальный архив через `-PmcpArchive=/path/to/mcpserver-252.28238.29.zip`. JAR сервера в ZIP плагина не входит. В проверке `smoke` первый профиль загружает ZIP с отключённым MCP, второй проверяет регистрацию инструментов и создание схем на версиях от 2025.2.

В CI на PyCharm 2026.3.2 сценарий [McpScenario](../intellij/src/testMcp/java/dev/bbreview/McpScenario.java) вызывает встроенный диспетчер MCP в уже запущенной под Xvfb IDE. Локальный HTTPS-сервер имитирует Bitbucket. Проверяются чтение PR и диффа, создание, изменение и удаление черновика, подтверждения в IDE, отказ без прав и при смене ревизии. Тестовый JAR добавляется только в изолированный профиль. Сетевой транспорт MCP и внешний клиент проверяются отдельно по [инструкции](agents.ru.md).

| Задача | Команда |
| --- | --- |
| Проверить пути запуска для Windows, macOS и Linux без запуска PyCharm | `python3 -B test_launcher.py` |
| Собрать и проверить содержимое `dist/BitbucketReview-0.12.1.zip` | `./gradlew checkArchive` |
| Перезапускать тесты при изменении исходников | `./gradlew test --continuous` |
| Прогнать JUnit, загрузить ZIP во временные профили и проверить совместимость | `./gradlew check verifyPluginStructure verifyPlugin` |
| Открыть отдельный PyCharm для разработки | `./gradlew runIde` |
| Обновить плагин в открытом тестовом PyCharm из второго терминала | `./gradlew prepareSandbox_runIde` |
| Проверить панель и настройки через JetBrains Starter и Driver | `./gradlew -PpycharmVersion=2026.3.2 testUi -x buildPlugin -x testClasses` |
| Отрисовать 12 профилей интерфейса | `./gradlew -PpycharmVersion=2026.3.2 visualMatrix -x buildPlugin -x testClasses` |

Сначала выполните `./gradlew check verifyPluginStructure verifyPlugin` на 2025.1. Чтобы проверить тот же ZIP и тестовые классы на другой версии, укажите её в команде ниже. Уберите `PYCHARM_HOME`, если Gradle должен загрузить её сам. Не очищайте каталог сборки между шагами.

```sh
./gradlew -PpycharmVersion=2026.3.2 smoke verifyPlugin visual -x buildPlugin -x testClasses
```

При изменениях, которые IDE не может подхватить динамически, перезапустите `runIde`. Для `testUi` нужен рабочий стол или Xvfb в Linux. Команды `python3 -B build.py --https` и `python3 -B test-ide.py --https` по-прежнему работают через Gradle. Без флага `--https` они пропускают тесты с локальным сервером.

### Демонстрационный PR

В отдельном терминале выполните `./gradlew demoBitbucket`. Скопируйте напечатанный адрес с портом и путём `/ctx`. В тестовом PyCharm выберите **Version Control → Bitbucket → Без Git…**. Для репозитория `TEST/demo` используйте логин `reviewer` и тестовый токен `sample-token`. Отключите проверку SSL только для этого локального аккаунта с временным сертификатом. Откройте PR №12. Enter в терминале останавливает сервер. Данные синтетические и существуют только в памяти.

### Сравнение скриншотов

`./gradlew -PpycharmVersion=2026.3.2 compareVisual -x buildPlugin -x testClasses` сравнивает четыре экрана с [галереей](../intellij/docs/design/README.ru.md) для macOS. Чтобы сравнить все профили, скопируйте предыдущий каталог `build/visual/BitbucketReview-<версия>` в отдельную папку и выполните `./gradlew -PpycharmVersion=2026.3.2 compareVisual -x buildPlugin -x testClasses -Pbaseline=/путь/к/копии`. Используйте одинаковую ОС, версию IDE и шрифты. Отчёт и подсветка отличий попадут в `build/visual-diff/`. Подробнее в [руководстве по дизайну](../intellij/DESIGN.ru.md).

## GitHub Actions

При изменении кода в `main` или пул-реквесте запускаются проверки затронутого клиента. При изменении общих файлов или инструментов выпуска запускаются проверки всех трёх клиентов. Изменения только в Markdown или в галерее скриншотов не запускают сборку. Ручной запуск проверки клиента также доступен. Публикация возможна только при отправке нового тега нужного формата.

| Клиент | Версия | Тег | Проверки |
| --- | --- | --- | --- |
| [PyCharm](../.github/workflows/intellij.yml) | [plugin.xml](../intellij/src/main/resources/META-INF/plugin.xml) | `intellij-v0.12.1` | Сборка, JUnit, загрузка ZIP в PyCharm 2025.1, Plugin Verifier и снимки интерфейса на Windows и Linux. В Linux тот же ZIP дополнительно проверяется на 2025.1.1 и ветках 2025.2–2026.3. На 2026.3.2 запускается тест под Xvfb. |
| [Браузер](../.github/workflows/browser.yml) | [manifest.json](../browser/src/manifest.json) | `browser-v0.3.3` | Сборка ZIP, демонстрация на тестовых данных и тесты упакованных скриптов в Node.js 22. |
| [VS Code / VSCodium](../.github/workflows/vscode.yml) | [package.json](../vscode/package.json) | `vscode-v0.1.0` | Компиляция TypeScript, тесты в Node.js 22, сборка VSIX и проверка манифестов на Windows и Linux. |

Проверки имеют доступ на чтение кода. Снимки и отчёты PyCharm доступны семь дней в `checks-<ОС>` и `checks-<версия>`. Успешные сборки вне пул-реквестов сохраняют архив, контрольную сумму и описание в `BitbucketReview-<ОС>`, `BitbucketReview-vscode` или `BitbucketReview-browser`.

Шесть проверок совместимости PyCharm стартуют после проверки ZIP на Ubuntu. Для выпуска PyCharm нужны успешные результаты Windows, Ubuntu и всех шести версий. Для VS Code достаточно Windows и Ubuntu. Чтобы отдельно проверить Apple Silicon, в **Actions** откройте **PyCharm plugin** или **VS Code extension**, нажмите **Run workflow** и выберите **Run only macOS (Apple Silicon)**. У этой необязательной проверки своя очередь, она не задерживает публикацию.

Если интерактивный тест не прошёл, посмотрите снимки Starter и отчёт `testUi` в `checks-2026.3.2`. На Linux отключено кэширование Gradle в GitHub Actions, чтобы на диске хватало места для распакованной IDE.

### Локальная проверка

Используйте Python 3.10 или новее. Один раз установите зависимость сайта в виртуальное окружение. Из корня репозитория запустите проверку двух языков, внутренних ссылок, индексов поиска и метаданных релизов. Тесты используют примеры ZIP и VSIX и работают без сборки клиентов.

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -r .github/pages-requirements.txt
.venv/bin/python -B -m unittest discover -s .github -p 'test_*.py'
```

В Windows путь к интерпретатору в окружении — `.venv\Scripts\python.exe`. Для полного предпросмотра соберите все три клиента и выполните `.venv/bin/python -B .github/release.py preview`. Предпросмотр использует локальные архивы и оставляет теги Git без изменений.

Архивы и файлы `.sha256` находятся в `build/release/{intellij,browser,vscode}/`. Для проверки суммы выполните `shasum -a 256 -c *.sha256` в папке клиента. Откройте `build/preview/index.html` и проверьте `updatePlugins.xml` и `browser.json`. Ссылки предпросмотра ведут на будущие файлы в GitHub Releases. В Git не должны попадать рабочие выгрузки, учётные данные, кэши или настройки IDE.

### Настройка GitHub Pages

Правьте статьи в исходных файлах `.md` и `.ru.md`. Новые пары добавляйте в `SECTIONS` в [docs_site.py](../.github/docs_site.py). Из статей собираются навигация, оглавления и локальный поисковый индекс. Английская главная находится в корне сайта, русская — в `ru/`.

Процесс **Release and update feeds** проверяет документацию в пул-реквестах. При отправке документации в `main` сайт публикуется без пересборки клиентов. Если в том же push изменился манифест плагина, публикация ждёт тега релиза или ручного запуска из `main`. Статьи берутся из `main`, а ссылки на загрузки, `updatePlugins.xml` и `browser.json` формируются по проверенным стабильным релизам.

Для общедоступных обновлений нужны публичные релизы и доступ к Pages без авторизации. В публичном репозитории один раз выберите **Settings → Pages → Build and deployment → Source → GitHub Actions**. Если для среды `github-pages` ограничены ветки и теги, разрешите теги `intellij-v*`, `browser-v*` и `vscode-v*`, а также ветку `main` для восстановления каталога. См. [настройку Pages](https://docs.github.com/en/pages/getting-started-with-github-pages/using-custom-workflows-with-github-pages). В приватном репозитории выпуски остаются приватными, шаг Pages пропускается.

### Выпуск версии

1. Обновите версию нужного клиента в формате `X.Y.Z`, ссылки в обоих README проекта и соответствующие разделы [CHANGELOG.md](../CHANGELOG.md) и [CHANGELOG.ru.md](../CHANGELOG.ru.md). Сохраняйте ID плагина. Проверьте установочный архив и локальный предпросмотр.
2. Отправьте проверенный коммит в `main`. Для выпуска выполните **только пару команд нужного клиента** на этом коммите. Можно выпускать клиентов независимо.

```sh
git tag intellij-v0.12.1
git push origin intellij-v0.12.1
```

```sh
git tag browser-v0.3.3
git push origin browser-v0.3.3
```

```sh
git tag vscode-v0.1.0
git push origin vscode-v0.1.0
```

3. Откройте **Release and update feeds → source**. [Процесс выпуска](../.github/workflows/release.yml) ищет проверки нужного клиента в `main` по точному SHA коммита из тега. Тег можно отправить сразу. Публикация дождётся завершения проверок.

    - При успехе выпуск использует проверенный архив по ID артефакта. Для PyCharm и VS Code это сборка из Ubuntu после обязательных проверок в `main`.
    - При ошибке или отмене публикация останавливается. Когда повторная проверка того же коммита в `main` пройдёт успешно, повторите выпуск.
    - Если подходящего запуска нет, архив удалён или истёк срок его хранения, для тега выполняются все проверки только этого клиента.

4. Задание **publish** сверяет версии в теге, исходном манифесте и установочном архиве, проверяет SHA-256 и публикует в GitHub Releases архив, контрольную сумму и описание на двух языках. Только это задание получает `contents: write`. Достаточно встроенного токена GitHub Actions.
5. Задание Pages с правами `pages: write` и `id-token: write` выбирает последнюю стабильную версию каждого клиента по номеру, скачивает и проверяет выпущенные архивы. На [странице загрузок](https://192117.github.io/bitbucket-review/) отображаются только выпущенные клиенты. Проверьте [XML PyCharm](https://192117.github.io/bitbucket-review/updatePlugins.xml) или [версию расширения](https://192117.github.io/bitbucket-review/browser.json) с учётом выпущенных клиентов. Для VS Code сайт показывает VSIX и контрольную сумму. Отдельного каталога обновлений у него нет.

### Восстановление каталога обновлений

Если релиз уже доступен, а на странице загрузок осталась старая версия или каталог возвращает 404, проверьте задание **pages**. При ошибке проверьте источник Pages и правила публикации, описанные выше. После успешного запуска [обновление сайта может занять до 10 минут](https://docs.github.com/en/pages/getting-started-with-github-pages/creating-a-github-pages-site#viewing-your-published-site).

Если несколько тегов указывают на один коммит, [после второй успешной публикации сайт может показывать первый каталог](https://github.com/actions/deploy-pages/issues/383). Лучше выпускать каждый клиент с отдельного коммита. Для восстановления используйте более свежий коммит в `main` и оставьте опубликованные теги на месте.

1. Откройте [Release and update feeds](https://github.com/192117/bitbucket-review/actions/workflows/release.yml), нажмите **Run workflow**, выберите `main` и подтвердите запуск.
2. При ручном запуске GitHub пропустит **publish** и выполнит **pages**. Каталог будет собран из существующих релизов без замены архивов и повторных проверок клиентов.
3. Сверьте ссылки на загрузку и версии в `updatePlugins.xml` и `browser.json` с выпусками на GitHub Releases.

Если нужно исправить сам архив, выпустите новую версию. При повторной публикации скрипт сравнивает существующий архив и контрольную сумму с результатом сборки и останавливается при расхождении.
