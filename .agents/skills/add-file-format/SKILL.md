---
name: add-file-format
description: Adds a file format or artifact to IPED, with signature, category, parser and tests. Use when IPED should detect, categorize or parse a type of file that it doesn't know or handles wrongly.
---

The configuration files named here are in `iped-app/resources/config/conf`. The commit `9cd8a2bc6` (OneNote files) is a small example with all the steps. The [Contributing page](https://github.com/sepinf-inc/IPED/wiki/Contributing) of the wiki has more background, but its file names and interfaces are older than Tika 4.

1. **Signature**, in `CustomSignatures.xml`, if Tika doesn't detect the type:

   ```xml
   <mime-type type="application/x-new-format">
       <magic priority="50">
           <match value="SIGNATURE" type="string" offset="0"/>
       </magic>
       <glob pattern="*.newext"/>
   </mime-type>
   ```

   - Use the content (`magic`) if the format has a signature. The name alone also matches other files.
   - If the format is built on another one (ZIP, SQLite, XML, JSON, text), add `<sub-class-of type="..."/>`.
   - IPED keeps only the base type: parameters such as `; version=2` are lost.

2. **Category**, in `CategoriesConfig.json`: add the type to an existing category. Without an entry, the item gets the category of its parent type. A new category also needs its name in all `iped-app/resources/localization/iped-categories*.properties` files, and can have an icon with the same name in `iped-app/src/main/resources/iped/app/ui/cat`.

3. **Parser**, if IPED should read the content:
   - If a command line tool already decodes the format, set it up in `ExternalParsers.xml`.
   - Otherwise write a class in `iped-parsers/iped-parsers-impl/src/main/java/iped/parsers`. `VLCIniParser` is a short example, and `LZFSEParser` shows how to extract a subitem.
   - Name it with `@TikaComponent(name = "iped-new-format-parser", spi = false)` and add that name to the list in `ParserConfig.json`. If two parsers support the same type, the last one in the list is used.
   - Parsers must be thread-safe: keep the data of a file in local variables, not in fields.
   - Files can be huge, damaged or malicious: read them as a stream, check sizes and offsets before you use them, and keep what was decoded before an error.
   - Subitems are only extracted from the categories in `CategoriesToExpand.txt`. The profiles `forensic` and `pedo` have their own copy of it.

4. **Tests**: put a small sample in `iped-parsers/iped-parsers-impl/src/test/resources/test-files`, and add a test of the parser and one of the signature (like `OneNoteSignatureTest` in `iped-engine`). Never use files from real cases as samples.

5. **Check it in IPED** with the skill `build-and-test`: process a folder outside the repository with the sample, a renamed copy and a few similar files of other types. `FileList.csv` shows the category, and `Processing Times per Parser` in the log shows whether the parser was used. Then use `compare-with-master`: a signature that is too broad takes files away from other types.
