<div align="center">

# 📄 PDF Reader

**Читалка PDF для Android: читать, править, подписывать и печатать — в том числе штрихкоды на термопринтер этикеток.**

[![Версия](https://img.shields.io/github/v/release/techno11chocco/PDF-reader-for-Android-?label=%D0%B2%D0%B5%D1%80%D1%81%D0%B8%D1%8F&color=2E7D32)](https://github.com/techno11chocco/PDF-reader-for-Android-/releases/latest)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#установка)
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25-7F52FF?logo=kotlin&logoColor=white)](#)
[![Скачивания](https://img.shields.io/github/downloads/techno11chocco/PDF-reader-for-Android-/total?label=%D1%81%D0%BA%D0%B0%D1%87%D0%B8%D0%B2%D0%B0%D0%BD%D0%B8%D1%8F)](https://github.com/techno11chocco/PDF-reader-for-Android-/releases)

### [⬇️ Скачать APK](https://github.com/techno11chocco/PDF-reader-for-Android-/releases/latest/download/PdfReader.apk)

[Все версии и что в них нового](https://github.com/techno11chocco/PDF-reader-for-Android-/releases) · [English](#english)

</div>

---

## Возможности

### 📖 Чтение
- Плавная прокрутка, зум щипком и двойным тапом
- **Миниатюры страниц** в боковой панели — как в Google
- **Поиск по тексту** с подсветкой и переходом между совпадениями
- **Оглавление** из закладок PDF
- Ссылки работают: GIF-анимации открываются прямо в приложении, YouTube — в своём приложении
- Открывается из Telegram, почты и файлового менеджера через «Открыть с помощью…»
- Запоминает, на какой странице вы остановились

### ✏️ Редактирование
- Ручка и маркер, надписи, исправление текста
- Подпись — рисуется один раз и сохраняется
- Вставка картинок; перемещение и удаление картинок, которые уже были в PDF
- Заполнение PDF-форм
- Сохранение копией — оригинал не трогается

### 🖨 Печать и штрихкоды
- Печать на обычный принтер через систему Android
- **Штрихкоды на Bluetooth-принтер этикеток** (Xprinter XP-420B и совместимые с TSPL)
- Выбор области: только нужный кусок страницы, несколько областей подряд или одна и та же на всех страницах
- Честный предпросмотр — каждая этикетка так, как её напечатает принтер

### 🎨 Оформление
- Светлая, тёмная или как в системе
- Цвет акцента из темы телефона (Android 12+) или один из 7 своих
- Русский и английский интерфейс, шрифт Onest

### 🔄 Обновления
- Приложение само сообщает о новой версии и показывает, что изменилось во всех пропущенных
- Обновление в одну кнопку — скачивается прямо в приложении

---

## Установка

1. Скачайте **[PdfReader.apk](https://github.com/techno11chocco/PDF-reader-for-Android-/releases/latest/download/PdfReader.apk)** на телефон и откройте файл.
2. Разрешите установку из этого источника, если Android спросит.
3. Если Google Play Защита предупредит о неизвестном приложении — нажмите **«Все равно установить»**. Так она реагирует на любые приложения не из Google Play.

Дальше обновления приходят прямо в приложении.

---

## Для разработки

Проект собирается на GitHub Actions — Android Studio не нужна.

- Исходники лежат в `PdfReader.zip`; новая сборка запускается, когда загружен новый архив
- Ключ подписи хранится в секрете репозитория `KEYSTORE_BASE64`
- Описание релиза берётся из `RELEASE_NOTES.md` внутри архива: русская часть, затем `---`, затем английская
- Номер версии — `0.2.<номер сборки>`

**Используется:** [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) (Apache 2.0), шрифт [Onest](https://github.com/simpals/onest) (OFL), иконки [Tabler Icons](https://tabler.io/icons) (MIT).

---

<a id="english"></a>

## English

**A PDF reader for Android: read, annotate, sign and print — including barcodes on a thermal label printer.**

**[⬇️ Download the APK](https://github.com/techno11chocco/PDF-reader-for-Android-/releases/latest/download/PdfReader.apk)** · Android 8.0+

- **Reading:** smooth scrolling and zoom, page thumbnails sidebar, text search with highlights, table of contents, working links (GIFs open in-app)
- **Editing:** pen, highlighter, text, signature, images, PDF forms; saves a copy
- **Printing:** system printing plus barcodes on Bluetooth TSPL label printers (Xprinter XP-420B), with area selection and a true-to-print preview
- **Look:** light / dark / system theme, accent from your phone theme (Android 12+) or 7 presets, Russian and English UI
- **Updates:** in-app update check with the changelog of every missed version, one-tap install

If Google Play Protect warns about an unknown app, tap **“Install anyway”** — it does that for any app not installed from Google Play.
