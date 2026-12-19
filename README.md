# OpenShelfBrowser

**An open-source Android application for browsing Calibre ebook catalogs and managing a local ebook library.**

OpenShelfBrowser provides an Android interface for browsing ebook collections exposed through Calibre's OPDS interface. It also integrates a local ebook folder, allowing you to browse books stored on your device and keep track of books downloaded from your Calibre catalog.

## Features

### Browse your Calibre library

- Connect to a Calibre Content Server.
- Browse available Calibre libraries and their book collections.
- Search books by title and author.
- View book covers, descriptions and metadata.
- Switch between list and grid views.
- Sort and navigate through catalog entries.
- Browse the available download formats for each book.

### Download books

- Download individual books to a selected local folder.
- Choose between available formats when downloading an individual book.
- Queue multiple books for download.
- Embed book metadata into downloaded EPUB and PDF files.
- Open downloaded books using compatible reader applications installed on your device.

### Manage your local library

- Select a local folder through Android's folder picker.
- Recursively scan the selected folder for EPUB and PDF files.
- Read book information from Calibre `metadata.opf` files when available.
- Display locally discovered books alongside their metadata.
- Keep track of books downloaded from the connected Calibre catalog.
- Retain download records between application sessions.

OpenShelfBrowser associates downloaded books with their originating server, library and book ID. This allows the application to identify previously downloaded books when browsing the corresponding catalog.

## Requirements

- An Android device.
- A Calibre Content Server accessible from the device.
- A local folder for storing and browsing ebooks.

## Building from source

OpenShelfBrowser is an Android Studio project written in Kotlin and built with Gradle.

Clone the repository:

```bash
git clone https://github.com/baserkan/OpenShelfBrowser.git
cd OpenShelfBrowser
```

Open the project in Android Studio, or build it from the command line:

```bash
./gradlew assembleDebug
```

## Compatibility

OpenShelfBrowser has been developed and tested against a local Calibre OPDS setup.

The application uses Calibre-specific catalog structures and identifiers. Compatibility with other OPDS server implementations has not yet been established.

The local library scanner currently recognizes EPUB and PDF files.

## License

OpenShelfBrowser is licensed under the GNU General Public License v3.0 (GPL-3.0). See [LICENSE](LICENSE) for details.