# IPED Digital Forensic Tool

IPED is open-source software that can be used to process and analyze digital evidence, often seized at crime scenes by law enforcement or in a corporate investigation by private examiners.

## Getting Started

- **Download**: Get the latest version from [GitHub Releases](https://github.com/sepinf-inc/IPED/releases)
- **Documentation**: Access the [IPED Wiki](https://github.com/sepinf-inc/IPED/wiki) for comprehensive guides

## History

IPED - Digital Evidence Processor and Indexer (translated from Portuguese) is a tool implemented in Java and originally and still developed by digital forensic experts from Brazilian Federal Police since 2012. Although it has always been open source, its code was only officially published in 2019.

Since the beginning, the goal of the tool has been efficient data processing and stability. Some key characteristics of the tool are:

- Command line data processing for batch case creation
- Multiplatform support, tested on Windows and Linux systems
- Portable cases without installation, you can run them from removable drives
- Integrated and intuitive analysis interface
- High multithread performance and support for large cases: up to 400GB/h processing speed using modern hardware and 135 million items in a (multi) case as of 12/12/2019

Currently IPED uses the [Sleuthkit Library](https://github.com/sleuthkit/sleuthkit) only to decode disk images and file systems, so the same image formats are supported: RAW/DD, E01, ISO9660, AFF, VHD, VMDK. There is also support for EX01, VHDX, UDF(ISO), AD1 (AccessData) and UFDR (Cellebrite) formats.

If you are new to the tool, please refer to the [Beginner's Start Guide](https://github.com/sepinf-inc/IPED/wiki/Beginner's-Start-Guide).

## Word reports

The analysis interface can insert highlighted evidence and metadata into a selected Word report, save updates in the same local file or create a separate copy, with saved templates and optional page previews. See the [application guide](iped-app/README.md#word-reports).

## Building

To build from source, you need git and Java JDK 25 + JavaFX (e.g. Liberica OpenJDK 25 Full JDK) installed. Set JAVA_HOME environment var to your Java 25 installation folder, then run:
```
git clone https://github.com/sepinf-inc/IPED.git
cd IPED
./mvnw clean install
```
On Windows, use `mvnw.cmd clean install`. The Maven Wrapper (`mvnw`) downloads the Maven version used by the project on its first run, so Maven does not need to be installed.

It will generate a snapshot version of IPED in target/release folder.

<b>Attention:</b> the default master branch is the development one and is unstable. If you want to build a stable version, check out one of the release tags after the clone step.

On Linux you also must build The Sleuth Kit and additional dependencies. Please refer to [Linux Section](https://github.com/sepinf-inc/IPED/wiki/Linux)

Contributions are very welcome! Before contributing please refer to [Contributing](https://github.com/sepinf-inc/IPED/wiki/Contributing)

To import the project into the Eclipse IDE, see [ECLIPSE.md](ECLIPSE.md).

## Features

Some of IPED's many features are listed below:

- Supported hashes: MD5, SHA-1, SHA-256, SHA-512 and eDonkey. PhotoDNA is also available **for law enforcement** (please contact iped at pf dot gov dot br)
- Supported hash sets: NIST NSRL, NIST CAID, ProjectVIC, Interpol ICSE, standard CSV format
- Fast hash deduplication
- Signature analysis
- Categorization by file type and properties
- Recursive container expansion of dozens of file formats
- Embedded forensic/virtual disks expansion: supports split or single-segment DD, E01, EX01, VHD, VHDX, VMDK (differential VMDKs are also supported)
- Image and video gallery for hundreds of formats
- Georeferencing of GPS data, using Google Maps, Bing or OpenStreetMap
- Regex searches with optional script validation for credit cards, emails, URLs, ip & mac addresses, money values, Bitcoin, ethereum, monero, ripple wallets and more...
- Embedded hex, Unicode text, metadata and native viewers
- File content and metadata indexing and fast searching, including unknown files and unallocated space
- Efficient data carving engine (takes < 10% processing time) that scans much more than unallocated, with support for 40+ file formats, including videos, extensible by scripting
- Optical Character Recognition powered by Tesseract 5
- Encryption detection for known formats and using entropy test
- Processing profiles: forensic, pedo (CSAM), triage, fastmode (preview) and blind (for automatic data extraction)
- Detection for 70+ languages
- Named Entity Recognition (needs Stanford CoreNLP models to be downloaded)
- Customizable filters based on any file metadata
- Similar document search with configurable threshold
- Similar image search, using internal or external image
- Similar face recognition, optimized to run without GPU, with configurable threshold
- Unified table timeline view and event filtering for timeline analysis
- Powerful file grouping (clustering) based on ANY metadata
- Support for multicases up to 135 million items
- Extensible with JavaScript and Python (including CPython extensions) scripts
- External command line tools integration for file decoding
- Browser history for IE, Edge, Firefox, Chrome and Safari
- Custom parsers for eMule, Shareaza, Ares, WhatsApp, Skype, Telegram, BitTorrent, ActivitiesCache, and more...
- Fast nudity detection for images and videos using random forests algorithm (thanks to its author @wladimirleite)
- Nudity detection using Yahoo open-nsfw deep learning model (needs Keras and TensorFlow)
- Audio Transcription, local and remote implementations with Azure and Google Cloud services
- Graph analysis for communications (calls, emails, instant messages...)
- Stable processing with out-of-process file system decoding and file parsing
- Resuming or restarting stopped or aborted processing (--continue/--restart options)
- Web API for searching remote cases, get file metadata, raw content, decoded text, thumbnails and posting bookmarks
- Creation of bookmarks/tags for interesting data
- HTML, CSV reports and portable cases with tagged data

## Screenshots

Processing:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/bf29b44a-a924-4c65-845c-6282a4b91861)

Analysis:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/5fca2b65-6763-4bc1-9284-604c8b325d54)

Data Carving & Video Thumbnails:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/4d908fe5-6cb1-443b-96fa-d937fa1d2e2d)

Regex Results:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/db34adc7-d7b9-4b56-8a35-99e095380d0b)

Map:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/279b9280-3a72-484a-8aed-e4d015df196f)

Communication links:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/8b164948-fa36-47b8-a249-f64547a36b28)

Face search:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/d9b37060-afa4-4e9b-ae55-a9d8413ac43a)

Audio Transcription:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/ebded2ad-f88d-43c8-9699-66e498c9939c)

Timeline:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/011657e3-8ff2-4105-b3c2-116980772fc0)

Time chart:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/81df1c18-361d-49f1-b755-36520437803a)

Events correlation of 2 suspects actions and illegal activities:
![image](https://github.com/sepinf-inc/IPED/assets/7276994/e1f47b15-ba89-4436-9291-7ec354ef2b57)
