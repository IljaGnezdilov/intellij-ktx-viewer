# KTX Viewer

[English](README.md) | **Русский**

[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

Плагин для IntelliJ IDEA **2025.2+ (build 252)**: открывает контейнеры текстур Khronos —
**KTX1** (`.ktx`) и **KTX2** (`.ktx2`) — декодирует сжатые данные и показывает их как
изображение: с навигацией по мип-уровням, слоям и граням, изоляцией каналов, значениями
пикселя, метаданными и экспортом в PNG. ASTC, Basis Universal UASTC, ETC1/ETC2 и несжатые
форматы декодируются чистым Kotlin/Java-кодом: без нативных библиотек и без установки
внешних утилит.

Плагин только читает текстуры и никогда их не изменяет.

Дважды щёлкните по файлу `.ktx` или `.ktx2` в дереве проекта, чтобы открыть его для просмотра.
Для файлов KTX с другими именами выберите **Khronos KTX or KTX2 texture container** в окне
**Register New File Type Association**. Добавить или удалить шаблоны имён файлов можно
также в разделе **Settings → Editor → File Types**.

![KTX Viewer](docs/viewer.png)

## Установка

**Вручную** (архив из [Releases](https://github.com/IljaGnezdilov/intellij-ktx-viewer/releases)):

1. Скачайте `ktx-viewer-<version>.zip`.
2. **Settings → Plugins → ⚙ → Install Plugin from Disk…** → выберите архив.
3. Перезапустите IDE.

Один и тот же архив работает на IntelliJ IDEA 2025.2–2026.3 и новее.

### Если текстура не открывается

`.ktx` и `.ktx2` регистрируются плагином как тип файла **KTX Texture**. Если шаблон когда-то был
удалён в **Settings → Editor → File Types**, IDE запоминает это как *approved removal* и продолжает
игнорировать ассоциацию плагина: расширение остаётся вообще без типа файла, и просмотрщик не
выбирается. Закройте IDE, удалите строки `<removed_mapping ext="ktx" …/>` и
`<removed_mapping ext="ktx2" …/>` из `<конфиг IDE>/options/filetypes.xml` и запустите IDE снова.

Лицензия — [MIT](LICENSE), сторонние библиотеки — [THIRD-PARTY.md](THIRD-PARTY.md).

## Что показывается

**Контейнеры** — KTX1 (1.x) и KTX2: заголовок, level index, data format descriptor,
ключи-значения, кубемапы, массивы текстур и 3D-текстуры.

**Декодеры**

| Формат | Что поддержано |
| --- | --- |
| ASTC (LDR) | все footprint'ы от 4×4 до 12×12, любое число партиций, dual plane, void-extent-блоки, все диапазоны integer sequence encoding |
| UASTC | Basis Universal UASTC 4×4 LDR (все 19 режимов блоков) |
| ETC1 | RGB, дифференциальный и индивидуальный режимы |
| ETC2 | RGB, RGBA (EAC-альфа), punch-through-альфа, режимы T/H/planar |
| Несжатые | RGBA8, RGB8, BGRA8, ABGR8, R8, RG8, RGBA16F, RGBA16, RGBA32F и подобные, UNORM/SNORM/sRGB |

Суперкомпрессия: **нет**, **ZLIB** и **Zstandard**. KTX2-файлы, записанные энкодером Basis
Universal, по умолчанию используют Zstandard — то есть реальные UASTC-текстуры открываются.

**Просмотр**

- масштаб колесом мыши (вокруг курсора), кнопки `+`/`−`, **Вписать** (`0`) и **1:1** (`1`),
  перетаскивание для панорамы;
- шахматка под прозрачными текселями;
- каналы: RGB или один канал в градациях серого (`R`, `G`, `B`, `A`) — для normal/roughness
  и масочных карт;
- выбор мип-уровня, слоя, грани и среза глубины;
- пиксель под курсором: координаты и R/G/B/A в строке состояния;
- панель метаданных: контейнер и версия, формат, раскладка блока, размеры, уровни, слои,
  грани, цветовое пространство, суперкомпрессия, размер файла, детали DFD, ключи-значения;
- экспорт декодированного уровня в PNG;
- декодированные уровни кэшируются (LRU на 256 МиБ), декодирование идёт в фоне с прогрессом;
- **Обновить** перечитывает файл после пере-экспорта ассета.

Декодирование выполняется полосами на небольшом пуле демон-потоков, поэтому текстура
2048×2048 в ASTC открывается заметно быстрее секунды на обычной машине.

## Ограничения

- **BasisLZ / ETC1S** в KTX2 пока не декодируются: показываются метаданные и сообщение
  с предложением пере-экспортировать в UASTC.
- **HDR** не декодируется: блоки ASTC HDR и UASTC HDR (4×4/6×6) показываются эталонным
  пурпурным «цветом ошибки», в метаданных есть пояснение. 8-битные HDR-endpoint'ы внутри
  LDR-блока обрабатываются так же.
- **BC1–BC7, PVRTC** распознаются и описываются в панели метаданных, но не декодируются.
- Кубемапы показываются по граням (без креста), 3D-текстуры — по срезам (без объёмного
  рендера).
- Только чтение; нет diff'а текстур и нет кодирования.

## Сборка и установка

Требуется IntelliJ IDEA **2025.2+ (build 252)**. Артефакт компилируется против 2025.2,
поэтому один архив работает на 2025.2–2026.3 и новее. Для компиляции нужен JDK 25, но
байткод сознательно **Java 21**: 2025.2–2026.1 работают на JBR 21 и не загрузят классы
Java 25.

IntelliJ Platform Gradle Plugin при первой сборке сам скачивает IDE 2025.2 (~1.3 ГБ),
ручная установка IDE не нужна.

```bash
# релизная сборка: компиляция против 2025.2, минимальной поддерживаемой версии
gradlew clean build buildPlugin

# повседневная разработка против локально установленной IDE
gradlew -PtargetIde=local "-PidePath=<путь к IntelliJ IDEA>" runIde
```

Значение `idePath` по умолчанию указывает на локальную установку автора, поэтому на другой
машине его нужно передать явно вместе с `-PtargetIde=local`.

Результат: `build/distributions/ktx-viewer-<version>.zip`.

Локальная установка без диалога (IDE должна быть закрыта):

```powershell
.\install-plugin.ps1                                    # новейшая локальная IDE (2026.3)
.\install-plugin.ps1 -IdeConfigName IntelliJIdea2025.2  # 2025.2
.\install-plugin.ps1 -IdeConfigName IntelliJIdea2026.2  # 2026.2
```

После установки файлы `.ktx` и `.ktx2` открываются в редакторе KTX Viewer.

## Разработка

```bash
# песочница IDE с открытой текстурой
gradlew runIde -Psample=путь/к/текстуре.ktx2

# юнит-тесты, фикстуры декодеров, offscreen-рендер холста
gradlew test

# опциональная проверка на реальных ассетах: каждый .ktx/.ktx2 с соседним .png
# декодируется и сравнивается с PNG (PSNR, по умолчанию 25 дБ)
gradlew test -Dktx.samples=E:/path/to/textures -Dktx.samples.limit=50
```

Offscreen-рендеры складываются в `build/reports/render/` (`canvas-fit.png`,
`canvas-actual.png`) — это самый быстрый способ проверить холст, не запуская IDE.

При разработке декодер дополнительно сверяется с независимым ASTC-декодером
(`DebugDumpTest` с `-Dktx.file=... -Dktx.oracle=...`); эталонные выходы в репозиторий
не входят.

## Архитектура

```
parse/   KtxReader     заголовок KTX1/KTX2, level index, DFD, ключи-значения, ленивая
                       загрузка уровней с ZLIB/Zstandard и LRU-кэшем
         TextureFormat формат Vulkan/OpenGL -> кодек, геометрия блока, раскладка каналов
         Dfd, Kvd, VkFormatNames, GlFormatNames
decode/  TextureDecoder диспетчеризация, параллельное декодирование полосами
         AstcDecoder    LDR-порт эталонного декодера Android (Apache-2.0)
         UastcDecoder   Basis Universal UASTC 4x4 LDR
         EtcDecoder     ETC1/ETC2/EAC, порт ETCPACK
         AstcCommon, AstcSequenceTables   таблицы BISE, партиции, интерполяция
         UncompressedDecoder, DecodedImage
ui/      ImageCanvas    zoom/pan, шахматка, пиксель под курсором, offscreen-рендер
         ChannelRender  представления RGB/R/G/B/A
         KtxInfoPanel   панель метаданных
editor/  KtxFileEditorProvider / KtxFileEditor / KtxEditorPanel / KtxEditorState
KtxViewerBundle (сообщения + _ru bundle)
```

Почему Kotlin, а не нативный декодер: нативная библиотека потребовала бы шести сборок под
платформы, нотаризации macOS, а segfault в ней уронил бы всю IDE. Чистые Kotlin-декодеры
примерно в 1.5–3 раза медленнее C++ на поток — эта разница скрывается параллельным
декодированием полосами и кэшем уровней.

## Зависимости

- [aircompressor](https://github.com/airlift/aircompressor) 2.0.3 — чистая Java-реализация
  распаковки Zstandard (Apache-2.0), упаковывается в `lib/` плагина;
- IntelliJ Platform `com.intellij.modules.platform` — работает и в Community, и в Ultimate.

Нативного кода и скачиваемых утилит нет.
