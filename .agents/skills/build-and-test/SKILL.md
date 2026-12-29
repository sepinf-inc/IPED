---
name: build-and-test
description: Builds IPED, runs the tests of one module and processes a small test case. Use to compile IPED, to check a change with unit tests or to try it on real files.
---

The commands are for bash and start from the root of the repository. In PowerShell, use `.\mvnw.cmd` and `& "$env:JAVA_HOME\bin\java"`, and put quotes around the `-D` options.

## Build

`JAVA_HOME` must be a JDK 25 with JavaFX, such as Liberica Full JDK. The error `package javafx... does not exist` means that the JDK doesn't have it.

```
./mvnw -B -ntp -DskipTests package
```

This takes a few minutes, and longer the first time because of the downloads. The result is in `target/release/iped-<version>`.

- `package` is enough. `install` would also replace the IPED modules in the local Maven repository, which other builds may use.
- Each build puts the original configuration files back into `target/release`. To test with other settings, change them there after the build.

## Tests

One test class of one module:

```
./mvnw -B -ntp -pl iped-parsers/iped-parsers-impl -am -Dtest=VLCIniParserTest -Dsurefire.failIfNoSpecifiedTests=false test
```

All tests, as in the CI: `./mvnw -B -ntp --fail-at-end package`

- Read the `Tests run:` lines too: failed tests in `iped-app` don't make the build fail.
- On Linux, some parser tests need the external tools installed in `.github/workflows/maven.yml`.

## Process a small test case

The test files of the parsers give about 12,000 items in a few minutes. Pack them into a ZIP outside the repository, because IPED leaves `-shm` and `-wal` files next to the databases of a folder that it reads:

```
git archive -o <work folder>/test-files.zip HEAD:iped-parsers/iped-parsers-impl/src/test/resources/test-files
"$JAVA_HOME/bin/java" -jar target/release/iped-<version>/iped.jar -d <work folder>/test-files.zip -o <work folder>/case --nogui
```

- To set the memory, put the option after the jar: `iped.jar -Xmx8g -d ...`. IPED refuses it before `-jar`.
- On Linux, this also needs The Sleuth Kit: see the [Linux page](https://github.com/sepinf-inc/IPED/wiki/Linux) of the wiki.

Then check:

- The exit code is 0.
- The newest `target/release/iped-<version>/log/IPED-<date>.log`: the lines with `[ERROR]`, and the statistics near the end, such as `Timeouts`, `Parsing Exceptions` and `Total processed`. About 50 parsing exceptions are normal here, because some of the test files are damaged.
- `FileList.csv` in the output folder: it has a line for each item, with category, size, hashes, dates and path.

Never use other files of the computer as evidence unless the user names them.
